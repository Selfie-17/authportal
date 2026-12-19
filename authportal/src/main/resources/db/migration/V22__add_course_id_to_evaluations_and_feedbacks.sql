-- ==============================================================================
-- V22: Add nullable course_id to student_evaluations and teacher_feedbacks
--
-- Scope: Enables subject/lab-specific evaluation and feedback isolation for
-- Semester 2 and future semesters while preserving 100% of existing Semester 1
-- records untouched (course_id remains NULL, course_key = 0).
-- ==============================================================================

ALTER TABLE student_evaluations
    ADD COLUMN course_id BIGINT NULL AFTER semester,
    ADD COLUMN course_key BIGINT GENERATED ALWAYS AS (IFNULL(course_id, 0)) STORED AFTER course_id,
    ADD INDEX idx_eval_course_id (course_id),
    ADD CONSTRAINT fk_eval_course FOREIGN KEY (course_id) REFERENCES academic_lab_courses(id);

ALTER TABLE student_evaluations
    DROP INDEX uq_eval_student_week_provider_sem,
    ADD UNIQUE KEY uq_eval_student_week_provider_sem_course (student_id, week, provider, semester, course_key);

ALTER TABLE teacher_feedbacks
    ADD COLUMN course_id BIGINT NULL AFTER semester,
    ADD COLUMN course_key BIGINT GENERATED ALWAYS AS (IFNULL(course_id, 0)) STORED AFTER course_id,
    ADD INDEX idx_feedback_course_id (course_id),
    ADD CONSTRAINT fk_feedback_course FOREIGN KEY (course_id) REFERENCES academic_lab_courses(id);

ALTER TABLE teacher_feedbacks
    DROP INDEX uq_feedback_student_week_sem,
    ADD UNIQUE KEY uq_feedback_student_week_sem_course (student_id, week, semester, course_key);
