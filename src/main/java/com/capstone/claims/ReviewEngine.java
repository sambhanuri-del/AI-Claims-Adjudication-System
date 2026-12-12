package com.capstone.claims;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
class ReviewEngine {
    record Source(String document, int page, int line, String text) {}
    record ChargeLine(String id, String code, String description, String normalizedDescription, BigDecimal amount,
                      Integer quantity, String category, LocalDate chargeDate, Source source) {}
    record Finding(String id, String type, String severity, String explanation, Map<String, String> numbers,
                   List<String> chargeIds, List<Source> evidence, int points) {}
    record Hospital(String id, String name, String city, String tier, boolean network, boolean cashless,
                    BigDecimal multiplier, Set<String> specialties) {}
    record Procedure(String code, BigDecimal rate, int expectedLos, int waitingDays, Set<String> inclusions,
                     Set<String> diagnoses) {}
    record Alternative(Hospital hospital, BigDecimal estimatedPrice, BigDecimal estimatedSavings) {}
    record Network(String status, String confidence, Hospital hospital, List<Hospital> candidates,
                   List<Alternative> alternatives) {}
    record Snapshot(List<Source> sources, List<ChargeLine> charges, Map<String, Source> fields,
                    List<Finding> findings, Network network, String procedure, BigDecimal billed) {}
    record Context(Snapshot snapshot, DemoCatalog catalog, LocalDate admission, LocalDate discharge) {
        Source field(String key) { return snapshot.fields.get(key); }
        LocalDate date(String key) { return parseDate(field(key)); }
        List<ChargeLine> charges() { return snapshot.charges; }
    }
    record Timeline(Map<String, LocalDate> dates, List<Finding> findings, Map<String, Integer> windows) {}
    interface Rule { List<Finding> evaluate(Context context); }
    interface BillRule extends Rule {}
    interface TimelineRule extends Rule {}

    private static final Pattern FIELD = Pattern.compile("^([A-Za-z][A-Za-z -]{1,35}):\\s*(.+)$");
    private static final DateTimeFormatter DAY_FIRST = DateTimeFormatter.ofPattern("dd/MM/uuuu")
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private final DemoCatalog catalog;
    private final List<BillRule> billRules = List.of(new TaxRule(), new PackageRule(), new DiagnosisRule(),
            new AmountPatternRule(), new QuantityRule(), new TariffRule());
    private final List<TimelineRule> timelineRules = List.of(new BeforePolicyRule(), new InitialWaitingRule(),
            new ProcedureWaitingRule(), new PreExistingRule(), new StayOrderRule(), new SubmissionRule(),
            new RenewalRule(), new ChargeWindowRule(), new LosRule());

    ReviewEngine(DemoCatalog catalog) { this.catalog = catalog; }

    Snapshot analyze(String bill, String policy, ClaimAnalyzer.Result analysis, String selectedHospital) {
        var sources = new ArrayList<>(sources("Bill", bill));
        sources.addAll(sources("Policy", policy));
        var fields = new LinkedHashMap<String, Source>();
        for (Source source : sources) {
            var matcher = FIELD.matcher(source.text.strip());
            if (matcher.matches()) {
                String key = normalized(matcher.group(1));
                Source previous = fields.putIfAbsent(key, source);
                if (previous != null && !value(previous).equalsIgnoreCase(value(source))) {
                    fields.put(key, new Source(source.document, source.page, source.line, key + ": ambiguous"));
                }
            }
        }
        List<ChargeLine> charges = chargeLines(sources, bill, analysis);
        String procedure = normalized(value(fields.get("procedure"))).toUpperCase(Locale.ROOT);
        if (procedure.isEmpty() && charges.size() == 1) procedure = charges.getFirst().code;
        var empty = new Snapshot(List.copyOf(sources), charges, Map.copyOf(fields), List.of(),
                network(fields, procedure, analysis.total(), selectedHospital), procedure, analysis.total());
        var context = new Context(empty, catalog, parseDate(fields.get("admission date")), parseDate(fields.get("discharge date")));
        var findings = new ArrayList<Finding>();
        int sequence = 0;
        for (var finding : analysis.findings()) {
            String phrase = finding.evidence().split(" · ", 2)[0].strip();
            var refs = sources.stream().filter(source -> !phrase.isEmpty() && source.text.contains(phrase)).limit(8).toList();
            var ids = charges.stream().filter(charge -> charge.source != null && refs.contains(charge.source)).map(ChargeLine::id).toList();
            findings.add(new Finding("BASE-" + ++sequence, finding.type(), severity(finding.points()), finding.detail(),
                    finding.evidence().isBlank() ? Map.of() : Map.of("Source detail", finding.evidence()),
                    ids, refs, finding.points()));
        }
        if ("cashless".equalsIgnoreCase(value(fields.get("claim type"))) && empty.network.hospital != null
                && (!empty.network.hospital.network || !empty.network.hospital.cashless)) {
            findings.add(make(context, "NETWORK", "Cashless network mismatch",
                    "The selected synthetic directory entry does not support cashless claims.",
                    Map.of("Hospital", empty.network.hospital.name), List.of(), catalog.points("NETWORK"), "hospital", "claim type"));
        }
        billRules.forEach(rule -> findings.addAll(rule.evaluate(context)));
        timelineRules.forEach(rule -> findings.addAll(rule.evaluate(context)));
        return new Snapshot(empty.sources, charges, empty.fields, List.copyOf(findings), empty.network, procedure, analysis.total());
    }

    Timeline timeline(Snapshot snapshot, LocalDate admission, LocalDate discharge) {
        var context = new Context(snapshot, catalog, admission == null ? parseDate(snapshot.fields.get("admission date")) : admission,
                discharge == null ? parseDate(snapshot.fields.get("discharge date")) : discharge);
        var dates = new LinkedHashMap<String, LocalDate>();
        dates.put("Policy start", context.date("policy start"));
        dates.put("Renewal", context.date("renewal date"));
        dates.put("Admission", context.admission);
        dates.put("Discharge", context.discharge);
        dates.put("Bill", context.date("bill date"));
        dates.put("Submission", context.date("submission date"));
        return new Timeline(dates, timelineRules.stream().flatMap(rule -> rule.evaluate(context).stream()).toList(),
                Map.of("Initial waiting days", catalog.day("initial"), "Submission days", catalog.day("submission"),
                        "Pre-hospitalization days", catalog.day("pre"), "Post-hospitalization days", catalog.day("post")));
    }

    private Network network(Map<String, Source> fields, String procedure, BigDecimal billed, String selected) {
        String name = hospitalName(value(fields.get("hospital")));
        String city = normalized(value(fields.get("city")));
        var candidates = catalog.hospitals().stream().filter(h -> city.isEmpty() || normalized(h.city).equals(city)).toList();
        Hospital match = null;
        BigDecimal score = BigDecimal.ZERO;
        if (selected != null) {
            match = catalog.hospitals().stream().filter(h -> h.id.equals(selected)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Select a hospital from the directory."));
        } else if (!name.isEmpty()) {
            var ranked = candidates.stream().map(h -> Map.entry(h, similarity(name, hospitalName(h.name))))
                    .sorted(Map.Entry.<Hospital, BigDecimal>comparingByValue().reversed()).toList();
            if (!ranked.isEmpty()) {
                score = ranked.getFirst().getValue();
                BigDecimal second = ranked.size() > 1 ? ranked.get(1).getValue() : BigDecimal.ZERO;
                if (score.compareTo(catalog.decimal("matchThreshold")) >= 0 && score.subtract(second)
                        .compareTo(catalog.decimal("matchMargin")) >= 0) match = ranked.getFirst().getKey();
            }
        }
        Hospital matched = match;
        var benchmark = catalog.procedures().get(procedure);
        String matchCity = matched == null ? city : normalized(matched.city);
        List<Alternative> alternatives = benchmark == null || matchCity.isEmpty() ? List.of() : catalog.hospitals().stream()
                .filter(h -> h.network && h.cashless && normalized(h.city).equals(matchCity) && h.specialties.contains(procedure)
                        && (matched == null || !h.id.equals(matched.id)))
                .map(h -> {
                    BigDecimal price = money(benchmark.rate.multiply(h.multiplier));
                    return new Alternative(h, price, billed.subtract(price));
                }).sorted(Comparator.comparing(Alternative::estimatedPrice)).limit(3).toList();
        return new Network(match == null ? "NOT_FOUND" : match.network ? "IN_NETWORK" : "OUT_OF_NETWORK",
                selected != null ? "Manual selection" : score.movePointRight(2).setScale(0, RoundingMode.HALF_UP) + "%",
                match, candidates, alternatives);
    }

    private static BigDecimal similarity(String left, String right) {
        int[] row = java.util.stream.IntStream.rangeClosed(0, right.length()).toArray();
        for (int i = 1; i <= left.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int previous = row[j];
                row[j] = Math.min(Math.min(row[j] + 1, row[j - 1] + 1),
                        diagonal + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1));
                diagonal = previous;
            }
        }
        return BigDecimal.ONE.subtract(BigDecimal.valueOf(row[right.length()])
                .divide(BigDecimal.valueOf(Math.max(left.length(), right.length())), 4, RoundingMode.HALF_UP));
    }

    static List<Source> sources(String document, String text) {
        List<Source> rows = new ArrayList<>();
        String[] pages = text.split("\\f", -1);
        for (int page = 0; page < pages.length; page++) {
            var lines = pages[page].lines().toList();
            for (int line = 0; line < lines.size(); line++) {
                if (!lines.get(line).isBlank()) rows.add(new Source(document, page + 1, line + 1, lines.get(line)));
            }
        }
        return rows;
    }

    private List<ChargeLine> chargeLines(List<Source> sources, String bill, ClaimAnalyzer.Result analysis) {
        var billSources = sources.stream().filter(source -> source.document.equals("Bill")).toList();
        var charges = new ArrayList<ChargeLine>();
        int cursor = 0;
        var rows = ClaimText.billRows(bill).lines().map(String::strip).filter(row -> row.startsWith("ITEM|")).toList();
        for (int i = 0; i < rows.size(); i++) {
            var fields = rows.get(i).split("\\|");
            var item = analysis.items().get(i);
            String code = fields[1].strip().toUpperCase(Locale.ROOT);
            Source source = null;
            for (int j = cursor; j < billSources.size(); j++) {
                String candidate = billSources.get(j).text.strip();
                if (candidate.equals(rows.get(i)) || (!candidate.startsWith("ITEM|")
                        && candidate.contains(item.description()) && candidate.replace(",", "").contains(fields[3]))) {
                    source = billSources.get(j);
                    cursor = j + 1;
                    break;
                }
            }
            String id = "L" + (i + 1);
            var detail = billSources.stream().filter(line -> line.text.strip().startsWith("DETAIL|" + id + "|"))
                    .findFirst().map(line -> line.text.strip().split("\\|", -1)).orElse(new String[0]);
            Integer quantity = detail.length == 5 ? tryInt(detail[2]) : null;
            String category = detail.length == 5 ? normalized(detail[3]) : catalog.category(code);
            LocalDate date = detail.length == 5 ? parseDate(detail[4]) : null;
            charges.add(new ChargeLine(id, code, item.description(), normalized(item.description()),
                    item.amount(), quantity, category, date, source));
        }
        return List.copyOf(charges);
    }

    static String normalized(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
    static String hospitalName(String value) {
        return normalized(value).replaceAll("\\b(?:hosp|hospital|hospitals|pvt|ltd|limited|private|branch)\\b", "")
                .replaceAll("\\s+", " ").strip();
    }
    static String value(Source source) {
        if (source == null) return "";
        int colon = source.text.indexOf(':');
        return colon < 0 ? "" : source.text.substring(colon + 1).strip();
    }
    static LocalDate parseDate(Source source) { return parseDate(value(source)); }
    static LocalDate parseDate(String value) {
        for (DateTimeFormatter format : List.of(DateTimeFormatter.ISO_LOCAL_DATE, DAY_FIRST)) {
            try { return LocalDate.parse(value.strip(), format); }
            catch (DateTimeParseException ignored) { }
        }
        return null;
    }
    static BigDecimal number(Source source) {
        String value = value(source).replace(",", "").replaceFirst("(?i)^(?:INR|Rs\\.?|₹)\\s*", "").replaceFirst("%$", "").strip();
        if (!value.matches("\\d{1,12}(?:\\.\\d{1,4})?")) return null;
        return new BigDecimal(value);
    }
    static Integer tryInt(String value) {
        try { int parsed = Integer.parseInt(value.strip()); return parsed > 0 ? parsed : null; }
        catch (NumberFormatException ex) { return null; }
    }
    static BigDecimal money(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }
    static String severity(int points) { return points >= 30 ? "HIGH" : points >= 15 ? "MEDIUM" : points > 0 ? "LOW" : "INFO"; }
    static long stay(LocalDate admission, LocalDate discharge) { return ChronoUnit.DAYS.between(admission, discharge) + 1; }
    static Finding make(Context context, String id, String type, String text, Map<String, String> numbers,
                        List<ChargeLine> lines, int points, String... fields) {
        var refs = new LinkedHashSet<Source>();
        lines.forEach(line -> { if (line.source != null) refs.add(line.source); });
        for (String field : fields) if (context.field(field) != null) refs.add(context.field(field));
        return new Finding(id, type, severity(points), text, numbers, lines.stream().map(ChargeLine::id).toList(),
                List.copyOf(refs), points);
    }
    static List<Finding> issue(Context c, String id, String type, String text, Map<String,String> nums,
                               List<ChargeLine> lines, int points, String... fields) {
        return List.of(make(c, id, type, text, nums, lines, points == 0 ? 0 : c.catalog.points(id), fields));
    }

    static final class TaxRule implements BillRule {
        public List<Finding> evaluate(Context c) {
            var tax = number(c.field("gst amount")); var rate = number(c.field("gst rate"));
            var taxable = number(c.field("taxable amount"));
            if (tax == null || rate == null || taxable == null || rate.compareTo(BigDecimal.valueOf(100)) > 0) return List.of();
            var expected = money(taxable.multiply(rate).movePointLeft(2));
            return expected.compareTo(tax) == 0 ? List.of() : issue(c,"GST","GST arithmetic mismatch",
                    "The GST amount differs from the amount calculated using the rate stated on this bill.",
                    Map.of("Taxable amount",taxable.toPlainString(),"Rate %",rate.toPlainString(),
                            "Expected",expected.toPlainString(),"Billed GST",tax.toPlainString()),List.of(),20,
                    "gst amount","gst rate","taxable amount");
        }
    }
    static final class PackageRule implements BillRule {
        public List<Finding> evaluate(Context c) {
            var included = new LinkedHashSet<ChargeLine>();
            for (var charge : c.charges()) {
                var procedure = c.catalog.procedures().get(charge.code);
                if (procedure == null || procedure.inclusions.isEmpty()) continue;
                var extras = c.charges().stream().filter(other -> other != charge && procedure.inclusions.contains(other.code)).toList();
                if (!extras.isEmpty()) { included.add(charge); included.addAll(extras); }
            }
            return included.isEmpty() ? List.of() : issue(c,"PACKAGE","Possible package unbundling",
                    "A package appears with separately billed services included in the synthetic package schedule.",
                    Map.of("Codes",String.join(", ",included.stream().map(ChargeLine::code).toList()),
                            "Amounts",included.stream().map(line -> line.amount.toPlainString()).toList().toString()),
                    List.copyOf(included),30);
        }
    }
    static final class DiagnosisRule implements BillRule {
        public List<Finding> evaluate(Context c) {
            var procedure = c.catalog.procedures().get(c.snapshot.procedure);
            String diagnosis = normalized(value(c.field("diagnosis")));
            if (procedure == null || procedure.diagnoses.isEmpty() || diagnosis.isEmpty() || procedure.diagnoses.contains(diagnosis)) return List.of();
            return issue(c,"DIAGNOSIS","Procedure and diagnosis need review",
                    "This pairing is outside the synthetic mapping and requires manual review.",
                    Map.of("Procedure",procedure.code,"Diagnosis",diagnosis),List.of(),15,"procedure","diagnosis");
        }
    }
    static final class AmountPatternRule implements BillRule {
        public List<Finding> evaluate(Context c) {
            var groups = c.charges().stream().collect(java.util.stream.Collectors.groupingBy(ChargeLine::amount));
            var lines = groups.values().stream().filter(group -> group.size() >= c.catalog.day("repeatCount")
                    && group.getFirst().amount.remainder(c.catalog.decimal("roundUnit")).signum() == 0).flatMap(List::stream)
                    .sorted(Comparator.comparing(ChargeLine::id)).toList();
            return lines.isEmpty() ? List.of() : issue(c,"ROUND","Repeated round amounts",
                    "Several line items use the same round amount. Verify the supporting bill.",
                    Map.of("Line count",String.valueOf(lines.size()),"Amounts",lines.stream().map(l -> l.amount.toPlainString()).distinct().toList().toString()),lines,10);
        }
    }
    static final class QuantityRule implements BillRule {
        public List<Finding> evaluate(Context c) {
            if (c.admission == null || c.discharge == null || c.discharge.isBefore(c.admission)) return List.of();
            long days = stay(c.admission,c.discharge);
            var lines = c.charges().stream().filter(l -> l.quantity != null && l.quantity > days
                    && Set.of("room","daily nursing").contains(l.category)).toList();
            return lines.isEmpty() ? List.of() : issue(c,"QUANTITY","Daily quantity exceeds stay",
                    "At least one daily service lists a quantity above the inclusive stay length.",
                    Map.of("Stay days",String.valueOf(days),"Quantities",lines.stream().map(l -> l.id + ": " + l.quantity).toList().toString()),
                    lines,20,"admission date","discharge date");
        }
    }
    static final class TariffRule implements BillRule {
        public List<Finding> evaluate(Context c) {
            var p = c.catalog.procedures().get(c.snapshot.procedure);
            if (p == null || value(c.field("procedure")).isEmpty()) return List.of();
            BigDecimal benchmark = p.rate;
            if (c.snapshot.network.hospital != null) benchmark = money(benchmark.multiply(c.snapshot.network.hospital.multiplier));
            var deviation = c.snapshot.billed.subtract(benchmark).divide(benchmark, 4, RoundingMode.HALF_UP);
            if (deviation.compareTo(c.catalog.decimal("tariffDeviation")) <= 0) return List.of();
            return issue(c,"TARIFF","Synthetic tariff deviation","Total billed exceeds the synthetic procedure benchmark.",
                    Map.of("Billed",c.snapshot.billed.toPlainString(),"Benchmark",benchmark.toPlainString(),
                            "Deviation %",deviation.movePointRight(2).toPlainString()),c.charges(),20,"procedure","hospital");
        }
    }
    static final class BeforePolicyRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            var start = c.date("policy start");
            return c.admission == null || start == null || !c.admission.isBefore(start) ? List.of()
                    : issue(c,"BEFORE","Admission predates policy","Admission predates the policy start.",
                    Map.of("Admission",c.admission.toString(),"Policy start",start.toString()),List.of(),35,"policy start","admission date");
        }
    }
    private static List<Finding> waiting(Context c, int days, String id, String name) {
        var start = c.date("policy start");
        if (days <= 0 || start == null || c.admission == null || c.admission.isBefore(start)
                || !c.admission.isBefore(start.plusDays(days))) return List.of();
        return issue(c,id,name,"Admission is inside the synthetic waiting window.",
                Map.of("Admission",c.admission.toString(),"First eligible date",start.plusDays(days).toString(),
                        "Waiting days",String.valueOf(days)),List.of(),25,"policy start","admission date","procedure","pre existing");
    }
    static final class InitialWaitingRule implements TimelineRule {
        public List<Finding> evaluate(Context c) { return waiting(c,c.catalog.day("initial"),"WAIT","Initial waiting period"); }
    }
    static final class ProcedureWaitingRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            var procedure = c.catalog.procedures().get(c.snapshot.procedure);
            return procedure == null ? List.of() : waiting(c,procedure.waitingDays,"PROC-WAIT","Procedure waiting period");
        }
    }
    static final class PreExistingRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            return "yes".equalsIgnoreCase(value(c.field("pre existing")))
                    ? waiting(c,c.catalog.day("preExisting"),"PED","Pre-existing condition waiting period") : List.of();
        }
    }
    static final class StayOrderRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            return c.admission == null || c.discharge == null || !c.discharge.isBefore(c.admission) ? List.of()
                    : issue(c,"STAY-ORDER","Discharge precedes admission","Confirm the two source dates.",
                    Map.of("Admission",c.admission.toString(),"Discharge",c.discharge.toString()),List.of(),25,"admission date","discharge date");
        }
    }
    static final class SubmissionRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            var submission = c.date("submission date");
            var bill = c.date("bill date");
            if (bill == null || submission == null) return List.of();
            long days = ChronoUnit.DAYS.between(bill, submission);
            int allowed = c.catalog.day("submission");
            return days >= 0 && days <= allowed ? List.of() : issue(c,"SUBMIT","Submission outside the allowed window",
                    "The submission date must fall within the synthetic submission window starting on the bill date.",
                    Map.of("Elapsed days",String.valueOf(days),"Allowed days",String.valueOf(allowed)),List.of(),20,"bill date","submission date");
        }
    }
    static final class RenewalRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            var end = c.date("policy end"); var renewal = c.date("renewal date");
            if (end == null || c.admission == null || !c.admission.isAfter(end)
                    || (renewal != null && !c.admission.isBefore(renewal))) return List.of();
            return issue(c,"GAP","Admission during a policy gap","Admission is after the stated policy end and before any stated renewal.",
                    Map.of("Policy end",end.toString(),"Admission",c.admission.toString(),
                            "Renewal",renewal == null ? "Could not determine" : renewal.toString()),
                    List.of(),30,"policy end","renewal date","admission date");
        }
    }
    static final class ChargeWindowRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            if (c.admission == null || c.discharge == null || c.discharge.isBefore(c.admission)) return List.of();
            var lines = c.charges().stream().filter(line -> {
                if (line.chargeDate == null) return false;
                LocalDate first = line.category.equals("pre hospitalization") ? c.admission.minusDays(c.catalog.day("pre")) : c.admission;
                LocalDate last = line.category.equals("post hospitalization") ? c.discharge.plusDays(c.catalog.day("post")) : c.discharge;
                return line.chargeDate.isBefore(first) || line.chargeDate.isAfter(last);
            }).toList();
            return lines.isEmpty() ? List.of() : issue(c,"CHARGE-DATE","Charge outside approved date range",
                    "At least one dated charge falls outside its applicable synthetic date window.",
                    Map.of("Admission",c.admission.toString(),"Discharge",c.discharge.toString(),
                            "Charge dates",lines.stream().map(l -> l.id + ": " + l.chargeDate).toList().toString()),
                    lines,20,"admission date","discharge date");
        }
    }
    static final class LosRule implements TimelineRule {
        public List<Finding> evaluate(Context c) {
            var p = c.catalog.procedures().get(c.snapshot.procedure);
            if (p == null || c.admission == null || c.discharge == null || c.discharge.isBefore(c.admission)) return List.of();
            long actual = stay(c.admission,c.discharge);
            var deviation = BigDecimal.valueOf(actual - p.expectedLos).divide(BigDecimal.valueOf(p.expectedLos),4,RoundingMode.HALF_UP);
            return deviation.compareTo(c.catalog.decimal("losDeviation")) <= 0 ? List.of() : issue(c,"LOS","Long stay for procedure",
                    "The inclusive stay exceeds the synthetic expected stay.",
                    Map.of("Stay days",String.valueOf(actual),"Expected days",String.valueOf(p.expectedLos),
                            "Deviation %",deviation.movePointRight(2).toPlainString()),List.of(),15,"admission date","discharge date","procedure");
        }
    }
}
