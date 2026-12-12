package com.capstone.claims;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class ReviewStore {
    record Review(Long claimId, ReviewEngine.Snapshot snapshot, Map<String,String> statuses,
                  Map<String,String> notes, Map<String,Integer> scoreBreakdown, int riskScore, int providerIndex) {}
    record Scenario(LocalDate admission,LocalDate discharge) {}
    record Event(String findingId, String previousStatus, String status, String note, Instant at) {}
    record Metric(String label, long count, BigDecimal amount) {}
    record Provider(String id, String name, long count, long flagged, BigDecimal averageDeviation,
                    int index, BigDecimal flagComponent, BigDecimal priceComponent) {}
    record Payable(String label, BigDecimal billed, BigDecimal payable) {}
    record HistoryRow(long id, String reference, String hospital, BigDecimal amount, String risk, Instant createdAt,
                      LocalDate policyStart, LocalDate policyEnd) {}
    record Dashboard(List<Metric> distribution, List<Metric> categories, List<Metric> trend,
                     List<Payable> payableTrend, BigDecimal averageFlaggedAmount, long claimCount,
                     List<Provider> providers) {}
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();
    private final DemoCatalog catalog;

    ReviewStore(JdbcTemplate jdbc, DemoCatalog catalog) { this.jdbc=jdbc; this.catalog=catalog; }

    Review create(long id, ReviewEngine.Snapshot snapshot, BigDecimal payable) {
        var h=snapshot.network().hospital();
        var benchmark=catalog.procedures().get(snapshot.procedure());
        BigDecimal deviation=null;
        if(benchmark!=null) {
            var rate=h==null?benchmark.rate():benchmark.rate().multiply(h.multiplier());
            deviation=snapshot.billed().subtract(rate).max(BigDecimal.ZERO)
                    .divide(rate,6,java.math.RoundingMode.HALF_UP).min(BigDecimal.ONE);
        }
        int providerIndex=h==null?0:providers(h.id(),null,null).stream().findFirst().map(Provider::index).orElse(0);
        int initial=Math.min(100,snapshot.findings().stream().mapToInt(ReviewEngine.Finding::points).sum());
        jdbc.update("INSERT INTO review_cases (claim_id, provider_id, provider_name, snapshot, original_score, provider_index, price_deviation, estimated_payable) VALUES (?,?,?,?,?,?,?,?)",
                id,h==null?null:h.id(),h==null?null:h.name(),json.writeValueAsString(snapshot),initial,providerIndex,deviation,payable);
        var dates = PolicyPeriod.extract(snapshot.sources());
        jdbc.update("INSERT INTO claim_policy_periods (claim_id,start_date,end_date) VALUES (?,?,?)",
                id, dates.start(), dates.end());
        for(var finding:snapshot.findings()) {
            jdbc.update("INSERT INTO review_findings (claim_id, finding_id, finding_type, severity, points, review_status, note) VALUES (?,?,?,?,?,'OPEN','')",
                    id,finding.id(),finding.type(),finding.severity(),finding.points());
        }
        return find(id);
    }

    boolean delete(long id) {
        // Children are removed first because both existing H2 and MySQL schemas restrict parent deletion.
        jdbc.update("DELETE FROM review_events WHERE claim_id=?", id);
        jdbc.update("DELETE FROM review_findings WHERE claim_id=?", id);
        jdbc.update("DELETE FROM ai_review_log WHERE claim_id=?", id);
        jdbc.update("DELETE FROM review_timeline_scenarios WHERE claim_id=?", id);
        jdbc.update("DELETE FROM claim_policy_periods WHERE claim_id=?", id);
        jdbc.update("DELETE FROM review_cases WHERE claim_id=?", id);
        jdbc.update("DELETE FROM audit_logs WHERE claim_id=?", id);
        return jdbc.update("DELETE FROM claims_records WHERE id=?", id) == 1;
    }

    Review find(long id) {
        return jdbc.query("SELECT snapshot,provider_index FROM review_cases WHERE claim_id=?", (rs,row)->
                new AbstractMap.SimpleImmutableEntry<>(json.readValue(rs.getString(1),ReviewEngine.Snapshot.class),rs.getInt(2)),id)
                .stream().findFirst().map(saved->summarize(id,saved.getKey(),saved.getValue())).orElse(null);
    }

    private Review summarize(long id, ReviewEngine.Snapshot snapshot,int providerIndex) {
        Map<String,String> statuses=new LinkedHashMap<>();
        Map<String,String> notes=new LinkedHashMap<>();
        Map<String,Integer> breakdown=new LinkedHashMap<>();
        jdbc.query("SELECT finding_id, finding_type, points, review_status, note FROM review_findings WHERE claim_id=? ORDER BY finding_id",
                rs->{
                    statuses.put(rs.getString(1),rs.getString(4));
                    notes.put(rs.getString(1),rs.getString(5));
                    if (!"DISMISSED".equals(rs.getString(4)) && rs.getInt(3)>0) breakdown.merge(rs.getString(2),rs.getInt(3),Integer::sum);
                },id);
        int points=breakdown.values().stream().mapToInt(Integer::intValue).sum();
        int boost=BigDecimal.valueOf(providerIndex).multiply(catalog.decimal("providerWeight"))
                .setScale(0,java.math.RoundingMode.HALF_UP).intValueExact();
        if (boost>0) breakdown.put("Provider history",boost);
        return new Review(id,snapshot,statuses,notes,breakdown,Math.min(100,points+boost),providerIndex);
    }

    void change(long id, String findingId, String status, String note) {
        var old=jdbc.query("SELECT review_status FROM review_findings WHERE claim_id=? AND finding_id=? FOR UPDATE",
                (rs,row)->rs.getString(1),id,findingId);
        if(old.isEmpty()) throw new IllegalArgumentException("Finding not found.");
        jdbc.update("UPDATE review_findings SET review_status=?,note=? WHERE claim_id=? AND finding_id=?",status,note,id,findingId);
        jdbc.update("INSERT INTO review_events (claim_id,finding_id,previous_status,new_status,note,created_at) VALUES (?,?,?,?,?,?)",
                id,findingId,old.getFirst(),status,note,Timestamp.from(Instant.now()));
    }

    List<Event> events(long id) {
        return jdbc.query("SELECT finding_id,previous_status,new_status,note,created_at FROM review_events WHERE claim_id=? ORDER BY id DESC",
                (rs,row)->new Event(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getTimestamp(5).toInstant()),id);
    }

    void syncScore(long id, int score, BigDecimal payable) {
        jdbc.update("UPDATE claims_records SET risk_score=?,version=version+1 WHERE id=?",score,id);
        jdbc.update("UPDATE review_cases SET estimated_payable=? WHERE claim_id=?",payable,id);
    }

    private static final String DISPLAY_HOSPITAL = "COALESCE(NULLIF(c.provider,'Uploaded bill'),r.provider_name)";

    List<HistoryRow> history(String provider, String hospitalName, LocalDate from, LocalDate to, String risk) {
        List<Object> args = new ArrayList<>();
        String filter = riskFilter(provider, hospitalName, from, to, risk, args);
        String sql = "SELECT c.id,c.reference," + DISPLAY_HOSPITAL + ",c.amount," + riskExpression()
                + ",c.created_at,p.start_date,p.end_date,CASE WHEN p.claim_id IS NULL THEN r.snapshot END"
                + " FROM claims_records c LEFT JOIN review_cases r ON r.claim_id=c.id"
                + " LEFT JOIN claim_policy_periods p ON p.claim_id=c.id"
                + filter + " ORDER BY c.created_at DESC,c.id DESC LIMIT 100";
        return jdbc.query(sql, (rs, row) -> {
            var dates = new PolicyPeriod.Dates(rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class));
            String olderSnapshot = rs.getString(9);
            if (olderSnapshot != null) {
                dates = PolicyPeriod.extract(json.readValue(olderSnapshot, ReviewEngine.Snapshot.class).sources());
            }
            return new HistoryRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                    rs.getString(5), rs.getTimestamp(6).toInstant(), dates.start(), dates.end());
        }, args.toArray());
    }

    List<HistoryController.HospitalCount> historyHospitals(String provider, String hospitalName, LocalDate from,
                                                           LocalDate to, String risk) {
        List<Object> args = new ArrayList<>();
        String filter = riskFilter(provider, hospitalName, from, to, risk, args);
        return jdbc.query("SELECT " + DISPLAY_HOSPITAL + ",COUNT(*),SUM(CASE WHEN c.risk_score>=30 THEN 1 ELSE 0 END)"
                + " FROM claims_records c LEFT JOIN review_cases r ON r.claim_id=c.id" + filter
                + " AND " + DISPLAY_HOSPITAL + " IS NOT NULL GROUP BY " + DISPLAY_HOSPITAL + " ORDER BY COUNT(*) DESC",
                (rs, row) -> new HistoryController.HospitalCount(rs.getString(1), rs.getLong(2), rs.getLong(3)), args.toArray());
    }

    private String riskFilter(String provider, String hospitalName, LocalDate from, LocalDate to, String severity,
                              List<Object> args) {
        String filter = filter(provider, from, to, args);
        if (hospitalName != null && !hospitalName.isBlank()) {
            String name = hospitalName.strip().toLowerCase(Locale.ROOT);
            if (name.length() > 120) throw new IllegalArgumentException("Enter up to 120 characters for the hospital name.");
            filter += " AND LOWER(" + DISPLAY_HOSPITAL + ") LIKE ? ESCAPE '!'";
            args.add("%" + name.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (severity != null && !severity.isBlank()) {
            if (!Set.of("LOW", "MEDIUM", "HIGH").contains(severity)) {
                throw new IllegalArgumentException("Choose a valid risk level.");
            }
            filter += " AND " + riskExpression() + "=?";
            args.add(severity);
        }
        return filter;
    }

    Dashboard dashboard(String provider, LocalDate from, LocalDate to, String severity) {
        return dashboard(provider, null, from, to, severity);
    }

    Dashboard dashboard(String provider, String hospitalName, LocalDate from, LocalDate to, String severity) {
        List<Object> args = new ArrayList<>();
        String filter = riskFilter(provider, hospitalName, from, to, severity, args);
        String source=" FROM claims_records c LEFT JOIN review_cases r ON r.claim_id=c.id";
        var distribution=metrics("SELECT "+riskExpression()+" AS label, COUNT(*),AVG(c.amount)"+source+filter+" GROUP BY "+riskExpression(),args);
        var categories=metrics("SELECT f.finding_type,COUNT(DISTINCT f.claim_id),NULL"+source+
                " JOIN review_findings f ON f.claim_id=c.id"+filter+" AND f.points>0 AND f.review_status<>'DISMISSED' GROUP BY f.finding_type ORDER BY COUNT(DISTINCT f.claim_id) DESC",args);
        var trend=metrics("SELECT CAST(c.created_at AS DATE), COUNT(DISTINCT f.claim_id),AVG(c.amount)"+source+
                " JOIN review_findings f ON f.claim_id=c.id"+filter+" AND f.points>0 AND f.review_status<>'DISMISSED' GROUP BY CAST(c.created_at AS DATE) ORDER BY CAST(c.created_at AS DATE)",args);
        var payableTrend=jdbc.query("SELECT CAST(c.created_at AS DATE),AVG(c.amount),AVG(r.estimated_payable)"+source+filter+
                " AND r.estimated_payable IS NOT NULL GROUP BY CAST(c.created_at AS DATE) ORDER BY CAST(c.created_at AS DATE)",
                (rs,row)->new Payable(rs.getString(1),rs.getBigDecimal(2),rs.getBigDecimal(3)),args.toArray());
        BigDecimal average=jdbc.queryForObject("SELECT AVG(CASE WHEN c.risk_score>=30 THEN c.amount END)"+source+filter,BigDecimal.class,args.toArray());
        return new Dashboard(distribution,categories,trend,payableTrend,average,
                distribution.stream().mapToLong(Metric::count).sum(),providers(provider,from,to,severity));
    }

    private static String riskExpression() {
        return "CASE WHEN c.risk_score>=60 THEN 'HIGH' WHEN c.risk_score>=30 THEN 'MEDIUM' ELSE 'LOW' END";
    }
    private String filter(String provider, LocalDate from, LocalDate to, List<Object> args) {
        if(from!=null && to!=null && from.isAfter(to)) throw new IllegalArgumentException("Start date must come before end date.");
        String filter=" WHERE 1=1";
        if(provider!=null && !provider.isBlank()) { filter+=" AND r.provider_id=?"; args.add(provider); }
        if(from!=null) { filter+=" AND c.created_at>=?"; args.add(Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC))); }
        if(to!=null) { filter+=" AND c.created_at<?"; args.add(Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC))); }
        return filter;
    }
    private List<Metric> metrics(String sql,List<Object> args) {
        return jdbc.query(sql,(rs,row)->new Metric(rs.getString(1),rs.getLong(2),rs.getBigDecimal(3)),args.toArray());
    }

    private List<Provider> providers(String provider, LocalDate from, LocalDate to) {
        return providers(provider,from,to,null);
    }
    private List<Provider> providers(String provider, LocalDate from, LocalDate to, String severity) {
        List<Object> args=new ArrayList<>();
        String filter=filter(provider,from,to,args);
        if(severity!=null && !severity.isBlank()) { filter+=" AND "+riskExpression()+"=?"; args.add(severity); }
        return jdbc.query("SELECT r.provider_id,r.provider_name,COUNT(*),SUM(CASE WHEN r.original_score>=30 THEN 1 ELSE 0 END),AVG(r.price_deviation) "+
                        "FROM review_cases r JOIN claims_records c ON c.id=r.claim_id"+filter+
                        " AND r.provider_id IS NOT NULL GROUP BY r.provider_id,r.provider_name ORDER BY COUNT(*) DESC,r.provider_name",
                (rs,row)->{
                    long count=rs.getLong(3), flagged=rs.getLong(4);
                    var rate=BigDecimal.valueOf(flagged).divide(BigDecimal.valueOf(count),6,java.math.RoundingMode.HALF_UP);
                    var avg=rs.getBigDecimal(5);
                    var flag=rate.multiply(catalog.decimal("providerFlagWeight")).movePointRight(2);
                    var price=(avg==null?BigDecimal.ZERO:avg).multiply(catalog.decimal("providerPriceWeight")).movePointRight(2);
                    int index=count<catalog.day("providerMinClaims")?0:flag.add(price).setScale(0,java.math.RoundingMode.HALF_UP).intValueExact();
                    return new Provider(rs.getString(1),rs.getString(2),count,flagged,avg,index,flag,price);
                },args.toArray());
    }

    void recordAi(long claimId, String fields, int characters, String outcome) {
        jdbc.update("INSERT INTO ai_review_log (claim_id,redacted_fields,character_count,outcome,created_at) VALUES (?,?,?,?,?)",
                claimId,fields,characters,outcome,Timestamp.from(Instant.now()));
    }
    List<Map<String,Object>> aiEvents() {
        return jdbc.queryForList("SELECT claim_id,redacted_fields,character_count,outcome,created_at FROM ai_review_log ORDER BY id DESC LIMIT 100");
    }

    Scenario scenario(long id) {
        return jdbc.query("SELECT admission_date,discharge_date FROM review_timeline_scenarios WHERE claim_id=?",
                (rs,row)->new Scenario(rs.getObject(1,LocalDate.class),rs.getObject(2,LocalDate.class)),id)
                .stream().findFirst().orElse(new Scenario(null,null));
    }
    void saveScenario(long id, LocalDate admission, LocalDate discharge) {
        jdbc.queryForObject("SELECT claim_id FROM review_cases WHERE claim_id=? FOR UPDATE",Long.class,id);
        Timestamp now=Timestamp.from(Instant.now());
        if(jdbc.update("UPDATE review_timeline_scenarios SET admission_date=?,discharge_date=?,saved_at=? WHERE claim_id=?",
                admission,discharge,now,id)==0) {
            jdbc.update("INSERT INTO review_timeline_scenarios (claim_id,admission_date,discharge_date,saved_at) VALUES (?,?,?,?)",
                    id,admission,discharge,now);
        }
    }

    void dateSeed(long claimId, Instant date) {
        jdbc.update("UPDATE claims_records SET created_at=? WHERE id=?",Timestamp.from(date),claimId);
    }

    boolean hasReference(String reference) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) FROM claims_records WHERE reference=?",Long.class,reference))>0;
    }
}
