package com.capstone.claims;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class DemoCatalog {
    private final Properties config = new Properties();
    private final List<ReviewEngine.Hospital> hospitals;
    private final Map<String, ReviewEngine.Procedure> procedures;

    DemoCatalog() throws IOException {
        try (var input = new ClassPathResource("demo-assumptions.properties").getInputStream()) {
            config.load(input);
        }
        hospitals = rows("demo-hospitals.tsv").stream().map(f -> new ReviewEngine.Hospital(
                f[0],f[1],f[2],f[3],Boolean.parseBoolean(f[4]),Boolean.parseBoolean(f[5]),
                new BigDecimal(f[6]),Set.of(f[7].split(",")))).toList();
        var items = new LinkedHashMap<String,ReviewEngine.Procedure>();
        rows("demo-procedures.tsv").forEach(f -> items.put(f[0],new ReviewEngine.Procedure(
                f[0],new BigDecimal(f[1]),Integer.parseInt(f[2]),Integer.parseInt(f[3]),set(f[4]),set(f[5]))));
        procedures = Collections.unmodifiableMap(items);
    }

    List<ReviewEngine.Hospital> hospitals() { return hospitals; }
    Map<String, ReviewEngine.Procedure> procedures() { return procedures; }
    BigDecimal decimal(String key) { return new BigDecimal(config.getProperty(key)); }
    int day(String key) { return decimal(key).intValueExact(); }
    int points(String code) { return day("points." + code); }
    String category(String code) { return config.getProperty("category." + code, "other"); }
    Set<String> terms(String key) { return set(config.getProperty(key, "")); }
    String setting(String key) { return config.getProperty(key, ""); }

    static List<String[]> rows(String name) throws IOException {
        try (var input = new ClassPathResource(name).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> line.split("\\t", -1)).toList();
        }
    }

    private static Set<String> set(String csv) { return csv.isEmpty() ? Set.of() : Set.of(csv.split(",")); }
}
