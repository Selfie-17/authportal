CREATE TABLE academic_sections (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_year INT NOT NULL,
    semester TINYINT NOT NULL,
    branch VARCHAR(50) NOT NULL,
    year_level VARCHAR(50) NOT NULL,
    section_name VARCHAR(50) NOT NULL,
    UNIQUE KEY uq_academic_section (session_year, semester, branch, year_level, section_name)
) ENGINE=InnoDB;

CREATE TABLE academic_enrollments (
    session_year INT NOT NULL,
    semester TINYINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    section_id BIGINT NOT NULL,
    PRIMARY KEY (session_year, semester, student_id),
    FOREIGN KEY (student_id) REFERENCES student_roster(student_id),
    FOREIGN KEY (section_id) REFERENCES academic_sections(id)
) ENGINE=InnoDB;

CREATE TABLE academic_labs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    section_id BIGINT NOT NULL,
    lab_name VARCHAR(120) NOT NULL,
    faculty_id BIGINT NULL,
    UNIQUE KEY uq_academic_lab (section_id, lab_name),
    FOREIGN KEY (section_id) REFERENCES academic_sections(id),
    FOREIGN KEY (faculty_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE academic_work (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    lab_id BIGINT NOT NULL,
    week_number INT NOT NULL,
    title VARCHAR(150) NOT NULL,
    instructions TEXT NOT NULL,
    require_code BOOLEAN NOT NULL,
    require_pdf BOOLEAN NOT NULL,
    allow_late BOOLEAN NOT NULL,
    deadline_ms BIGINT NULL,
    published_ms BIGINT NULL,
    workbook_key VARCHAR(255) NULL,
    workbook_name VARCHAR(200) NULL,
    version INT NOT NULL DEFAULT 0,
    UNIQUE KEY uq_academic_week (lab_id, week_number),
    FOREIGN KEY (lab_id) REFERENCES academic_labs(id)
) ENGINE=InnoDB;

CREATE TABLE academic_work_audience (
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    PRIMARY KEY (work_id, student_id),
    FOREIGN KEY (work_id) REFERENCES academic_work(id),
    FOREIGN KEY (student_id) REFERENCES student_roster(student_id)
) ENGINE=InnoDB;

CREATE TABLE academic_handins (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    revision INT NOT NULL,
    submitted_ms BIGINT NOT NULL,
    late BOOLEAN NOT NULL,
    feedback VARCHAR(3000) NULL,
    marks DECIMAL(5,2) NULL,
    UNIQUE KEY uq_academic_handin (work_id, student_id, revision),
    FOREIGN KEY (work_id, student_id) REFERENCES academic_work_audience(work_id, student_id)
) ENGINE=InnoDB;

CREATE TABLE academic_handin_files (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    handin_id BIGINT NOT NULL,
    storage_key VARCHAR(255) NOT NULL,
    filename VARCHAR(200) NOT NULL,
    FOREIGN KEY (handin_id) REFERENCES academic_handins(id)
) ENGINE=InnoDB;

CREATE TABLE academic_email_challenges (
    user_id BIGINT PRIMARY KEY,
    challenge_hash BINARY(32) NOT NULL,
    expires_ms BIGINT NOT NULL,
    sent_ms BIGINT NOT NULL,
    first_sent_ms BIGINT NOT NULL,
    sent_count INT NOT NULL,
    attempts_left INT NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB;
