CREATE TABLE IF NOT EXISTS claims_records (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    reference VARCHAR(80) NOT NULL,
    provider VARCHAR(120) NOT NULL,
    amount DECIMAL(14,2) NOT NULL,
    risk_score INTEGER NOT NULL,
    status VARCHAR(24) NOT NULL,
    findings MEDIUMTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    version BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    note VARCHAR(500) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_audit_claim FOREIGN KEY (claim_id) REFERENCES claims_records(id)
);
