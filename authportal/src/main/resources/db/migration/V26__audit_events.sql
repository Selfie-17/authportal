-- Record of sensitive actions. actor_id has no foreign key so records outlive accounts.
CREATE TABLE audit_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_ms BIGINT NOT NULL,
    actor_id BIGINT NULL,
    actor_role VARCHAR(20) NOT NULL,
    action VARCHAR(60) NOT NULL,
    target_type VARCHAR(40) NOT NULL,
    target_id VARCHAR(80) NULL,
    outcome VARCHAR(20) NOT NULL,
    details VARCHAR(500) NULL,
    request_id VARCHAR(36) NULL,
    KEY idx_audit_time (created_ms, id),
    KEY idx_audit_action (action, created_ms),
    KEY idx_audit_actor (actor_id, created_ms),
    KEY idx_audit_target (target_type, target_id, created_ms)
) ENGINE=InnoDB;
