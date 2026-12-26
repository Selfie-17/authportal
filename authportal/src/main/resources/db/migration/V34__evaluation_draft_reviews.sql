-- What a teacher decided about an AI draft. The draft is kept here as it was, next to the reviewed marks, so the
-- history stays complete whatever happens to the evaluation job. One decision per draft.
CREATE TABLE lab_evaluation_reviews (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    job_id CHAR(36) NOT NULL,
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    handin_id BIGINT NOT NULL,
    revision INT NOT NULL,
    draft_ms BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    marks DECIMAL(5,2) NULL,
    feedback VARCHAR(3000) NULL,
    experiments JSON NULL,
    note VARCHAR(1000) NOT NULL DEFAULT '',
    previous_marks DECIMAL(5,2) NULL,
    previous_feedback VARCHAR(3000) NULL,
    draft LONGTEXT NOT NULL,
    reviewer_id BIGINT NULL,
    reviewed_ms BIGINT NOT NULL,
    UNIQUE KEY uq_lab_eval_review (job_id, work_id, student_id),
    KEY idx_lab_eval_review_work (work_id, student_id),
    KEY idx_lab_eval_review_handin (handin_id, draft_ms),
    FOREIGN KEY (reviewer_id) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB;
