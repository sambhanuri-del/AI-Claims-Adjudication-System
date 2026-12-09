package com.capstone.claims;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "claims_records")
class Claim {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Version
    long version;
    @Column(nullable = false, length = 80)
    String reference;
    @Column(nullable = false, length = 120)
    String provider;
    @Column(nullable = false, precision = 14, scale = 2)
    BigDecimal amount;
    @Column(nullable = false)
    int riskScore;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24)
    ClaimStatus status;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    String findings;
    @Column(nullable = false)
    Instant createdAt;

    protected Claim() {}

    Claim(String reference, String provider, BigDecimal amount, int score, String findings) {
        this.reference = reference;
        this.provider = provider;
        this.amount = amount;
        this.riskScore = score;
        this.status = score >= 30 ? ClaimStatus.FLAGGED : ClaimStatus.PENDING_AUDIT;
        this.findings = findings;
        this.createdAt = Instant.now();
    }
}
