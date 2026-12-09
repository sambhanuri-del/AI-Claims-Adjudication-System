package com.capstone.claims;

enum ClaimStatus {
    PENDING_AUDIT, FLAGGED, APPROVED, REJECTED;

    boolean isFinalDecision() {
        return this == APPROVED || this == REJECTED;
    }
}
