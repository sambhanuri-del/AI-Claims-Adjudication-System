package com.capstone.claims;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findByClaimIdOrderById(Long claimId);
}
