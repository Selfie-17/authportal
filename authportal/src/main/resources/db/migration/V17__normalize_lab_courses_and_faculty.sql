CREATE TABLE academic_lab_courses (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_year INT NOT NULL,
    semester TINYINT NOT NULL,
    branch VARCHAR(50) NOT NULL,
    lab_name VARCHAR(120) NOT NULL,
    UNIQUE KEY uq_academic_lab_course (session_year, semester, branch, lab_name)
) ENGINE=InnoDB;

INSERT INTO academic_lab_courses (session_year, semester, branch, lab_name)
SELECT s.session_year, s.semester, s.branch, MIN(l.lab_name)
FROM academic_labs l JOIN academic_sections s ON s.id = l.section_id
GROUP BY s.session_year, s.semester, s.branch, LOWER(l.lab_name);

ALTER TABLE academic_labs ADD COLUMN course_id BIGINT NULL;

UPDATE academic_labs l
JOIN academic_sections s ON s.id = l.section_id
JOIN academic_lab_courses c ON c.session_year = s.session_year AND c.semester = s.semester
    AND c.branch = s.branch AND LOWER(c.lab_name) = LOWER(l.lab_name)
SET l.course_id = c.id;

CREATE TABLE academic_lab_faculty (
    lab_id BIGINT NOT NULL,
    faculty_id BIGINT NOT NULL,
    PRIMARY KEY (lab_id, faculty_id),
    KEY idx_academic_faculty_labs (faculty_id, lab_id),
    FOREIGN KEY (lab_id) REFERENCES academic_labs(id),
    FOREIGN KEY (faculty_id) REFERENCES users(id)
) ENGINE=InnoDB;

INSERT INTO academic_lab_faculty (lab_id, faculty_id)
SELECT id, faculty_id FROM academic_labs WHERE faculty_id IS NOT NULL;

ALTER TABLE academic_labs
    MODIFY course_id BIGINT NOT NULL,
    ADD CONSTRAINT fk_academic_offering_course FOREIGN KEY (course_id) REFERENCES academic_lab_courses(id),
    ADD UNIQUE KEY uq_academic_offering (section_id, course_id),
    DROP FOREIGN KEY academic_labs_ibfk_2,
    DROP INDEX uq_academic_lab,
    DROP COLUMN lab_name,
    DROP COLUMN faculty_id;
