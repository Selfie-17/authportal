-- Private admin queue. No writes or links to student-visible reviews.
CREATE TABLE lab_evaluation_jobs (
    id CHAR(36) PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    created_ms BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    work_ids TEXT NOT NULL,
    request_json LONGTEXT NOT NULL,
    lease_id CHAR(36),
    lease_until BIGINT NOT NULL DEFAULT 0,
    attempts INT NOT NULL DEFAULT 0,
    reports INT NOT NULL DEFAULT 0,
    skipped INT NOT NULL DEFAULT 0,
    message VARCHAR(400) NOT NULL DEFAULT '',
    notification VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    result_json LONGTEXT,
    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE,
    INDEX idx_lab_eval_claim (state,lease_until,created_ms),
    INDEX idx_lab_eval_owner (owner_id,created_ms)
);
