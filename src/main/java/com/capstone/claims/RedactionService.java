package com.capstone.claims;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
class RedactionService {
    record Result(String text,List<String> fields) {}
    private final DemoCatalog catalog;
    RedactionService(DemoCatalog catalog) {this.catalog=catalog;}

    Result redact(String text) {
        Set<String> matches=new LinkedHashSet<>();
        for(String field:List.of("name","identifier","address","email","aadhaar","phone")) {
            String expression=catalog.setting("redact."+field);
            if(expression.isBlank()) continue;
            var matcher=Pattern.compile(expression).matcher(text);
            if(matcher.find()) {
                matches.add(field);
                text=matcher.replaceAll("[REDACTED "+field+"]");
            }
        }
        return new Result(text,List.copyOf(matches));
    }
}
