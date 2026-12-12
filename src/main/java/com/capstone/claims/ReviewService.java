package com.capstone.claims;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class ReviewService {
    record FullReview(ReviewStore.Review review, ReviewEngine.Timeline timeline, List<ReviewStore.Event> events) {}
    private final ClaimAnalyzer analyzer;
    private final ClaimService claims;
    private final ReviewEngine engine;
    private final ReviewStore store;
    private final SettlementCalculator calculator;

    ReviewService(ClaimAnalyzer analyzer, ClaimService claims, ReviewEngine engine, ReviewStore store, SettlementCalculator calculator) {
        this.analyzer=analyzer; this.claims=claims; this.engine=engine; this.store=store; this.calculator=calculator;
    }

    @Transactional
    ClaimService.Detail submit(String ref,String provider,BigDecimal declared,String bill,String policy) {
        var analysis=analyzer.analyze(bill,policy,declared);
        var snapshot=engine.analyze(bill,policy,analysis,null);
        if(snapshot.network().hospital()!=null && provider.equals("Uploaded bill")) provider=snapshot.network().hospital().name();
        var created=claims.create(ref,provider,declared==null?analysis.total():declared,new ClaimService.StoredAudit(analysis,""));
        var review=store.create(created.claim().id(),snapshot,calculator.simulate(snapshot,null,Set.of()).payable());
        // JDBC updates the view score for History. Clear the managed claim before reading it back.
        if(review.riskScore()!=created.claim().riskScore()) {
            store.syncScore(created.claim().id(),review.riskScore(),calculator.simulate(snapshot,null,Set.of()).payable());
        }
        var summary=created.claim();
        String risk=review.riskScore()>=60?"HIGH":review.riskScore()>=30?"MEDIUM":"LOW";
        return new ClaimService.Detail(new ClaimService.Summary(summary.id(),summary.reference(),summary.provider(),
                summary.amount(),review.riskScore(),risk,summary.status(),summary.createdAt()),created.audit(),created.history());
    }

    @Transactional
    void delete(long id) {
        if (!store.delete(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report was not found.");
    }

    @Transactional(readOnly=true)
    FullReview get(long id) { return full(require(id)); }

    @Transactional(readOnly=true)
    ReviewEngine.Timeline previewTimeline(long id, LocalDate admission, LocalDate discharge) {
        return engine.timeline(require(id).snapshot(),admission,discharge);
    }

    @Transactional
    ReviewEngine.Timeline saveTimeline(long id, LocalDate admission, LocalDate discharge) {
        var saved=require(id);
        store.saveScenario(id,admission,discharge);
        return engine.timeline(saved.snapshot(),admission,discharge);
    }

    @Transactional(readOnly=true)
    ReviewEngine.Network previewHospital(long id,String selected) {
        var review=require(id);
        String bill=reconstruct(review.snapshot(),"Bill");
        String policy=reconstruct(review.snapshot(),"Policy");
        return engine.analyze(bill,policy,analyzer.analyze(bill,policy,null),selected).network();
    }

    private String reconstruct(ReviewEngine.Snapshot snapshot,String document) {
        return String.join("\n",snapshot.sources().stream().filter(source->source.document().equals(document))
                .map(ReviewEngine.Source::text).toList());
    }

    @Transactional(readOnly=true)
    SettlementCalculator.Result simulate(long id, SettlementCalculator.Options options) {
        var review=require(id);
        var dismissed=review.statuses().entrySet().stream().filter(e->e.getValue().equals("DISMISSED"))
                .map(java.util.Map.Entry::getKey).collect(Collectors.toSet());
        return calculator.simulate(review.snapshot(),options,dismissed);
    }

    @Transactional
    FullReview change(long id,String finding,String status,String note) {
        if(status==null || !Set.of("OPEN","CONFIRMED","DISMISSED","NEEDS_INFO").contains(status)) {
            throw new IllegalArgumentException("Select a valid finding status.");
        }
        if(note==null || note.isBlank() || note.strip().length()>500) throw new IllegalArgumentException("Enter a review note of up to 500 characters.");
        require(id);
        store.change(id,finding,status,note.strip());
        var updated=require(id);
        store.syncScore(id,updated.riskScore(),calculator.simulate(updated.snapshot(),null,Set.of()).payable());
        return full(updated);
    }

    ReviewStore.Review require(long id) {
        var review=store.find(id);
        if(review==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Detailed evidence is available for claims analyzed with the updated app.");
        return review;
    }

    private FullReview full(ReviewStore.Review review) {
        var scenario=store.scenario(review.claimId());
        return new FullReview(review,engine.timeline(review.snapshot(),scenario.admission(),scenario.discharge()),store.events(review.claimId()));
    }
}
