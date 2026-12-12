package com.capstone.claims;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class ClaimText {
    private static final String MONEY = "((?:\\d{1,3}(?:,\\d{2,3})+|\\d{1,12})(?:\\.\\d{1,2})?)";
    private static final Pattern ITEM = Pattern.compile(
            "^(.+?)(?:\\s+(?:INR|Rs\\.?|₹)\\s*|\\s*[:|]\\s*|\\s{2,})" + MONEY + "$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TOTAL = Pattern.compile(
            "^(?:grand total|billed total|total amount|amount due|total)\\s*:?\\s*(?:INR|Rs\\.?|₹)?\\s*"
                    + MONEY + "$", Pattern.CASE_INSENSITIVE);
    private static final Map<String, Pattern> PROCEDURES = Map.of(
            "CBC", Pattern.compile("\\b(?:CBC|(?:complete|full) blood count)\\b", Pattern.CASE_INSENSITIVE),
            "XRAY", Pattern.compile("\\b(?:x[- ]?rays?|xray|radiographs?)\\b", Pattern.CASE_INSENSITIVE),
            "PHYSIO", Pattern.compile("\\b(?:physiotherapy|physical therapy|physio)\\b", Pattern.CASE_INSENSITIVE));
    private static final Pattern POLICY_TERM = Pattern.compile(
            "\\b(?:cover(?:ed|age|s)?|exclu(?:ded|des|sion[s]?)|benefits?|eligible)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXCLUDED = Pattern.compile(
            "\\b(?:not covered|not eligible|excluded|excludes|exclusion[s]?)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONDITIONAL = Pattern.compile(
            "\\b(?:subject to|only|requires?|if|unless|provided|prior authorization|up to|limits?)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COVERED = Pattern.compile(
            "\\b(?:(?:is|are) covered|covers|eligible for coverage)\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern HOSPITAL_LABEL = Pattern.compile(
            "^\\s*(?:hospital(?:\\s+name)?|facility(?:\\s+name)?|provider\\s+name)\\s*:\\s*(.+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HOSPITAL_HEADING = Pattern.compile(
            "^[\\p{L}\\p{N}][\\p{L}\\p{N} .&'’()\\-/]+\\b(?:hospitals?|medical cent(?:er|re)|clinic)"
                    + "(?:\\s+(?:pvt\\.?|ltd\\.?|private|limited))*\\s*$",
            Pattern.CASE_INSENSITIVE);

    static String hospitalName(String bill) {
        var lines = bill.lines().map(String::strip).filter(line -> !line.isBlank()).toList();
        var labeled = lines.stream().map(HOSPITAL_LABEL::matcher).filter(match -> match.matches())
                .map(match -> match.group(1).strip()).filter(value -> value.length() <= 120)
                .collect(Collectors.toMap(value -> value.toLowerCase(Locale.ROOT), value -> value, (first, second) -> first));
        if (!labeled.isEmpty()) return labeled.size() == 1 ? labeled.values().iterator().next() : "";
        return lines.stream().limit(12).filter(line -> line.length() <= 120 && HOSPITAL_HEADING.matcher(line).matches())
                .findFirst().orElse("");
    }

    private ClaimText() {}

    static String billRows(String document) {
        if (document.lines().anyMatch(line -> line.strip().startsWith("ITEM|"))) return document;
        var codes = new LinkedHashMap<String, String>();
        return document.lines().map(String::strip).filter(line -> !TOTAL.matcher(line).matches())
                .map(line -> {
                    var fields = ITEM.matcher(line);
                    if (!fields.matches()) return "";
                    String description = fields.group(1).strip();
                    String normalized = description.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                    if (description.length() > 120 || !description.matches(".*\\p{L}.*")
                            || normalized.matches(".*\\b(?:subtotal|total|tax|discount|balance|payment|paid|due|gst)\\b.*")) {
                        return "";
                    }
                    String code = PROCEDURES.entrySet().stream()
                            .filter(entry -> entry.getValue().matcher(description).find())
                            .map(Map.Entry::getKey).findFirst()
                            .orElseGet(() -> codes.computeIfAbsent(normalized, key -> "OTHER-" + (codes.size() + 1)));
                    return "ITEM|" + code + "|" + description.replace('|', '/') + "|" + ungroup(fields.group(2));
                }).filter(line -> !line.isEmpty()).collect(Collectors.joining("\n"));
    }

    static BigDecimal declaredTotal(String document) {
        return document.lines().map(String::strip).map(TOTAL::matcher).filter(match -> match.matches())
                .map(match -> ungroup(match.group(1))).distinct().reduce((first, second) -> "")
                .filter(value -> !value.isEmpty()).map(ClaimAnalyzer::money).orElse(null);
    }

    static String policyRows(String document) {
        if (document.lines().anyMatch(line -> line.strip().startsWith("CLAUSE|"))) return document;
        if (!POLICY_TERM.matcher(document).find()) {
            throw new IllegalArgumentException("No tagged clauses or readable coverage terms were found in the policy.");
        }
        var clauses = new LinkedHashMap<String, String>();
        document.lines().map(String::strip).filter(line -> line.length() <= 350).forEach(line ->
                PROCEDURES.forEach((code, name) -> {
                    if (!name.matcher(line).find() || PROCEDURES.values().stream()
                            .filter(procedure -> procedure.matcher(line).find()).count() != 1) return;
                    String mode = CONDITIONAL.matcher(line).find() ? "CONDITIONAL"
                            : EXCLUDED.matcher(line).find() ? "EXCLUDED"
                            : COVERED.matcher(line).find() ? "COVERED" : "";
                    if (!mode.isEmpty()) {
                        clauses.merge(code, "CLAUSE|" + code + "|" + mode + "|" + line,
                                (first, second) -> first.equals(second) ? first : "");
                    }
                }));
        return String.join("\n", clauses.values());
    }

    private static String ungroup(String amount) {
        return amount.replace(",", "");
    }
}
