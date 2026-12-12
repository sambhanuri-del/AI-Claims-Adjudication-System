package com.capstone.claims;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class PolicyPeriod {
    record Dates(LocalDate start, LocalDate end) {}

    private static final String DATE =
            "\\b(?:\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{4}"
                    + "|\\d{1,2}[ -]+[A-Za-z]{3,9}[ -,]+\\d{4})\\b";
    private static final Pattern START = labeled(
            "(?:(?:policy|coverage|insurance)\\s+)?(?:start(?:\\s+date)?|effective(?:\\s+date)?|inception(?:\\s+date)?|commencement(?:\\s+date)?|valid\\s+from|from(?:\\s+date)?)");
    private static final Pattern END = labeled(
            "(?:(?:policy|coverage|insurance)\\s+)?(?:end(?:\\s+date)?|expir(?:y|ation)(?:\\s+date)?|valid\\s+(?:to|until|till|through)|to(?:\\s+date)?)");
    private static final Pattern RANGE = Pattern.compile(
            "^(?:(?:policy|coverage|insurance)\\s+(?:period|validity)|period\\s+of\\s+(?:insurance|cover(?:age)?)|validity)"
                    + "\\s*[:\\u2013\\u2014-]?\\s*(?:from\\s+)?(" + DATE + ")\\s*(?:to|through|until|till|[\\u2013\\u2014]|\\s-\\s)\\s*(" + DATE + ")",
            Pattern.CASE_INSENSITIVE);
    private static final List<DateTimeFormatter> FORMATS = List.of(
            strict("uuuu-M-d"), strict("d-M-uuuu"), strict("d MMM uuuu"), strict("d MMMM uuuu"));

    private PolicyPeriod() {}

    static Dates extract(List<ReviewEngine.Source> sources) {
        Set<LocalDate> starts = new LinkedHashSet<>();
        Set<LocalDate> ends = new LinkedHashSet<>();
        var policy = sources.stream().filter(source -> source.document().equals("Policy")).toList();
        for (int i = 0; i < policy.size(); i++) {
            var current = policy.get(i);
            String line = current.text().strip();
            if (i + 1 < policy.size()) {
                var next = policy.get(i + 1);
                if (current.page() == next.page() && next.line() - current.line() <= 2) {
                    String combined = line + " " + next.text().strip();
                    if (addRange(combined, starts, ends)) continue;
                    if (line.endsWith(":") && (addOne(START, combined, starts) || addOne(END, combined, ends))) continue;
                }
            }
            if (!addRange(line, starts, ends)) {
                addOne(START, line, starts);
                addOne(END, line, ends);
            }
        }
        LocalDate start = starts.size() == 1 ? starts.iterator().next() : null;
        LocalDate end = ends.size() == 1 ? ends.iterator().next() : null;
        if (start != null && end != null && end.isBefore(start)) return new Dates(null, null);
        return new Dates(start, end);
    }

    private static Pattern labeled(String label) {
        return Pattern.compile("^" + label + "\\s*[:\\u2013\\u2014-]?\\s+(" + DATE + ")"
                // Also accept labels immediately followed by a colon without whitespace.
                + "|^(?:" + label + ")\\s*:\\s*(" + DATE + ")", Pattern.CASE_INSENSITIVE);
    }

    private static boolean addOne(Pattern pattern, String text, Set<LocalDate> dates) {
        var match = pattern.matcher(text);
        if (!match.find()) return false;
        parse(match.group(1) == null ? match.group(2) : match.group(1), dates);
        return true;
    }

    private static boolean addRange(String text, Set<LocalDate> starts, Set<LocalDate> ends) {
        var match = RANGE.matcher(text);
        if (!match.find()) return false;
        parse(match.group(1), starts);
        parse(match.group(2), ends);
        return true;
    }

    private static void parse(String raw, Set<LocalDate> dates) {
        String normalized = raw.replaceAll("[/.]", "-");
        if (raw.chars().anyMatch(Character::isLetter)) normalized = raw.replaceAll("[-,\\s]+", " ");
        for (var format : FORMATS) {
            try {
                dates.add(LocalDate.parse(normalized, format));
                return;
            } catch (DateTimeParseException ignored) {
                // Try another explicit date format. Never infer a missing or invalid date.
            }
        }
    }

    private static DateTimeFormatter strict(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .parseDefaulting(ChronoField.ERA, 1).toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT);
    }
}
