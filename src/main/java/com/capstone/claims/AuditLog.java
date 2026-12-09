package com.capstone.claims;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "audit_logs")
class AuditLog {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false)
    Long claimId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24)
    ClaimStatus status;
    @Column(nullable = false, length = 500)
    String note;
    @Column(nullable = false)
    Instant createdAt;

    protected AuditLog() {}

    AuditLog(Claim claim, String note) {
        claimId = claim.id;
        status = claim.status;
        this.note = note;
        createdAt = Instant.now();
    }
}
