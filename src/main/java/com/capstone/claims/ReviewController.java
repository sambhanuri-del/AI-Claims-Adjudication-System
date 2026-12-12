package com.capstone.claims;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="audit.reviewer-api", havingValue="true")
@RequestMapping("/api/claims")
class ReviewController {
    record WhatIf(LocalDate admission, LocalDate discharge) {}
    record Decision(String status,String note) {}
    private final ReviewService reviews;
    private final ReviewStore store;
    private final DemoCatalog catalog;
    private final DemoFixtures fixtures;

    ReviewController(ReviewService reviews,ReviewStore store,DemoCatalog catalog,DemoFixtures fixtures) {
        this.reviews=reviews; this.store=store; this.catalog=catalog; this.fixtures=fixtures;
    }
    @GetMapping("/{id}/review")
    ReviewService.FullReview review(@PathVariable long id) { return reviews.get(id); }

    @GetMapping("/hospitals")
    List<ReviewEngine.Hospital> hospitals() { return catalog.hospitals(); }

    @PostMapping("/{id}/timeline")
    ReviewEngine.Timeline timeline(@PathVariable long id,@RequestBody WhatIf options) {
        return reviews.previewTimeline(id,options.admission,options.discharge);
    }
    @PutMapping("/{id}/timeline")
    ReviewEngine.Timeline saveTimeline(@PathVariable long id,@RequestBody WhatIf options) {
        return reviews.saveTimeline(id,options.admission,options.discharge);
    }
    @GetMapping("/{id}/network")
    ReviewEngine.Network network(@PathVariable long id,@RequestParam(required=false) String hospitalId) {
        return reviews.previewHospital(id,hospitalId);
    }
    @PostMapping("/{id}/simulate")
    SettlementCalculator.Result simulate(@PathVariable long id,@RequestBody SettlementCalculator.Options options) {
        return reviews.simulate(id,options);
    }
    @PatchMapping("/{id}/findings/{finding}")
    ReviewService.FullReview change(@PathVariable long id,@PathVariable String finding,@RequestBody Decision decision) {
        return reviews.change(id,finding,decision.status,decision.note);
    }
    @PostMapping("/demo/seed")
    Map<String,Integer> seed() throws java.io.IOException { return Map.of("inserted",fixtures.seed()); }

    @GetMapping("/analytics")
    ReviewStore.Dashboard analytics(@RequestParam(required=false) String provider,
            @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate from,@RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required=false) String severity) {
        return store.dashboard(provider,from,to,severity);
    }
}
