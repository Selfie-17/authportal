package com.selva.authportal.service;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SubmissionsOverviewTest {

    @Autowired
    private AcademicWorkService academicWorkService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    private User teacherA;
    private User teacherB;
    private User admin;
    private long labA;
    private long labB;
    private long workA1;
    private long workA2Empty;
    private long workB1;
    private long handinA1Student1;

    private AcademicWorkService.SubmissionsOverviewFilter emptyFilter() {
        return new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, null, null, null, null, 0, 200
        );
    }

    @BeforeEach
    void setUp() {
        teacherA = userRepository.save(User.builder()
                .name("Teacher Alpha")
                .email("alpha-ov@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());
        teacherB = userRepository.save(User.builder()
                .name("Teacher Beta")
                .email("beta-ov@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());
        admin = userRepository.save(User.builder()
                .name("Portal Admin")
                .email("admin-ov@rguktn.ac.in")
                .role(Role.ADMIN)
                .authProvider(AuthProvider.GOOGLE)
                .enabled(true)
                .build());

        // Students
        jdbc.update("""
                INSERT INTO student_roster(student_id, name, email, branch, academic_year, section)
                VALUES ('N980001', 'Asha One', 'n980001@rguktn.ac.in', 'CSE', 'E2', 'CSE-01'),
                       ('N980002', 'Bala Two', 'n980002@rguktn.ac.in', 'CSE', 'E2', 'CSE-01'),
                       ('N980003', 'Chitra Three', 'n980003@rguktn.ac.in', 'CSE AI & ML', 'E1', 'CSE-AIML-01')
                """, Map.of());

        // Sections
        jdbc.update("""
                INSERT INTO academic_sections(session_year, semester, branch, year_level, section_name)
                VALUES (2098, 2, 'CSE', 'E2', 'CSE-01'),
                       (2098, 2, 'CSE AI & ML', 'E1', 'CSE-AIML-01')
                """, Map.of());
        long secA = jdbc.queryForObject(
                "SELECT id FROM academic_sections WHERE session_year=2098 AND branch='CSE' AND section_name='CSE-01'",
                Map.of(), Long.class);
        long secB = jdbc.queryForObject(
                "SELECT id FROM academic_sections WHERE session_year=2098 AND branch='CSE AI & ML' AND section_name='CSE-AIML-01'",
                Map.of(), Long.class);

        jdbc.update("INSERT INTO academic_enrollments(session_year, semester, section_id, student_id) VALUES (2098, 2, :s, 'N980001'), (2098, 2, :s, 'N980002')", Map.of("s", secA));
        jdbc.update("INSERT INTO academic_enrollments(session_year, semester, section_id, student_id) VALUES (2098, 2, :s, 'N980003')", Map.of("s", secB));

        // Courses & Labs
        jdbc.update("""
                INSERT INTO academic_lab_courses(session_year, semester, branch, lab_name)
                VALUES (2098, 2, 'CSE', 'OV DSP Lab'),
                       (2098, 2, 'CSE AI & ML', 'OV ML Lab')
                """, Map.of());
        long courseA = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE session_year=2098 AND lab_name='OV DSP Lab'", Map.of(), Long.class);
        long courseB = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE session_year=2098 AND lab_name='OV ML Lab'", Map.of(), Long.class);

        jdbc.update("INSERT INTO academic_labs(course_id, section_id) VALUES (:c, :s)", Map.of("c", courseA, "s", secA));
        labA = jdbc.queryForObject("SELECT id FROM academic_labs WHERE course_id=:c AND section_id=:s", Map.of("c", courseA, "s", secA), Long.class);
        jdbc.update("INSERT INTO academic_labs(course_id, section_id) VALUES (:c, :s)", Map.of("c", courseB, "s", secB));
        labB = jdbc.queryForObject("SELECT id FROM academic_labs WHERE course_id=:c AND section_id=:s", Map.of("c", courseB, "s", secB), Long.class);

        // Assignments
        jdbc.update("INSERT INTO academic_lab_faculty(lab_id, faculty_id) VALUES (:l, :f)", Map.of("l", labA, "f", teacherA.getId()));
        jdbc.update("INSERT INTO academic_lab_faculty(lab_id, faculty_id) VALUES (:l, :f)", Map.of("l", labB, "f", teacherB.getId()));

        long now = System.currentTimeMillis();
        jdbc.update("""
                INSERT INTO academic_work(lab_id, week_number, title, instructions, require_code, require_pdf, allow_late, deadline_ms, published_ms)
                VALUES (:labA, 1, 'Week 1 Signals', '', TRUE, TRUE, TRUE, :due, :pub),
                       (:labA, 2, 'Week 2 Transforms', '', TRUE, TRUE, TRUE, :due, :pub),
                       (:labB, 1, 'Week 1 Regression', '', TRUE, TRUE, TRUE, :due, :pub)
                """, Map.of("labA", labA, "labB", labB, "due", now + 86_400_000L, "pub", now));
        workA1 = jdbc.queryForObject("SELECT id FROM academic_work WHERE lab_id=:l AND week_number=1", Map.of("l", labA), Long.class);
        workA2Empty = jdbc.queryForObject("SELECT id FROM academic_work WHERE lab_id=:l AND week_number=2", Map.of("l", labA), Long.class);
        workB1 = jdbc.queryForObject("SELECT id FROM academic_work WHERE lab_id=:l AND week_number=1", Map.of("l", labB), Long.class);

        jdbc.update("""
                INSERT INTO academic_work_audience(work_id, student_id)
                VALUES (:w1, 'N980001'), (:w1, 'N980002'),
                       (:w2, 'N980001'), (:w2, 'N980002'),
                       (:wb, 'N980003')
                """, Map.of("w1", workA1, "w2", workA2Empty, "wb", workB1));

        // 1 late + reviewed handin for workA1; workA2Empty has 0 handins; workB1 has 1 on-time unreviewed handin
        jdbc.update("""
                INSERT INTO academic_handins(work_id, student_id, revision, submitted_ms, late, feedback, marks)
                VALUES (:w1, 'N980001', 1, :now, TRUE, 'Good work', 92.50),
                       (:wb, 'N980003', 1, :now, FALSE, NULL, NULL)
                """, Map.of("w1", workA1, "wb", workB1, "now", now));
        handinA1Student1 = jdbc.queryForObject(
                "SELECT id FROM academic_handins WHERE work_id=:w AND student_id='N980001'",
                Map.of("w", workA1), Long.class);
        long handinB1Student3 = jdbc.queryForObject(
                "SELECT id FROM academic_handins WHERE work_id=:w AND student_id='N980003'",
                Map.of("w", workB1), Long.class);
        jdbc.update("""
                INSERT INTO academic_handin_files(handin_id, storage_key, filename)
                VALUES (:h1, 'test/exp1.c', 'experiment1.c'),
                       (:h1, 'test/report1.pdf', 'lab_report.pdf'),
                       (:h3, 'test/model.py', 'regression.py')
                """, Map.of("h1", handinA1Student1, "h3", handinB1Student3));
    }

    @Test
    @SuppressWarnings("unchecked")
    void facultySeesOnlyAssignedLabsAndNoOtherFacultyInfo() {
        // Even if teacherA supplies teacherB's facultyId, backend ignores it and scopes strictly to teacherA
        var filter = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, teacherB.getId(), null, null, null, null, null, 0, 200
        );
        var res = academicWorkService.submissionsOverview(teacherA, filter);
        var rows = (List<Map<String, Object>>) res.get("rows");
        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(r -> {
            assertThat(((Number) r.get("labId")).longValue()).isEqualTo(labA);
            assertThat(r).doesNotContainKey("faculty");
            assertThat(r).doesNotContainKey("facultyNames");
        });

        var options = (Map<String, Object>) res.get("filterOptions");
        assertThat((List<?>) options.get("faculty")).isEmpty();

        var summary = (Map<String, Object>) res.get("summary");
        assertThat(((Number) summary.get("totalClassesWeeks")).longValue()).isEqualTo(2);
        assertThat(((Number) summary.get("totalSubmitted")).longValue()).isEqualTo(1);
        assertThat(((Number) summary.get("totalPending")).longValue()).isEqualTo(3);
        assertThat(((Number) summary.get("totalLate")).longValue()).isEqualTo(1);
        assertThat(((Number) summary.get("totalReviewed")).longValue()).isEqualTo(1);
    }

    @Test
    void facultyRequestingUnassignedLabOrWorkReceivesAccessDenied() {
        var labFilter = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, labB, null, null, null, null, 0, 200
        );
        assertThatThrownBy(() -> academicWorkService.submissionsOverview(teacherA, labFilter))
                .isInstanceOf(AccessDeniedException.class);

        var workFilter = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, workB1, null, null, null, 0, 200
        );
        assertThatThrownBy(() -> academicWorkService.submissionsOverview(teacherA, workFilter))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminSeesAllLabsAcrossFacultyAndFiltersWork() {
        var all = academicWorkService.submissionsOverview(admin, emptyFilter());
        var allRows = (List<Map<String, Object>>) all.get("rows");
        assertThat(allRows).hasSize(3);

        // Filter by facultyId = teacherB
        var byFac = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, teacherB.getId(), null, null, null, null, null, 0, 200
        );
        var facRows = (List<Map<String, Object>>) academicWorkService.submissionsOverview(admin, byFac).get("rows");
        assertThat(facRows).hasSize(1);
        assertThat(((Number) facRows.get(0).get("labId")).longValue()).isEqualTo(labB);
        assertThat(facRows.get(0).get("section")).isEqualTo("CSE-AIML-01");

        // Filter by status = LATE
        var byLate = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, null, null, "LATE", null, 0, 200
        );
        var lateRows = (List<Map<String, Object>>) academicWorkService.submissionsOverview(admin, byLate).get("rows");
        assertThat(lateRows).hasSize(1);
        assertThat(((Number) lateRows.get(0).get("workId")).longValue()).isEqualTo(workA1);

        // Filter by search = student name
        var bySearch = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, null, null, null, "chitra", 0, 200
        );
        var searchRows = (List<Map<String, Object>>) academicWorkService.submissionsOverview(admin, bySearch).get("rows");
        assertThat(searchRows).hasSize(1);
        assertThat(((Number) searchRows.get(0).get("labId")).longValue()).isEqualTo(labB);
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptySubmissionWeekCountsAllStudentsAsPending() {
        var filter = new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, workA2Empty, null, null, null, 0, 200
        );
        var rows = (List<Map<String, Object>>) academicWorkService.submissionsOverview(teacherA, filter).get("rows");
        assertThat(rows).hasSize(1);
        var row = rows.get(0);
        assertThat(((Number) row.get("enrolledCount")).intValue()).isEqualTo(2);
        assertThat(((Number) row.get("submittedCount")).intValue()).isZero();
        assertThat(((Number) row.get("pendingCount")).intValue()).isEqualTo(2);
        assertThat(((Number) row.get("lateCount")).intValue()).isZero();
        assertThat(((Number) row.get("reviewedCount")).intValue()).isZero();
    }

    @Test
    void reviewAuthorizationRemainsEnforced() {
        assertThatThrownBy(() -> academicWorkService.review(
                teacherB, handinA1Student1, new AcademicWorkService.ReviewInput("Unauthorized", BigDecimal.TEN)
        )).isInstanceOf(com.selva.authportal.exception.ResourceNotFoundException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void studentLevelSubmissionsReturnActualFilesAndIsolateFaculty() {
        // Teacher A sees only their assigned lab's students (4 student-week rows: 2 for w1, 2 for w2)
        var tRes = academicWorkService.submissionsStudents(teacherA, new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, teacherB.getId(), labA, workA1, null, null, null, 0, 25
        ));
        var tRows = (List<Map<String, Object>>) tRes.get("rows");
        assertThat(tRows).hasSize(2);
        var submitted = tRows.stream().filter(r -> "N980001".equals(r.get("studentId"))).findFirst().orElseThrow();
        var pending = tRows.stream().filter(r -> "N980002".equals(r.get("studentId"))).findFirst().orElseThrow();
        assertThat(submitted.get("submissionStatus")).isEqualTo("LATE");
        assertThat(submitted.get("reviewStatus")).isEqualTo("Graded");
        assertThat(submitted.get("reviewStatus")).isEqualTo("Graded");
        assertThat(submitted).doesNotContainKey("facultyNames");
        var files = (List<Map<String, Object>>) submitted.get("files");
        assertThat(files).extracting(f -> String.valueOf(f.get("filename")))
                .containsExactly("experiment1.c", "lab_report.pdf");

        assertThat(pending.get("submissionStatus")).isEqualTo("PENDING");
        assertThat(pending.get("handinId")).isNull();
        assertThat((List<?>) pending.get("files")).isEmpty();

        // Teacher A blocked from unassigned lab/work
        assertThatThrownBy(() -> academicWorkService.submissionsStudents(teacherA, new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, labB, null, null, null, null, 0, 25
        ))).isInstanceOf(AccessDeniedException.class);

        // Admin sees all 5 student-week rows and can search by filename
        var aAll = (List<Map<String, Object>>) academicWorkService.submissionsStudents(admin, emptyFilter()).get("rows");
        assertThat(aAll).hasSize(5);

        var aByFile = (List<Map<String, Object>>) academicWorkService.submissionsStudents(admin, new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, null, null, null, "regression.py", 0, 25
        )).get("rows");
        assertThat(aByFile).hasSize(1);
        assertThat(aByFile.get(0).get("studentId")).isEqualTo("N980003");
        assertThat(aByFile.get(0).get("facultyNames")).isEqualTo("Teacher Beta");

        // Admin filter by PENDING returns only unsubmitted rows (N980002 on w1, N980001+N980002 on w2)
        var aPending = (List<Map<String, Object>>) academicWorkService.submissionsStudents(admin, new AcademicWorkService.SubmissionsOverviewFilter(
                2098, 2, null, null, null, null, null, null, null, "PENDING", null, 0, 25
        )).get("rows");
        assertThat(aPending).hasSize(3);
        assertThat(aPending).allSatisfy(r -> assertThat(r.get("submissionStatus")).isEqualTo("PENDING"));
    }
}
