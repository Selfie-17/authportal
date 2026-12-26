-- Automatic report emails are stored together with the feedback that causes them, so a restart, a full queue or a
-- failure never loses one. Only one entry per report can be open; finished entries stay as history.
CREATE TABLE email_automation_queue (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    student_id VARCHAR(32) NOT NULL,
    week VARCHAR(64) NOT NULL,
    semester INT NOT NULL,
    session_year INT NOT NULL,
    course_id BIGINT NULL,
    course_key BIGINT GENERATED ALWAYS AS (COALESCE(course_id, 0)) STORED,
    state VARCHAR(16) NOT NULL DEFAULT 'WAITING',
    active TINYINT NULL DEFAULT 1,
    attempts INT NOT NULL DEFAULT 0,
    message VARCHAR(400) NULL,
    created_ms BIGINT NOT NULL,
    updated_ms BIGINT NOT NULL,
    next_ms BIGINT NOT NULL,
    UNIQUE KEY uq_email_automation_open (student_id, week, semester, session_year, course_key, active),
    KEY idx_email_automation_due (state, next_ms),
    KEY idx_email_automation_recent (updated_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
