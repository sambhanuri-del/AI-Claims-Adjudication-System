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

CREATE TABLE IF NOT EXISTS review_cases (
    claim_id BIGINT PRIMARY KEY,
    provider_id VARCHAR(24),
    provider_name VARCHAR(120),
    snapshot MEDIUMTEXT NOT NULL,
    original_score INTEGER NOT NULL,
    provider_index INTEGER NOT NULL,
    price_deviation DECIMAL(10,6),
    estimated_payable DECIMAL(14,2),
    FOREIGN KEY (claim_id) REFERENCES claims_records(id)
);

CREATE TABLE IF NOT EXISTS review_findings (
    claim_id BIGINT NOT NULL,
    finding_id VARCHAR(32) NOT NULL,
    finding_type VARCHAR(100) NOT NULL,
    severity VARCHAR(12) NOT NULL,
    points INTEGER NOT NULL,
    review_status VARCHAR(16) NOT NULL,
    note VARCHAR(500) NOT NULL,
    PRIMARY KEY (claim_id,finding_id),
    FOREIGN KEY (claim_id) REFERENCES review_cases(claim_id)
);

CREATE TABLE IF NOT EXISTS review_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT NOT NULL,
    finding_id VARCHAR(32) NOT NULL,
    previous_status VARCHAR(16) NOT NULL,
    new_status VARCHAR(16) NOT NULL,
    note VARCHAR(500) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    FOREIGN KEY (claim_id,finding_id) REFERENCES review_findings(claim_id,finding_id)
);

CREATE TABLE IF NOT EXISTS ai_review_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT NOT NULL,
    redacted_fields VARCHAR(120) NOT NULL,
    character_count INTEGER NOT NULL,
    outcome VARCHAR(20) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    FOREIGN KEY (claim_id) REFERENCES review_cases(claim_id)
);

CREATE TABLE IF NOT EXISTS review_timeline_scenarios (
    claim_id BIGINT PRIMARY KEY,
    admission_date DATE,
    discharge_date DATE,
    saved_at TIMESTAMP(6) NOT NULL,
    FOREIGN KEY (claim_id) REFERENCES review_cases(claim_id)
);

CREATE TABLE IF NOT EXISTS claim_policy_periods (
    claim_id BIGINT PRIMARY KEY,
    start_date DATE,
    end_date DATE,
    FOREIGN KEY (claim_id) REFERENCES review_cases(claim_id)
);

CREATE TABLE IF NOT EXISTS auth_accounts (
    username VARCHAR(32) PRIMARY KEY,
    password_hash VARCHAR(100) NOT NULL
);
