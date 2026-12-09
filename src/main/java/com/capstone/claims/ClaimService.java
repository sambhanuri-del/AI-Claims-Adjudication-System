package com.capstone.claims;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
class ClaimService {
    record Summary(Long id, String reference, String provider, BigDecimal amount,
                   int riskScore, String risk, ClaimStatus status, Instant createdAt) {}
    record Entry(ClaimStatus status, String note, Instant createdAt) {}
    record StoredAudit(ClaimAnalyzer.Result analysis, String aiExplanation) {}
    record Detail(Summary claim, StoredAudit audit, List<Entry> history) {}

    private final ClaimRepository claims;
    private final AuditLogRepository logs;
    private final JsonMapper json = JsonMapper.builder().build();

    ClaimService(ClaimRepository claims, AuditLogRepository logs) {
        this.claims = claims;
        this.logs = logs;
    }

    @Transactional(readOnly = true)
    List<Summary> list() {
        return claims.findTop100ByOrderByIdDesc().stream().map(this::summary).toList();
    }

    @Transactional(readOnly = true)
    Detail get(Long id) {
        return detail(find(id));
    }

    @Transactional
    Detail create(String reference, String provider, BigDecimal amount, StoredAudit audit) {
        Claim claim = claims.save(new Claim(reference, provider, amount, audit.analysis().score(),
                json.writeValueAsString(audit)));
        logs.save(new AuditLog(claim, "Preliminary audit completed."));
        return detail(claim);
    }

    @Transactional
    Detail decide(Long id, ClaimStatus status, String note) {
        if (status == null || !status.isFinalDecision()) {
            throw new IllegalArgumentException("Choose APPROVED or REJECTED.");
        }
        Claim claim = find(id);
        if (claim.status.isFinalDecision()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This claim already has a final decision.");
        }
        claim.status = status;
        claims.flush();
        logs.save(new AuditLog(claim, note));
        return detail(claim);
    }

    private Claim find(Long id) {
        return claims.findById(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Claim was not found."));
    }

    private Detail detail(Claim claim) {
        List<Entry> history = logs.findByClaimIdOrderById(claim.id).stream()
                .map(log -> new Entry(log.status, log.note, log.createdAt)).toList();
        return new Detail(summary(claim), json.readValue(claim.findings, StoredAudit.class), history);
    }

    private Summary summary(Claim claim) {
        String risk = claim.riskScore >= 60 ? "HIGH" : claim.riskScore >= 30 ? "MEDIUM" : "LOW";
        return new Summary(claim.id, claim.reference, claim.provider, claim.amount,
                claim.riskScore, risk, claim.status, claim.createdAt);
    }
}
