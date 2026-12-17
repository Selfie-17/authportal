CREATE TABLE academic_faculty (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    department VARCHAR(80) NOT NULL,
    email VARCHAR(255) NULL,
    user_id BIGINT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_academic_faculty_name (name),
    UNIQUE KEY uq_academic_faculty_email (email),
    UNIQUE KEY uq_academic_faculty_user (user_id),
    FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE academic_lab_allocations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_year INT NOT NULL,
    semester TINYINT NOT NULL,
    subject_name VARCHAR(120) NOT NULL,
    department_label VARCHAR(120) NOT NULL,
    year_level VARCHAR(50) NOT NULL,
    target_branches VARCHAR(120) NOT NULL,
    faculty_id BIGINT NOT NULL,
    allocated_count INT NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'ALLOCATED',
    notes VARCHAR(500) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_lab_allocation_offering (session_year, semester, subject_name, department_label),
    KEY idx_lab_allocation_faculty (faculty_id),
    KEY idx_lab_allocation_scope (session_year, semester),
    FOREIGN KEY (faculty_id) REFERENCES academic_faculty(id)
) ENGINE=InnoDB;

