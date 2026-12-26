-- Evaluations and feedback now record the academic session they belong to, so a new year can never
-- overwrite an older one. Existing rows keep session_year NULL: their session is not guessed here.
ALTER TABLE student_evaluations
    ADD COLUMN session_year INT NULL AFTER semester,
    ADD COLUMN session_key INT GENERATED ALWAYS AS (IFNULL(session_year, 0)) STORED AFTER session_year,
    ADD COLUMN score_edited_at DATETIME(6) NULL AFTER final_score;

ALTER TABLE student_evaluations
    ADD UNIQUE KEY uq_eval_identity (student_id, week, provider, semester, session_key, course_key),
    DROP INDEX uq_eval_student_week_provider_sem_course;

ALTER TABLE teacher_feedbacks
    ADD COLUMN session_year INT NULL AFTER semester,
    ADD COLUMN session_key INT GENERATED ALWAYS AS (IFNULL(session_year, 0)) STORED AFTER session_year;

ALTER TABLE teacher_feedbacks
    ADD UNIQUE KEY uq_feedback_identity (student_id, week, semester, session_key, course_key),
    DROP INDEX uq_feedback_student_week_sem_course;

-- updated_at is kept: this is not a change made by a teacher.
-- A subject belongs to exactly one session, so rows that already have a subject have a certain session.
UPDATE student_evaluations e JOIN academic_lab_courses c ON c.id = e.course_id SET e.session_year = c.session_year, e.updated_at = e.updated_at;
UPDATE teacher_feedbacks f JOIN academic_lab_courses c ON c.id = f.course_id SET f.session_year = c.session_year, f.updated_at = f.updated_at;
