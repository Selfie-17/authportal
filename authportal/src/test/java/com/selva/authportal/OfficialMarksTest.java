package com.selva.authportal;

import com.selva.authportal.dto.BatchPreviewRequest;
import com.selva.authportal.dto.BatchRecipientPreviewDTO;
import com.selva.authportal.dto.BatchSendRequest;
import com.selva.authportal.dto.StudentReportEmailRequest;
import com.selva.authportal.dto.TeacherEvaluationRowDTO;
import com.selva.authportal.dto.TeacherFeedbackRequest;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.AcademicWorkService.ReviewInput;
import com.selva.authportal.service.EmailBatchService;
import com.selva.authportal.service.EvaluationService;
import com.selva.authportal.service.OfficialMarks;
import com.selva.authportal.service.OfficialMarks.LabMark;
import com.selva.authportal.service.ReportEmailService;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Marks out of 10 from evaluation reports and marks out of 100 from lab submissions, side by side and never mixed. */
@SpringBootTest
class OfficialMarksTest {

    private static final int YEAR = 2094;
    private static final AcademicScope SCOPE = new AcademicScope(YEAR, 1, "MECH");
    private static final String ID = "N320001";

    @Autowired private UserRepository users;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EvaluationService evaluations;
    @Autowired private OfficialMarks marks;
    @Autowired private EmailBatchService batches;
    @Autowired private ReportEmailService emails;

    private LabFixture fixture;
    private User teacher;
    private User admin;
    private User student;
    private long courseA;
    private long courseB;
    private long labA;
    private long labB;

    @BeforeEach
    void setUp() {
        clean();
        fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Marks Teacher", "marks.t@example.test", Role.TEACHER);
        admin = fixture.user("Marks Admin", "marks.admin@example.test", Role.ADMIN);
        student = fixture.student(ID, SCOPE, "E2", "1");
        long section = fixture.section(SCOPE, "E2", "1");
        courseA = fixture.course(SCOPE, "MARKS A");
        courseB = fixture.course(SCOPE, "MARKS B");
        labA = fixture.lab(SCOPE, courseA, section, teacher);
        labB = fixture.lab(SCOPE, courseB, section, teacher);
        works.lab(teacher, labA);
        works.lab(teacher, labB);
    }

    @AfterEach
    void clean() {
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MECH'";
        for (String sql : List.of(
                "DELETE FROM student_evaluations WHERE student_id LIKE 'N32000%'",
                "DELETE FROM teacher_feedbacks WHERE student_id LIKE 'N32000%'",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MECH'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MECH'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MECH'",
                "DELETE FROM academic_lab_courses WHERE lab_name LIKE 'MARKS _'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N32000%'",
                "DELETE FROM academic_sections WHERE branch='MECH'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N32000%'",
                "DELETE FROM users WHERE email LIKE 'marks.%' OR email LIKE 'n32000%'")) {
            jdbc.update(sql);
        }
    }

    private long handIn(long lab, int week) throws Exception {
        Long id = jdbc.queryForObject("SELECT IF(published_ms IS NULL, 0, id) FROM academic_work WHERE lab_id=? AND week_number=?", Long.class, lab, week);
        return works.submit(student, id != 0 ? id : fixture.publishedWeek(teacher, lab, week), List.of(LabFixture.code("a.c"), LabFixture.pdf("r.pdf")));
    }

    private void labMark(long lab, int week, String value) throws Exception {
        works.review(teacher, handIn(lab, week), new ReviewInput("Lab feedback", new BigDecimal(value), 0));
    }

    private com.selva.authportal.dto.EvaluationUploadResponse report(int week, String score, Long course, int year, int semester) throws Exception {
        return evaluations.processJsonString("{\"students\":{\"" + ID + "\":{\"week\":\"Week " + week + "\",\"final_score\":\"" + score + "\"}}}",
                "gemini", semester, year, course);
    }

    private com.selva.authportal.dto.EvaluationUploadResponse report(int week, String score, Long course) throws Exception {
        return report(week, score, course, YEAR, 1);
    }

    private TeacherEvaluationRowDTO row(Long course, User actor) {
        return evaluations.getEvaluationGrid(1, YEAR, course, actor).getRows().stream()
                .filter(r -> r.getStudentId().equals(ID)).findFirst().orElse(null);
    }

    private List<BatchRecipientPreviewDTO> preview(int week, Long course) {
        BatchPreviewRequest request = new BatchPreviewRequest();
        request.setWeek("Week " + week);
        request.setSemester(1);
        request.setSessionYear(YEAR);
        request.setCourseId(course);
        return batches.previewBatch(request, teacher).getRecipients();
    }

    private ReportEmailService.Prepared email(int week, Long course, User actor) {
        return emails.prepare(StudentReportEmailRequest.builder().studentId(ID).week("Week " + week).semester(1).sessionYear(YEAR)
                .courseId(course).reportFormat("html").build(), "marks.t@example.test", actor);
    }

    @Test
    void eachWorkKeepsItsOwnSystemAndScale() throws Exception {
        report(1, "8 / 10", courseA);
        report(2, "15.5 / 20", courseA);
        labMark(labA, 3, "87.50");
        labMark(labB, 3, "0");
        handIn(labA, 4); // handed in, no marks yet

        for (User staff : List.of(teacher, admin)) {
            var row = row(null, staff);
            assertThat(row.getEvaluations().get("Week 1").getFinalScore()).isEqualTo("8 / 10");
            assertThat(row.getEvaluations().get("Week 2").getFinalScore()).isEqualTo("15.5 / 20");
            assertThat(row.getLabMarks().get("Week 3")).extracting(LabMark::subject, LabMark::score, LabMark::conflict)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("MARKS A", "87.5 / 100", false),
                            org.assertj.core.groups.Tuple.tuple("MARKS B", "0 / 100", false));
            assertThat(row.getLabMarks()).doesNotContainKeys("Week 1", "Week 2", "Week 4");
            assertThat(row.getEvaluations()).doesNotContainKeys("Week 3", "Week 4");
        }
        assertThat(row(courseB, teacher).getEvaluations()).isEmpty();
        assertThat(row(courseB, teacher).getLabMarks().get("Week 3")).singleElement().extracting(LabMark::courseId).isEqualTo(courseB);
        assertThat(evaluations.getEvaluationGrid(1, YEAR, null, teacher).getWeeks()).containsExactly("Week 1", "Week 2", "Week 3");
    }

    @Test
    void severalSubjectsOfOneWeekStandSideBySide() throws Exception {
        report(1, "8 / 10", courseA);
        report(1, "19 / 20", courseB);
        var row = row(null, teacher);
        assertThat(row.getEvaluations().get("Week 1").getSubject()).isEqualTo("MARKS A");
        assertThat(row.getMoreEvaluations().get("Week 1")).singleElement()
                .satisfies(c -> assertThat(c.getFinalScore() + c.getSubject()).isEqualTo("19 / 20MARKS B"));
        assertThat(preview(1, null)).extracting(BatchRecipientPreviewDTO::getSubject).containsExactlyInAnyOrder("MARKS A", "MARKS B");
        assertThat(email(1, courseB, teacher).report().getFinalScore()).isEqualTo("19 / 20");
        assertThatThrownBy(() -> email(1, null, teacher)).hasMessageContaining("more than one subject");
    }

    @Test
    void anotherYearOrSemesterNeverMixesIn() throws Exception {
        labMark(labA, 1, "85");
        report(1, "6 / 10", null, YEAR - 1, 1);
        report(1, "5 / 10", null, YEAR, 2);
        var row = row(null, admin);
        assertThat(row.getEvaluations()).isEmpty();
        assertThat(row.getLabMarks().get("Week 1")).singleElement().satisfies(m -> assertThat(m.conflict()).isFalse());
        assertThat(marks.labMarks(YEAR - 1, 1, null, null, ID)).isEmpty();
        assertThat(marks.labMarks(YEAR, 2, null, null, ID)).isEmpty();
        assertThat(email(1, courseA, null).report().getFinalScore()).isEqualTo("85 / 100");
    }

    @Test
    void marksInBothSystemsAreReportedAndNeverChosenOrReplaced() throws Exception {
        report(1, "8 / 10", courseA);
        report(2, "7 / 10", null); // names no subject, so it may be for the same work
        labMark(labA, 1, "85");
        labMark(labA, 2, "60");
        labMark(labB, 1, "40");

        var row = row(null, teacher);
        assertThat(row.getEvaluations().get("Week 1").isConflict()).isTrue();
        assertThat(row.getEvaluations().get("Week 2").isConflict()).isTrue();
        assertThat(row.getLabMarks().get("Week 1")).extracting(LabMark::conflict).containsExactly(true, false);
        assertThat(row.getLabMarks().get("Week 2")).extracting(LabMark::conflict).containsExactly(true);

        assertThat(preview(1, null)).filteredOn(r -> r.getCourseId().equals(courseA)).singleElement()
                .satisfies(r -> assertThat(r.getStatus() + r.isEligible()).isEqualTo("Conflicting Marksfalse"));
        assertThat(preview(1, courseB)).singleElement().satisfies(r -> assertThat(r.isEligible()).isTrue());
        assertThatThrownBy(() -> email(1, courseA, teacher)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> email(2, null, null)).isInstanceOf(ConflictException.class);
        BatchSendRequest send = new BatchSendRequest();
        send.setWeek("Week 1");
        send.setSemester(1);
        send.setSessionYear(YEAR);
        send.setCourseId(courseA);
        send.setSelectedStudentIds(List.of(ID));
        assertThatThrownBy(() -> batches.sendBatch(send, teacher)).isInstanceOf(ConflictException.class).hasMessageContaining("Nothing was sent");

        // A new import leaves both records as they are.
        var again = report(1, "9 / 10", courseA);
        assertThat(again.getProcessedCount()).isZero();
        assertThat(again.getConflictingStudents()).containsExactly(ID);
        assertThat(row(null, teacher).getEvaluations().get("Week 1").getFinalScore()).isEqualTo("8 / 10");
        assertThat(row(null, teacher).getLabMarks().get("Week 1").getFirst().score()).isEqualTo("85 / 100");

        // Deleting the report that does not apply settles it.
        evaluations.deleteStudentReport(ID, "Week 1", null, 1, YEAR, courseA, teacher);
        assertThat(email(1, courseA, teacher).report().getFinalScore()).isEqualTo("85 / 100");
    }

    @Test
    void importsLeaveOutOnlyWorkWithLabMarks() throws Exception {
        labMark(labA, 1, "85");
        assertThat(report(1, "9 / 10", courseA).getConflictingStudents()).containsExactly(ID);
        assertThat(report(1, "9 / 10", courseB).getProcessedCount()).isEqualTo(1);
        assertThat(report(2, "9 / 10", courseA).getProcessedCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM student_evaluations WHERE student_id=?", Integer.class, ID)).isEqualTo(2);
        assertThatThrownBy(() -> report(3, "21 / 20", courseA)).hasMessageContaining("outside");
        assertThatThrownBy(() -> report(3, "9 / 10", courseA, YEAR - 1, 1)).hasMessageContaining("does not take this subject");
        assertThatThrownBy(() -> evaluations.processJsonString("{\"students\":[{\"student_id\":\"" + ID + "\",\"week\":\"1\",\"final_score\":\"5\"},"
                + "{\"student_id\":\"" + ID + "\",\"week\":\"Week 1\",\"final_score\":\"6\"}]}", "gemini", 1, YEAR, courseB)).hasMessageContaining("more than once");
    }

    @Test
    void aNewRevisionKeepsTheMarksOfTheReviewedOne() throws Exception {
        labMark(labA, 1, "70.25");
        handIn(labA, 1);
        assertThat(row(null, teacher).getLabMarks().get("Week 1")).singleElement().satisfies(m -> {
            assertThat(m.score()).isEqualTo("70.25 / 100");
            assertThat(m.revision()).isEqualTo(1);
            assertThat(m.newerRevision()).isTrue();
            assertThat(m.reviewedBy()).isEqualTo("Marks Teacher");
        });
    }

    @Test
    void emailsShowTheLabMarksAsTheyAre() throws Exception {
        labMark(labA, 1, "85");
        assertThat(preview(1, null)).singleElement()
                .satisfies(r -> assertThat(r.getStatus() + r.getSubject()).isEqualTo("ReadyMARKS A"));
        var prepared = email(1, courseA, teacher);
        assertThat(prepared.message().getBody()).contains("85 / 100", "Lab feedback").doesNotContain("Overall Assessment", "Rubric", " / 10<");
        User other = fixture.user("Other", "marks.other@example.test", Role.TEACHER);
        assertThatThrownBy(() -> email(1, courseA, other)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> email(2, courseA, teacher)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void studentsSeeReviewedReportsOnly() throws Exception {
        report(1, "8.5 / 10", courseA);
        report(2, "9 / 10", courseA);
        assertThat(marks.reviewedReports(student)).isEmpty();
        evaluations.saveFeedback(TeacherFeedbackRequest.builder().studentId(ID).week("Week 1").semester(1).sessionYear(YEAR)
                .courseId(courseA).feedbackText("Well done").reviewed(true).build(), teacher.getEmail(), teacher);
        assertThat(marks.reviewedReports(student)).containsExactly(
                new OfficialMarks.StudentReport(YEAR, 1, "Week 1", "MARKS A", "8.5 / 10", "Well done", null));
        labMark(labA, 1, "85");
        assertThat(marks.reviewedReports(student)).singleElement()
                .satisfies(r -> assertThat(r.score() + "|" + r.labScore()).isEqualTo("8.5 / 10|85 / 100"));
        assertThat(marks.reviewedReports(fixture.student("N320002", SCOPE, "E2", "1"))).isEmpty();
    }
}
