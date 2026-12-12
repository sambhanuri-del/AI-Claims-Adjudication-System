package com.capstone.claims;

import java.util.Map;
import org.springframework.stereotype.Service;

@Service
class PrivacyAi {
    private final AiExplanation remote;
    private final ReviewStore store;
    private final RedactionService redaction;

    PrivacyAi(AiExplanation remote, ReviewStore store, RedactionService redaction) {
        this.remote = remote;
        this.store = store;
        this.redaction = redaction;
    }

    boolean available() {
        return remote.enabled();
    }

    Map<String, String> summarize(ReviewStore.Review review, boolean confirmed) {
        if (!confirmed) throw new IllegalArgumentException("Confirm that finding types can be shared for an AI explanation.");
        if (!available()) return Map.of("summary", "", "status", "UNAVAILABLE");

        // Finding types are fixed application labels. No extracts, names, amounts or uploaded files are sent.
        var categories = review.snapshot().findings().stream()
                .filter(finding -> finding.points() > 0 && !"DISMISSED".equals(review.statuses().get(finding.id())))
                .map(ReviewEngine.Finding::type).distinct().sorted().toList();
        if (categories.isEmpty()) return Map.of("summary", "", "status", "NO_FINDINGS");
        var masked = redaction.redact(String.join(", ", categories));
        String body = remote.payload(masked.text());
        String summary = remote.send(body);
        String status = summary.isBlank() ? "UNAVAILABLE" : "COMPLETED";
        store.recordAi(review.claimId(), String.join(",", masked.fields()), body.length(), status);
        return Map.of("summary", summary, "status", status);
    }
}
