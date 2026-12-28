-- A forced re-run is a new job, so the reports of earlier runs stay as they were. It never sends an email.
ALTER TABLE lab_evaluation_jobs
    ADD COLUMN rerun_of CHAR(36) NULL,
    ADD COLUMN run_no INT NOT NULL DEFAULT 1,
    ADD COLUMN silent BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX idx_lab_eval_rerun (rerun_of);

-- Text read from the handwritten record and the printable report. Kept apart from result_json, so that opening a job stays fast.
CREATE TABLE lab_evaluation_artifacts (
    job_id CHAR(36) NOT NULL,
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    transcript LONGTEXT NULL,
    report_html LONGTEXT NULL,
    PRIMARY KEY (job_id, work_id, student_id),
    FOREIGN KEY (job_id) REFERENCES lab_evaluation_jobs (id) ON DELETE CASCADE
) ENGINE=InnoDB;
