CREATE TABLE student_roster (
    student_id VARCHAR(32) NOT NULL PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    email VARCHAR(255) NOT NULL,
    branch VARCHAR(50) NOT NULL,
    academic_year VARCHAR(50) NOT NULL,
    section VARCHAR(50) NOT NULL,
    version INT NOT NULL DEFAULT 0,
    CONSTRAINT uq_student_roster_email UNIQUE (email),
    INDEX idx_student_roster_section (branch, academic_year, section)
);
