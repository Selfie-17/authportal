-- ==============================================================================
-- V23: Add course_id, faculty_id, semester, session_year to submissions
--
-- Scope: Links student lab submissions to their academic course/lab and
-- responsible faculty (via academic_lab_courses & academic_faculty), while
-- preserving all legacy submissions untouched (nullable columns, course_key=0).
-- ==============================================================================

ALTER TABLE submissions
    ADD COLUMN course_id BIGINT NULL AFTER branch,
    ADD COLUMN faculty_id BIGINT NULL AFTER course_id,
    ADD COLUMN semester TINYINT NULL AFTER faculty_id,
    ADD COLUMN session_year INT NULL AFTER semester,
    ADD COLUMN course_key BIGINT GENERATED ALWAYS AS (IFNULL(course_id, 0)) STORED AFTER session_year,
    ADD INDEX idx_submissions_course_id (course_id),
    ADD INDEX idx_submissions_faculty_id (faculty_id),
    ADD INDEX idx_submissions_term_course (session_year, semester, course_id),
    ADD CONSTRAINT fk_submissions_course FOREIGN KEY (course_id) REFERENCES academic_lab_courses(id),
    ADD CONSTRAINT fk_submissions_faculty FOREIGN KEY (faculty_id) REFERENCES academic_faculty(id);

ALTER TABLE submissions
    DROP INDEX uq_user_week_year_sec,
    ADD UNIQUE KEY uq_user_week_year_sec_course (user_id, week, year, section, course_key);
