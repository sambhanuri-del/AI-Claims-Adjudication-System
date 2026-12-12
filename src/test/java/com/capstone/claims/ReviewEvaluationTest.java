package com.capstone.claims;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class ReviewEvaluationTest {
    private final DemoCatalog catalog = new DemoCatalog();
    private final ReviewEngine engine = new ReviewEngine(catalog);
    private final ClaimAnalyzer analyzer = new ClaimAnalyzer();

    ReviewEvaluationTest() throws Exception {}

    @Test
    void printsPrecisionAndRecallForPlantedDemoRules() throws Exception {
        Map<String, Set<String>> truth=Map.of(
                "clean",Set.of(),
                "network-tariff",Set.of("NETWORK","TARIFF"),
                "unbundling",Set.of("PACKAGE","QUANTITY"),
                "tax-total",Set.of("GST","Total mismatch"),
                "waiting-dates",Set.of("WAIT","PROC-WAIT","PED","CHARGE-DATE")
        );
        Set<String> keys=new TreeSet<>();
        truth.values().forEach(keys::addAll);
        record Counts(int tp,int fp,int fn) {}
        Map<String,Counts> metrics=new TreeMap<>();
        for(String name:DemoFixtures.CASES) {
            var observed=new HashSet<String>();
            for(var finding:fixture(name).findings()) {
                if(finding.id().startsWith("BASE-")) observed.add(finding.type()); else observed.add(finding.id());
            }
            for(String key:keys) {
                boolean expected=truth.get(name).contains(key), actual=observed.contains(key);
                var counts=metrics.getOrDefault(key,new Counts(0,0,0));
                metrics.put(key,new Counts(counts.tp+(expected&&actual?1:0),
                        counts.fp+(!expected&&actual?1:0),counts.fn+(expected&&!actual?1:0)));
            }
        }
        System.out.println("Planted synthetic fixture metrics (five cases; not real-world accuracy)");
        System.out.println("Rule | TP | FP | FN | Precision | Recall");
        for(var row:metrics.entrySet()) {
            var c=row.getValue();
            System.out.printf(Locale.ROOT,"%s | %d | %d | %d | %.2f | %.2f%n",row.getKey(),c.tp,c.fp,c.fn,
                    c.tp/(double)Math.max(1,c.tp+c.fp),c.tp/(double)Math.max(1,c.tp+c.fn));
            assertThat(c.tp).isPositive();
            assertThat(c.fp+c.fn).isZero();
        }
    }

    @Test
    void handlesMissingDatesSameDayRoomRentZeroAndAmbiguousHospital() throws Exception {
        var clean=fixture("clean");
        assertThat(engine.timeline(clean,null,null).findings()).isEmpty();
        assertThat(ReviewEngine.stay(LocalDate.parse("2026-05-12"),LocalDate.parse("2026-05-12"))).isEqualTo(1);
        String bill=DemoFixtures.fixture("unbundling","bill").replace("Actual room rent: 8000","Actual room rent: 0");
        String policy=DemoFixtures.fixture("unbundling","policy");
        var sample=engine.analyze(bill,policy,analyzer.analyze(bill,policy,null),null);
        var calc=new SettlementCalculator(catalog);
        assertThat(calc.simulate(sample,null,Set.of()).steps().get(1).amountChange().signum()).isZero();
        String ambiguous=DemoFixtures.fixture("clean","bill").replace("Aster Grove Hyderabad Hospital","Aster Grove");
        ambiguous=ambiguous.replace("City: Hyderabad","City: ");
        String covered=DemoFixtures.fixture("clean","policy");
        assertThat(engine.analyze(ambiguous,covered,analyzer.analyze(ambiguous,covered,null),null).network().status())
                .isEqualTo("NOT_FOUND");
        assertThat(engine.timeline(clean,LocalDate.parse("2026-05-13"),null).findings())
                .anyMatch(finding->finding.id().equals("STAY-ORDER"));
        assertThat(calc.simulate(clean,new SettlementCalculator.Options(null,BigDecimal.valueOf(100),null,false),Set.of())
                .payable().signum()).isZero();
        assertThat(new RedactionService(catalog).redact("Patient name: Fictional Person\nEmail sample@example.com").text())
                .doesNotContain("Fictional Person","sample@example.com");
    }

    private ReviewEngine.Snapshot fixture(String key) throws Exception {
        var bill=DemoFixtures.fixture(key,"bill");
        var policy=DemoFixtures.fixture(key,"policy");
        return engine.analyze(bill,policy,analyzer.analyze(bill,policy,null),null);
    }
}
