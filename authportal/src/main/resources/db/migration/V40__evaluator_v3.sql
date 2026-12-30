-- Evaluator V3: Gemini reads the record, Qwen evaluates. Only additions; V1 and V2 do not use any of this.
-- Which models and settings a job was queued with, so that a later change of settings does not change the history.
ALTER TABLE lab_evaluation_jobs ADD COLUMN config_json TEXT NULL;

-- What Gemini read in one document. The same document with the same model and prompt is read only once.
CREATE TABLE lab_document_extractions (
    id CHAR(36) PRIMARY KEY,
    content_sha CHAR(64) NOT NULL,
    config_sha CHAR(64) NOT NULL,
    provider VARCHAR(40) NOT NULL,
    model VARCHAR(100) NOT NULL,
    config_json TEXT NOT NULL,
    state VARCHAR(16) NOT NULL,
    page_count INT NOT NULL,
    lease_id CHAR(36) NULL,
    lease_until BIGINT NOT NULL DEFAULT 0,
    created_ms BIGINT NOT NULL,
    finished_ms BIGINT NULL,
    UNIQUE KEY uq_lab_extraction (content_sha, config_sha)
) ENGINE=InnoDB;

-- PENDING: not read yet. OK, EMPTY and UNREAD are final. FAILED: read again at the next try.
CREATE TABLE lab_extraction_pages (
    extraction_id CHAR(36) NOT NULL,
    page INT NOT NULL,
    state VARCHAR(16) NOT NULL,
    text MEDIUMTEXT NULL,
    blocks_json MEDIUMTEXT NULL,
    unclear_json TEXT NULL,
    raw_key VARCHAR(255) NULL,
    saved_ms BIGINT NULL,
    PRIMARY KEY (extraction_id, page),
    FOREIGN KEY (extraction_id) REFERENCES lab_document_extractions (id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- One student of a V3 job. Reading and evaluation have their own state, so either can be repeated alone.
CREATE TABLE lab_evaluation_tasks (
    id CHAR(36) PRIMARY KEY,
    job_id CHAR(36) NOT NULL,
    job_ms BIGINT NOT NULL,
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    handin_id BIGINT NOT NULL,
    revision INT NOT NULL,
    extraction_id CHAR(36) NULL,
    ocr_state VARCHAR(16) NOT NULL,
    ocr_attempts INT NOT NULL DEFAULT 0,
    ocr_reused BOOLEAN NOT NULL DEFAULT FALSE,
    ocr_queued_ms BIGINT NOT NULL,
    ocr_started_ms BIGINT NULL,
    ocr_finished_ms BIGINT NULL,
    ocr_work_ms BIGINT NOT NULL DEFAULT 0,
    pdf_work_ms BIGINT NOT NULL DEFAULT 0,
    eval_state VARCHAR(16) NOT NULL,
    eval_attempts INT NOT NULL DEFAULT 0,
    eval_queued_ms BIGINT NULL,
    eval_started_ms BIGINT NULL,
    eval_finished_ms BIGINT NULL,
    report_saved_ms BIGINT NULL,
    next_ms BIGINT NOT NULL DEFAULT 0,
    lease_id CHAR(36) NULL,
    lease_until BIGINT NOT NULL DEFAULT 0,
    manual_retries INT NOT NULL DEFAULT 0,
    stage VARCHAR(100) NOT NULL DEFAULT '',
    note VARCHAR(1000) NULL,
    message VARCHAR(400) NOT NULL DEFAULT '',
    result_json LONGTEXT NULL,
    timing_json LONGTEXT NULL,
    UNIQUE KEY uq_lab_eval_task (job_id, work_id, student_id),
    KEY idx_lab_eval_task_ocr (ocr_state, next_ms),
    KEY idx_lab_eval_task_eval (eval_state, next_ms),
    FOREIGN KEY (job_id) REFERENCES lab_evaluation_jobs (id) ON DELETE CASCADE,
    FOREIGN KEY (extraction_id) REFERENCES lab_document_extractions (id) ON DELETE SET NULL
) ENGINE=InnoDB;

-- Every request to Gemini, also the failed ones. Numbers and fixed words only.
CREATE TABLE lab_extraction_calls (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    extraction_id CHAR(36) NOT NULL,
    task_id CHAR(36) NULL,
    page INT NOT NULL,
    attempt INT NOT NULL,
    started_ms BIGINT NOT NULL,
    duration_ms BIGINT NOT NULL,
    result VARCHAR(40) NOT NULL,
    http_status INT NULL,
    input_tokens BIGINT NULL,
    output_tokens BIGINT NULL,
    KEY idx_lab_extraction_call_task (task_id),
    FOREIGN KEY (extraction_id) REFERENCES lab_document_extractions (id) ON DELETE CASCADE,
    FOREIGN KEY (task_id) REFERENCES lab_evaluation_tasks (id) ON DELETE SET NULL
) ENGINE=InnoDB;
