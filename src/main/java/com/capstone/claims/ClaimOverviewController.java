package com.capstone.claims;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/claims/{id}")
class ClaimOverviewController {
    record FindingGroup(String title, int count, List<String> explanations) {}
    record Overview(String hospital, String networkStatus, BigDecimal estimatedPayable,
                    List<FindingGroup> findings, boolean aiAvailable) {}
    record Consent(Boolean confirmed) {}

    private final ReviewService review;
    private final ReviewStore store;
    private final PrivacyAi ai;

    ClaimOverviewController(ReviewService review, ReviewStore store, PrivacyAi ai) {
        this.review = review;
        this.store = store;
        this.ai = ai;
    }

    @GetMapping("/overview")
    Overview overview(@PathVariable long id) {
        var saved = store.find(id);
        if (saved == null) return new Overview(null, null, null, null, false);
        var grouped = saved.snapshot().findings().stream()
                .filter(finding -> finding.points() > 0 && !"DISMISSED".equals(saved.statuses().get(finding.id())))
                .collect(Collectors.groupingBy(ReviewEngine.Finding::type, java.util.LinkedHashMap::new,
                        Collectors.toList()));
        var findings = grouped.entrySet().stream().map(entry -> new FindingGroup(entry.getKey(),
                entry.getValue().size(), entry.getValue().stream().map(ReviewEngine.Finding::explanation).distinct().toList()))
                .toList();
        var hospital = saved.snapshot().network().hospital();
        return new Overview(hospital == null ? null : hospital.name(),
                hospital == null ? null : saved.snapshot().network().status(), review.simulate(id, null).payable(),
                findings, ai.available() && !findings.isEmpty());
    }

    @PostMapping("/ai-summary")
    Map<String, String> summarize(@PathVariable long id, @RequestBody Consent consent) {
        return ai.summarize(review.require(id), Boolean.TRUE.equals(consent.confirmed()));
    }
}
