package com.capstone.claims;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class AiExplanation {
    private final String endpoint;
    private final String key;
    private final String model;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    AiExplanation(@Value("${audit.ai.endpoint}") String endpoint,
                  @Value("${audit.ai.key}") String key,
                  @Value("${audit.ai.model}") String model) {
        this.endpoint = endpoint;
        this.key = key;
        this.model = model;
    }

    boolean enabled() {
        return !key.isBlank() && !model.isBlank() && endpoint.startsWith("https://");
    }

    String explain(List<ClaimAnalyzer.Finding> findings) {
        if (!enabled() || findings.isEmpty()) return "";
        var categories = findings.stream().map(ClaimAnalyzer.Finding::type).distinct().toList();
        try {
            String payload = json.writeValueAsString(Map.of("model", model, "messages", List.of(
                    Map.of("role", "system", "content",
                            "Write a short audit checklist based only on these finding categories. "
                            + "Do not infer facts, diagnose fraud, or make a claim decision."),
                    Map.of("role", "user", "content", String.join(", ", categories)))));
            var request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return "";
            String content = json.readTree(response.body()).path("choices").path(0)
                    .path("message").path("content").asText("").strip();
            return content.substring(0, Math.min(content.length(), 1000));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "";
        } catch (Exception ex) {
            return "";
        }
    }
}
