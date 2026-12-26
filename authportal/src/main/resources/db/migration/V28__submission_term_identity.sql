-- A student's submission is identified by its term as well, so next year's Week 1 never replaces this year's.
-- Existing rows keep NULL terms (key 0); only new uploads store a term.
ALTER TABLE submissions
    ADD COLUMN session_key INT GENERATED ALWAYS AS (IFNULL(session_year, 0)) STORED,
    ADD COLUMN semester_key TINYINT GENERATED ALWAYS AS (IFNULL(semester, 0)) STORED;

ALTER TABLE submissions
    ADD UNIQUE KEY uq_submission_identity (user_id, week, year, section, course_key, session_key, semester_key),
    DROP INDEX uq_user_week_year_sec_course,
    ALTER COLUMN training_consent SET DEFAULT FALSE;
