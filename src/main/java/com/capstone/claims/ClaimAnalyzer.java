package com.capstone.claims;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
class ClaimAnalyzer {
    private static final Map<String, PriceModel> BENCHMARKS = Map.of(
            "CBC", PriceModel.fit(1500, 1700, 1800, 1900, 2000, 2100, 2300),
            "XRAY", PriceModel.fit(800, 1000, 1100, 1200, 1300, 1400, 1600),
            "PHYSIO", PriceModel.fit(600, 800, 900, 1000, 1100, 1200, 1400));

    record Finding(String type, String detail, String evidence, int points) {}
    record Item(String description, BigDecimal amount) {}
    record Result(BigDecimal total, int score, List<Finding> findings, List<Item> items) {}
    private record Clause(String mode, String evidence) {}
    private record Line(String code, BigDecimal amount) {}

    Result analyze(String bill, String policy, BigDecimal declared) {
        Map<String, Clause> clauses = readPolicy(ClaimText.policyRows(policy));
        if (declared == null) declared = ClaimText.declaredTotal(bill);
        List<Finding> findings = new ArrayList<>();
        List<Item> extracted = new ArrayList<>();
        Set<Line> seen = new HashSet<>();
        Set<String> billedCodes = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        int items = 0;
        for (String row : ClaimText.billRows(bill).lines().map(String::strip).toList()) {
            if (!row.startsWith("ITEM|")) continue;
            if (++items > 50) throw new IllegalArgumentException("The bill may contain up to 50 items.");
            String[] fields = row.split("\\|", -1);
            if (fields.length != 4 || fields[2].isBlank() || fields[2].length() > 120) {
                throw new IllegalArgumentException("Use ITEM|CODE|Description|Amount for each bill item.");
            }
            String code = code(fields[1]);
            BigDecimal amount = money(fields[3]);
            extracted.add(new Item(fields[2].strip(), amount));
            total = total.add(amount);
            if (!seen.add(new Line(code, amount))) {
                findings.add(new Finding("Possible duplicate", code + " repeats at the same price.", row, 25));
            }

            PriceModel model = BENCHMARKS.get(code);
            if (model != null && model.isHigh(amount)) {
                findings.add(new Finding("Price outlier",
                        code + " exceeds the upper threshold learned from synthetic prices.",
                        row + " · Synthetic average ₹" + Math.round(model.mean()), 30));
            }
            if (model == null && !billedCodes.contains(code)) {
                findings.add(new Finding("Price reference unavailable",
                        "No synthetic benchmark is available for " + code + ".", row, 0));
            }
            if (billedCodes.add(code)) {
                addCoverageFinding(fields[2].strip(), clauses.get(code), findings);
            }
        }
        if (items == 0) {
            throw new IllegalArgumentException("No bill items were found. Upload an itemized, text-based bill with a description and INR amount on each line.");
        }
        if (total.precision() > 14) {
            throw new IllegalArgumentException("The sum of the bill items exceeds the supported amount.");
        }
        if (declared != null && total.compareTo(declared) != 0) {
            findings.add(new Finding("Total mismatch", "Declared amount differs from the sum of the bill items.",
                    "Declared ₹" + declared + " · Bill items ₹" + total, 25));
        }
        int score = Math.min(100, findings.stream().mapToInt(Finding::points).sum());
        return new Result(total, score, List.copyOf(findings), List.copyOf(extracted));
    }

    private void addCoverageFinding(String description, Clause clause, List<Finding> findings) {
        if (clause == null) {
            findings.add(new Finding("Coverage unclear", "No clear policy clause matched " + description + ".", "", 15));
            return;
        }
        switch (clause.mode()) {
            case "EXCLUDED" -> findings.add(new Finding("Potential exclusion",
                    "The uploaded policy appears to exclude " + description + ".", clause.evidence(), 40));
            case "CONDITIONAL" -> findings.add(new Finding("Condition requires verification",
                    "Verify that the policy condition for " + description + " was met.", clause.evidence(), 20));
            default -> { /* Explicit coverage adds no risk points. */ }
        }
    }

    private Map<String, Clause> readPolicy(String policy) {
        Map<String, Clause> clauses = new HashMap<>();
        for (String row : policy.lines().map(String::strip).toList()) {
            if (!row.startsWith("CLAUSE|")) continue;
            String[] fields = row.split("\\|", 4);
            if (fields.length != 4 || fields[3].isBlank() || fields[3].length() > 350
                    || !Set.of("COVERED", "EXCLUDED", "CONDITIONAL").contains(fields[2])) {
                throw new IllegalArgumentException("Use CLAUSE|CODE|COVERED, EXCLUDED or CONDITIONAL|Policy text.");
            }
            String code = code(fields[1]);
            if (clauses.putIfAbsent(code, new Clause(fields[2], fields[3].strip())) != null) {
                throw new IllegalArgumentException("The policy has multiple clauses for " + code + ".");
            }
        }
        return clauses;
    }

    private String code(String raw) {
        String code = raw.strip().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9_-]{1,20}")) {
            throw new IllegalArgumentException("Procedure codes must contain 1 to 20 letters, digits, dashes or underscores.");
        }
        return code;
    }

    static BigDecimal money(String raw) {
        if (raw == null || !raw.strip().matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) {
            throw new IllegalArgumentException("Amounts must have up to 12 digits and two decimal places.");
        }
        BigDecimal value = new BigDecimal(raw.strip()).setScale(2);
        if (value.signum() <= 0) throw new IllegalArgumentException("Amounts must be greater than zero.");
        return value;
    }

    private record PriceModel(double mean, double standardDeviation) {
        static PriceModel fit(double... samples) {
            double mean = java.util.Arrays.stream(samples).average().orElseThrow();
            double variance = java.util.Arrays.stream(samples).map(value -> Math.pow(value - mean, 2))
                    .average().orElseThrow();
            return new PriceModel(mean, Math.sqrt(variance));
        }

        boolean isHigh(BigDecimal billed) {
            return billed.doubleValue() > mean + 3 * standardDeviation;
        }
    }
}
