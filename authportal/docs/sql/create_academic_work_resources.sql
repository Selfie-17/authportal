-- Standalone SQL script (intentionally outside Flyway db/migration)
-- Creates academic_work_resources for attaching PDF manuals, source files, READMEs, and sample outputs to academic_work.

CREATE TABLE IF NOT EXISTS academic_work_resources (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    work_id BIGINT NOT NULL,
    display_name VARCHAR(200) NOT NULL,
    original_filename VARCHAR(200) NOT NULL,
    resource_type VARCHAR(30) NOT NULL,
    storage_key VARCHAR(255) NOT NULL,
    mime_type VARCHAR(120) NOT NULL,
    file_size BIGINT NOT NULL,
    display_order INT NOT NULL DEFAULT 0,
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_academic_work_resource_name (work_id, original_filename),
    KEY idx_academic_work_resources_work (work_id, display_order, id),
    CONSTRAINT fk_academic_work_resources_work FOREIGN KEY (work_id) REFERENCES academic_work(id) ON DELETE CASCADE,
    CONSTRAINT fk_academic_work_resources_user FOREIGN KEY (created_by) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB;
