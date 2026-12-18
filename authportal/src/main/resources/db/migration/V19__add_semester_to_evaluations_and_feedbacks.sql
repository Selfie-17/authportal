ALTER TABLE student_evaluations
    ADD COLUMN semester INT NOT NULL DEFAULT 1 AFTER week_number,
    DROP INDEX uq_eval_student_week_provider,
    ADD CONSTRAINT uq_eval_student_week_provider_sem UNIQUE (student_id, week, provider, semester);

CREATE INDEX idx_eval_semester ON student_evaluations (semester);

ALTER TABLE teacher_feedbacks
    ADD COLUMN semester INT NOT NULL DEFAULT 1 AFTER week,
    DROP INDEX uq_feedback_student_week,
    ADD CONSTRAINT uq_feedback_student_week_sem UNIQUE (student_id, week, semester);

CREATE INDEX idx_feedback_semester ON teacher_feedbacks (semester);
