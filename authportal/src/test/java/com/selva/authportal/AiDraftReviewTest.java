package com.selva.authportal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.AcademicWorkService.ReviewInput;
import com.selva.authportal.service.AiDraftReviewService;
import com.selva.authportal.service.AiReportList.AiReport;
import com.selva.authportal.service.AiDraftReviewService.Decision;
import com.selva.authportal.service.AiDraftReviewService.ExperimentReview;
import com.selva.authportal.service.EvaluationService;
import com.selva.authportal.service.OfficialMarks;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An AI draft becomes official only when a teacher of the lab approves it. The AI itself is replaced by stored results. */
@SpringBootTest
class AiDraftReviewTest {

    private static final AcademicScope SCOPE = new AcademicScope(2095, 1, "CHEM");
    private static final String ID = "N330001";

    @Autowired private UserRepository users;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AiDraftReviewService reviews;
    @Autowired private OfficialMarks officialMarks;
    @Autowired private EvaluationService evaluations;
    @Autowired private ObjectMapper json;

    private LabFixture fixture;
    private User teacher;
    private User outsider;
    private User admin;
    private User student;
    private long course;
    private long week;
    private long handin;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Draft Teacher", "drafts.t@example.test", Role.TEACHER);
        outsider = fixture.user("Other Teacher", "drafts.o@example.test", Role.TEACHER);
        admin = fixture.user("Draft Admin", "drafts.admin@example.test", Role.ADMIN);
        student = fixture.student(ID, SCOPE, "E2", "1");
        course = fixture.course(SCOPE, "DRAFTS");
        long lab = fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "1"), teacher);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        handin = handIn();
    }

    @AfterEach
    void clean() {
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'";
        for (String sql : List.of(
                "DELETE FROM lab_evaluation_reviews WHERE student_id LIKE 'N33000%'",
                "DELETE j FROM lab_evaluation_jobs j JOIN users u ON u.id=j.owner_id WHERE u.email LIKE 'drafts.%'",
                "DELETE FROM student_evaluations WHERE student_id LIKE 'N33000%'",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE FROM academic_lab_courses WHERE lab_name='DRAFTS'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N33000%'",
                "DELETE FROM academic_sections WHERE branch='CHEM'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N33000%'",
                "DELETE FROM users WHERE email LIKE 'drafts.%' OR email LIKE 'n33000%'")) {
            jdbc.update(sql);
        }
    }

    private long handIn() throws Exception {
        long id = works.submit(student, week, List.of(LabFixture.code("a.c"), LabFixture.pdf("r.pdf")));
        Thread.sleep(3); // drafts are ordered by their time in milliseconds
        return id;
    }

    private String draft(double... totals) throws Exception {
        return draft("EVALUATED", totals);
    }

    /** A finished evaluation, stored exactly as the workstation's answer is stored. */
    private String draft(String state, double... totals) throws Exception {
        String job = UUID.randomUUID().toString();
        var latest = works.history(teacher, week, ID).getFirst();
        List<Map<String, Object>> experiments = new ArrayList<>();
        for (int i = 0; i < totals.length; i++) {
            experiments.add(Map.of("experiment_id", "E" + (i + 1), "title", "Part " + (i + 1), "feedback", "Draft text", "marks", Map.of("total", totals[i])));
        }
        var results = "EVALUATED".equals(state) ? json.writeValueAsString(Map.of("results", List.of(Map.of("workId", week, "studentId", ID,
                "handinId", latest.get("id"), "revision", latest.get("revision"), "status", "DRAFT", "message", "",
                "evaluation", Map.of("faculty_view", Map.of("experiments", experiments)))))) : null;
        jdbc.update("INSERT INTO lab_evaluation_jobs(id,owner_id,created_ms,state,work_ids,request_json,result_json) VALUES(?,?,?,?,?,'{}',?)",
                job, admin.getId(), System.currentTimeMillis(), results == null ? "FAILED" : "COMPLETED", "[" + week + "]", results);
        jdbc.update("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state) VALUES(?,?,?,?,?)", job, week, ID,
                latest.get("revision"), state);
        Thread.sleep(3);
        return job;
    }

    private static Decision approve(String job, int version, String marks, boolean confirmed, String... experiments) {
        List<ExperimentReview> list = new ArrayList<>();
        for (int i = 0; i < experiments.length; i++) list.add(new ExperimentReview("E" + (i + 1), new BigDecimal(experiments[i]), "Checked"));
        return new Decision(job, "APPROVED", version, new BigDecimal(marks), "Final text", list, null, confirmed);
    }

    private Map<String, Object> official() {
        return jdbc.queryForMap("SELECT marks,feedback,review_version,reviewed_by FROM academic_handins WHERE work_id=? AND student_id=? ORDER BY revision DESC LIMIT 1", week, ID);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(User actor) {
        return (List<Map<String, Object>>) reviews.drafts(actor, week, ID).get("drafts");
    }

    private int audits(String action) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action=? AND target_id=?", Integer.class, action, String.valueOf(handin));
    }

    /** The AI evaluations that this person sees in the table of the teachers. */
    private List<AiReport> table(User actor) {
        return evaluations.getEvaluationGrid(1, SCOPE.sessionYear(), null, actor).getRows().stream().filter(r -> ID.equals(r.getStudentId()))
                .flatMap(r -> r.getAiReports().values().stream().flatMap(List::stream)).toList();
    }

    @Test
    void theTeachersTableShowsReportsBeforeTheyAreApproved() throws Exception {
        assertThat(table(teacher)).isEmpty();
        draft("NEEDS_REVIEW");
        assertThat(table(teacher)).singleElement().satisfies(r -> assertThat(List.of(r.state(), r.week(), r.workId())).isEqualTo(List.of("HELD", "Week 1", week)));
        String job = draft(82);
        jdbc.update("UPDATE lab_evaluation_students SET marks='[82.0]' WHERE job_id=?", job);
        for (User staff : List.of(teacher, admin)) {
            assertThat(table(staff)).singleElement().satisfies(r -> assertThat(List.of(r.state(), r.score(), r.evaluator())).isEqualTo(List.of("WAITING", "82 / 100", "V1")));
        }
        assertThat(table(outsider)).isEmpty();
        // Several parts are never averaged.
        jdbc.update("UPDATE lab_evaluation_students SET marks='[82.0,60.0]' WHERE job_id=?", job);
        assertThat(table(teacher).getFirst().score()).isNull();

        reviews.decide(teacher, week, ID, approve(job, 0, "85.5", false, "85.5"));
        assertThat(table(teacher)).isEmpty();
        // A report of an older hand-in is not shown for the new one.
        handin = handIn();
        draft(70);
        assertThat(table(teacher)).hasSize(1);
        handin = handIn();
        assertThat(table(teacher)).isEmpty();
    }

    private long waiting() {
        return ((Number) works.submissionsStudents(teacher, new AcademicWorkService.SubmissionsOverviewFilter(null, null, null, null, null,
                null, null, week, null, "AI_DRAFT", null, 0, 50)).get("totalRows")).longValue();
    }

    @Test
    void aDraftChangesNothingUntilATeacherApprovesIt() throws Exception {
        String job = draft(82);
        assertThat(official()).containsEntry("marks", null).containsEntry("review_version", 0);
        assertThat(officialMarks.labMarks(SCOPE.sessionYear(), 1, null, null, ID)).isEmpty();
        assertThat(waiting()).isEqualTo(1);
        assertThat(list(teacher)).singleElement().satisfies(d -> assertThat(d).containsEntry("state", "WAITING").containsEntry("jobId", job));
        assertThat(works.history(student, week, null).getFirst()).containsEntry("marks", null);

        reviews.decide(teacher, week, ID, approve(job, 0, "85.5", false, "85.5"));

        assertThat((BigDecimal) official().get("marks")).isEqualByComparingTo("85.5");
        assertThat(official()).containsEntry("feedback", "Final text").containsEntry("reviewed_by", teacher.getId());
        assertThat(officialMarks.labMarks(SCOPE.sessionYear(), 1, null, null, ID).getFirst().score()).isEqualTo("85.5 / 100");
        assertThat((BigDecimal) works.history(student, week, null).getFirst().get("marks")).isEqualByComparingTo("85.5");
        assertThat(waiting()).isZero();
        assertThat(audits("AI_DRAFT_APPROVED")).isEqualTo(1);
        // The draft stays as the AI made it, next to the decision.
        for (User staff : List.of(teacher, admin)) {
            assertThat(list(staff)).singleElement().satisfies(d -> {
                assertThat(d.get("evaluation").toString()).contains("82", "Draft text");
                assertThat(d.get("review").toString()).contains("85.5", "Checked", "Draft Teacher");
                assertThat(d).containsEntry("state", "DECIDED");
            });
        }
    }

    @Test
    void onlyTheTeachersOfTheLabDecide() throws Exception {
        String job = draft(82);
        for (User actor : List.of(admin, student)) {
            assertThatThrownBy(() -> reviews.decide(actor, week, ID, approve(job, 0, "82", false, "82"))).isInstanceOf(AccessDeniedException.class);
        }
        assertThatThrownBy(() -> reviews.decide(outsider, week, ID, approve(job, 0, "82", false, "82"))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> reviews.drafts(outsider, week, ID)).isInstanceOf(RuntimeException.class);
        assertThat(official()).containsEntry("marks", null);
        assertThat(reviews.drafts(admin, week, ID)).containsEntry("canDecide", false);
    }

    @Test
    void aDraftIsDecidedOnce() throws Exception {
        String job = draft(82);
        reviews.decide(teacher, week, ID, new Decision(job, "REJECTED", null, null, null, null, "Wrong manual", false));
        assertThat(official()).containsEntry("marks", null).containsEntry("review_version", 0);
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(job, 0, "82", false, "82"))).isInstanceOf(ConflictException.class);
        assertThat(audits("AI_DRAFT_REJECTED")).isEqualTo(1);

        String second = draft(70);
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, new Decision(second, "REEVALUATE", null, null, null, null, " ", false)))
                .hasMessageContaining("reason");
        reviews.decide(teacher, week, ID, new Decision(second, "REEVALUATE", null, null, null, null, "Read page 2 again", false));
        String third = draft(75);
        reviews.decide(teacher, week, ID, approve(third, 0, "75", false, "75"));
        assertThat(list(teacher)).extracting(d -> ((Map<?, ?>) d.get("review")).get("decision")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .containsExactly("APPROVED", "REEVALUATE", "REJECTED");
    }

    @Test
    void simultaneousApprovalsSaveOnce() throws Exception {
        String job = draft(82);
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String marks = String.valueOf(80 + i);
                calls.add(() -> {
                    try {
                        reviews.decide(teacher, week, ID, approve(job, 0, marks, false, marks));
                        return true;
                    } catch (ConflictException e) {
                        return false;
                    }
                });
            }
            int saved = 0;
            for (var result : pool.invokeAll(calls)) if (result.get()) saved++;
            assertThat(saved).isEqualTo(1);
        }
        assertThat(official()).containsEntry("review_version", 1);
        assertThat(audits("AI_DRAFT_APPROVED")).isEqualTo(1);
    }

    @Test
    void draftsOfOlderWorkOrOlderRunsAreRefused() throws Exception {
        String old = draft(60);
        String newer = draft(65);
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(old, 0, "60", false, "60"))).hasMessageContaining("newer draft");
        handIn();
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(newer, 0, "65", false, "65"))).hasMessageContaining("new work");
        assertThat(list(teacher)).extracting(d -> d.get("state")).containsExactly("OUTDATED", "OUTDATED");
        assertThat(waiting()).isZero();
        assertThat(official()).containsEntry("marks", null);
    }

    @Test
    void existingMarksAreReplacedOnlyWhenConfirmed() throws Exception {
        works.review(teacher, handin, new ReviewInput("By hand", new BigDecimal("40"), 0));
        String job = draft(82);
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(job, 0, "82", true, "82"))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(job, 1, "82", false, "82"))).hasMessageContaining("already has official marks");
        assertThat((BigDecimal) official().get("marks")).isEqualByComparingTo("40");
        reviews.decide(teacher, week, ID, approve(job, 1, "82", true, "82"));
        assertThat(jdbc.queryForMap("SELECT previous_marks,previous_feedback FROM lab_evaluation_reviews WHERE job_id=?", job))
                .containsEntry("previous_feedback", "By hand").containsEntry("previous_marks", new BigDecimal("40.00"));
    }

    @Test
    void marksOfAnEvaluationReportAreShownFirst() throws Exception {
        evaluations.processJsonString("{\"students\":{\"" + ID + "\":{\"week\":\"Week 1\",\"final_score\":\"8 / 10\"}}}", "gemini", 1, SCOPE.sessionYear(), course);
        String job = draft(82);
        assertThat(reviews.drafts(teacher, week, ID)).containsEntry("evaluationReport", "8 / 10");
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(job, 0, "82", false, "82"))).isInstanceOf(ConflictException.class);
        reviews.decide(teacher, week, ID, approve(job, 0, "82", true, "82"));
        assertThat(evaluations.getStudentReport(ID, "Week 1", null, 1, SCOPE.sessionYear(), course, null).getFinalScore()).isEqualTo("8 / 10");
    }

    @Test
    void wrongMarksAndMissingResultsAreRefused() throws Exception {
        String failed = draft("FAILED");
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(failed, 0, "50", false, "50"))).isInstanceOf(ResourceNotFoundException.class);
        String job = draft(82, 60);
        for (Decision wrong : List.of(approve(job, 0, "101", false, "82", "60"), approve(job, 0, "-1", false, "82", "60"),
                approve(job, 0, "70.555", false, "82", "60"), approve(job, 0, "70", false, "82"), approve(job, 0, "70", false, "82", "100.5"),
                approve(job, 0, "70", false, "82", "60", "50"), new Decision(job, "PUBLISH", 0, null, null, null, null, false),
                new Decision(job, "APPROVED", 0, null, null, List.of(), null, false))) {
            assertThatThrownBy(() -> reviews.decide(teacher, week, ID, wrong)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(official()).containsEntry("marks", null);
        // Several experiments: the teacher sets the final mark, no average is assumed.
        reviews.decide(teacher, week, ID, approve(job, 0, "0", false, "0", "60"));
        assertThat((BigDecimal) official().get("marks")).isEqualByComparingTo("0");

        handin = handIn();
        String single = draft(82);
        assertThatThrownBy(() -> reviews.decide(teacher, week, ID, approve(single, 0, "90", false, "82"))).hasMessageContaining("must equal");
    }

    @Test
    void teachersOfTheLabSeeTheReportPagesAndTheOcrTextAsSoonAsTheEvaluationEnds() throws Exception {
        String job = draft(82);
        jdbc.update("INSERT INTO lab_evaluation_artifacts(job_id,work_id,student_id,transcript,report_html,student_html) VALUES(?,?,?,?,?,?)", job, week, ID,
                "{\"sections\":[{\"pages\":[1],\"legibility\":\"high\",\"text\":\"read from page one\"}]}", "<html>faculty</html>", "<html>student</html>");
        jdbc.update("UPDATE lab_evaluation_jobs SET evaluator='V2',evaluator_version='2.1' WHERE id=?", job);
        for (User staff : List.of(teacher, admin)) {
            assertThat(list(staff)).singleElement().satisfies(d -> assertThat(d).containsEntry("evaluator", "V2.1").containsEntry("pages", List.of("faculty", "student", "ocr")));
            assertThat(reviews.page(staff, week, ID, job, "faculty")).containsEntry("html", "<html>faculty</html>").containsEntry("evaluator", "V2.1");
            assertThat(reviews.page(staff, week, ID, job, "student")).containsEntry("html", "<html>student</html>");
            assertThat((String) reviews.page(staff, week, ID, job, "ocr").get("text")).contains("Page 1", "read from page one");
        }
        assertThatThrownBy(() -> reviews.page(outsider, week, ID, job, "faculty")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> reviews.page(teacher, week, "N339999", job, "faculty")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> reviews.page(teacher, week, ID, UUID.randomUUID().toString(), "faculty")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> reviews.page(teacher, week, ID, job, "transcript")).isInstanceOf(IllegalArgumentException.class);
        // Still there after the decision, next to the original draft.
        reviews.decide(teacher, week, ID, approve(job, 0, "82", false, "82"));
        assertThat(list(teacher)).singleElement().satisfies(d -> assertThat(d).containsEntry("evaluator", "V2.1").containsEntry("pages", List.of("faculty", "student", "ocr")));
    }

    @Test
    void anEvaluationThatNeedsAPersonIsExplainedToTheTeacher() throws Exception {
        assertThat(reviews.drafts(teacher, week, ID)).containsEntry("held", null);
        String job = draft("NEEDS_REVIEW");
        jdbc.update("UPDATE lab_evaluation_students SET message='Pages could not be read.' WHERE job_id=?", job);
        assertThat(reviews.drafts(teacher, week, ID)).satisfies(result -> {
            assertThat((List<?>) result.get("drafts")).isEmpty();
            assertThat((Map<String, Object>) result.get("held")).containsEntry("message", "Pages could not be read.").containsEntry("jobId", job).containsEntry("pages", List.of());
        });
        draft(82); // a newer evaluation made a report
        assertThat(reviews.drafts(teacher, week, ID)).containsEntry("held", null);
        draft("NEEDS_REVIEW");
        handin = handIn(); // belongs to older work now
        assertThat(reviews.drafts(teacher, week, ID)).containsEntry("held", null);
    }
}
