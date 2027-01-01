package com.selva.authportal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.*;
import com.selva.authportal.service.LabEvaluationService.*;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Force re-run and the evaluation ZIP, with real submissions. The workstation is replaced by stored answers. */
@SpringBootTest(properties = "RGUKT_WORKER_TOKEN=test-workstation-no-real-token-only-0002")
class EvaluationRerunTest {
    private static final AcademicScope SCOPE = new AcademicScope(2094, 1, "MME");
    private static final List<String> IDS = List.of("N340001", "N340002", "N340003");

    @Autowired private UserRepository users;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private LabEvaluationService jobs;
    @Autowired private EvaluationExportService exports;
    @Autowired private WebApplicationContext app;
    @Autowired private ObjectMapper json;
    @MockitoBean private EmailService email;

    private User admin;
    private User other;
    private List<User> students;
    private long week;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        var fixture = new LabFixture(works, academicAdmin, users, named);
        User teacher = fixture.user("Rerun Teacher", "rerun.t@example.test", Role.TEACHER);
        admin = fixture.user("Rerun Admin", "rerun.admin@example.test", Role.ADMIN);
        other = fixture.user("Other Admin", "rerun.other@example.test", Role.ADMIN);
        students = new ArrayList<>();
        for (String id : IDS) students.add(fixture.student(id, SCOPE, "E2", "1"));
        long lab = fixture.lab(SCOPE, fixture.course(SCOPE, "RERUNS"), fixture.section(SCOPE, "E2", "1"), teacher);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        for (int i = 0; i < IDS.size(); i++) works.submit(students.get(i), week, List.of(LabFixture.code("Main program.c"), LabFixture.pdf("r.pdf"),
                new MockMultipartFile("files", "notes " + IDS.get(i) + ".ipynb", "application/json", notebook(IDS.get(i)).getBytes())));
        when(email.isConfigured()).thenReturn(true);
        when(email.sendEmail(anyString(), anyString(), anyString())).thenReturn(EmailSendResult.builder().success(true).build());
    }

    @AfterEach
    void clean() {
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'";
        for (String sql : List.of(
                "DELETE j FROM lab_evaluation_jobs j JOIN users u ON u.id=j.owner_id WHERE u.email LIKE 'rerun.%'",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'",
                "DELETE FROM academic_lab_courses WHERE session_year=2094 AND branch='MME'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N34000%'",
                "DELETE FROM academic_sections WHERE branch='MME'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N34000%'",
                "DELETE FROM users WHERE email LIKE 'rerun.%' OR email LIKE 'n34000%'")) {
            jdbc.update(sql);
        }
    }

    private String queue() {
        var students = IDS.stream().map(id -> new StudentSelection(week, id)).toList();
        var filters = new AiExportService.FilterRequest(null, null, null, null, null, null, List.of(week), null, null);
        return (String) jobs.enqueue(admin, new Request(filters, List.of(week), null,
                List.of(new Assignment(week, "data_structures_lab", "Arrays", List.of("E1"))), students, "V1")).get("id");
    }

    private Result row(String id, String status, int score, Map<String, Object> transcript, String html) {
        var hand = jdbc.queryForMap("SELECT id,revision FROM academic_handins WHERE work_id=? AND student_id=? ORDER BY revision DESC LIMIT 1", week, id);
        var dims = IntStream.rangeClosed(1, 5).mapToObj(i -> Map.of("id", "D" + i, "score", score)).toList();
        Map<String, Object> draft = !"DRAFT".equals(status) ? null : Map.of("status", "provisional", "student", Map.of("id", id),
                "inputs_summary", Map.of("lab_profile", "data_structures_lab", "execution_verified", false),
                "faculty_view", Map.of("experiments", List.of(Map.of("experiment_id", "E1", "marks", Map.of("total", score * 5, "dimensions", dims)))));
        return new Result(week, id, ((Number) hand.get("id")).longValue(), ((Number) hand.get("revision")).intValue(),
                status, "Test " + status, draft, transcript, html);
    }

    private static String notebook(String id) {
        return "{\"cells\":[],\"metadata\":{\"of\":\"" + id + "\"},\"nbformat\":4,\"nbformat_minor\":5}";
    }

    private static Map<String, Object> ocr(String text) {
        return Map.of("page_count", 1, "sections", List.of(Map.of("pages", List.of(1), "legibility", "medium", "text", text, "first_reading", "raw words")));
    }

    private Claim finish(Result... rows) {
        var claim = jobs.claim();
        jobs.complete(claim.id(), claim.lease(), new ResultBatch(List.of(rows)));
        return claim;
    }

    private Map<String, byte[]> unzip(EvaluationExportService.ExportRequest request) throws Exception {
        var out = new ByteArrayOutputStream();
        exports.prepare(admin, request).write(out);
        var files = new TreeMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) files.put(entry.getName(), zip.readAllBytes());
        }
        return files;
    }

    @Test
    void forcedRunRepeatsEveryoneKeepsOldReportsAndSendsNoMail() {
        String first = queue();
        assertThat(finish(row(IDS.get(0), "DRAFT", 10, null, null), row(IDS.get(1), "SKIPPED", 0, null, null),
                row(IDS.get(2), "FAILED", 0, null, null)).fresh()).isFalse();
        verify(email, times(1)).sendEmail(anyString(), anyString(), anyString());
        var before = jobs.detail(admin, first);
        // One report, one held, one failed: each is counted once and under its own name.
        assertThat(before).containsEntry("status", "PARTIAL").containsEntry("reportCount", 1).containsEntry("skipped", 1)
                .containsEntry("failed", 1).containsEntry("runNo", 1).containsEntry("notification", "SENT");
        // Older jobs stored failed students as skipped. The page must still count them correctly.
        jdbc.update("UPDATE lab_evaluation_jobs SET skipped=2 WHERE id=?", first);
        assertThat(jobs.detail(admin, first)).containsEntry("skipped", 1).containsEntry("failed", 1);

        var queued = jobs.forceRerun(admin, first, null, "V1");
        assertThat(queued).containsEntry("studentCount", 3).containsEntry("leftOut", 0);
        String second = (String) queued.get("id");
        assertThat(jobs.detail(admin, second)).containsEntry("runNo", 2).containsEntry("rerunOf", first)
                .containsEntry("silent", true).containsEntry("notification", "NOT_SENT").containsEntry("skipped", 0);
        // While it waits or runs, nothing can be queued twice and it cannot be repeated itself.
        assertThatThrownBy(() -> jobs.forceRerun(admin, first, null, "V1")).isInstanceOf(DuplicateEvaluationException.class);
        assertThatThrownBy(() -> jobs.forceRerun(admin, second, null, "V1")).isInstanceOf(IllegalArgumentException.class);

        assertThat(finish(IDS.stream().map(id -> row(id, "DRAFT", 16, null, null)).toArray(Result[]::new)).fresh()).isTrue();
        verify(email, times(1)).sendEmail(anyString(), anyString(), anyString());
        assertThat(jobs.detail(admin, second)).containsEntry("status", "COMPLETED").containsEntry("notification", "NOT_SENT");
        assertThat(jobs.detail(admin, first).get("results")).isEqualTo(before.get("results"));
        // A run of a run still belongs to the first job.
        String third = (String) jobs.forceRerun(admin, second, List.of(new StudentSelection(week, IDS.get(1))), "V1").get("id");
        assertThat(jobs.detail(admin, third)).containsEntry("runNo", 3).containsEntry("rerunOf", first).containsEntry("totalStudents", 1);
        // Retrying the failed part of a silent run is silent too.
        finish(row(IDS.get(1), "FAILED", 0, null, null));
        jobs.retryFailed(admin, third);
        finish(row(IDS.get(1), "DRAFT", 12, null, null));
        verify(email, times(1)).sendEmail(anyString(), anyString(), anyString());
    }

    private static Map<String, Object> event(long at, String step, double seconds, Map<String, Object> more) {
        var event = new HashMap<String, Object>(more);
        event.putAll(Map.of("at", at, "step", step, "seconds", seconds));
        return event;
    }

    @Test
    @SuppressWarnings("unchecked")
    void timeReportShowsTheJobAndEverySubmissionToItsOwnerOnly() throws Exception {
        String job = queue();
        assertThat(jobs.times(admin, job)).containsEntry("status", "QUEUED").containsEntry("recorded", false).containsEntry("startedAt", null)
                .containsEntry("finishedAt", null).containsEntry("workedSeconds", null);
        var claim = jobs.claim();
        assertThat((String) jobs.times(admin, job).get("startedAt")).isNotNull();
        long t = System.currentTimeMillis();
        var events = List.of(
                event(t, "ocr_page", 2, Map.of("page", 1, "result", "ok")), event(t, "ocr", 3, Map.of()),
                event(t + 9000, "evaluation", 30, Map.of()), event(t + 9000, "second_reading", 4, Map.of("page", 1)),
                event(t + 14000, "model", 10, Map.of("stage", "evaluator", "attempt", 1, "result", "failed_checks", "problems", 2, "output", 100)),
                event(t + 25000, "model", 12.5, Map.of("stage", "evaluator", "attempt", 2, "result", "ok", "output", 200, "errors", "private words")),
                event(t, "Not a fixed word", 1, Map.of()));
        var timing = Map.<String, Object>of("steps", List.of(event(t, "gpu_wait", 5, Map.of())), "extra", "private words", "students", List.of(
                Map.of("workId", week, "studentId", IDS.get(0), "events", events), Map.of("workId", week, "studentId", "N349999", "events", events)));
        jobs.complete(claim.id(), claim.lease(), new ResultBatch(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toList(), null, null, timing));

        var report = jobs.times(admin, job);
        assertThat(report).containsEntry("recorded", true).containsEntry("starts", 1);
        assertThat(List.of("createdAt", "startedAt", "finishedAt", "waitedSeconds", "workedSeconds", "elapsedSeconds")).allSatisfy(k -> assertThat(report.get(k)).isNotNull());
        var students = (List<Map<String, Object>>) report.get("students");
        assertThat(students).singleElement().satisfies(s -> {
            assertThat(s).containsEntry("studentId", IDS.get(0)).containsEntry("status", "EVALUATED").containsEntry("ocrSeconds", 3.0).containsEntry("ocrPages", 1)
                    .containsEntry("secondReadingSeconds", 4.0).containsEntry("modelSeconds", 22.5).containsEntry("modelCalls", 2).containsEntry("retries", 1)
                    .containsEntry("retrySeconds", 12.5).containsEntry("outputTokens", 300).containsEntry("totalSeconds", 33.0).containsEntry("otherSeconds", 3.5);
            assertThat((List<?>) s.get("events")).hasSize(6);
        });
        assertThat(json.writeValueAsString(report)).doesNotContain("private words", "N349999");
        assertThat(jobs.detail(admin, job).toString()).doesNotContain("gpu_wait");
        assertThatThrownBy(() -> jobs.times(other, job)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> jobs.times(users.findByEmail("rerun.t@example.test").orElseThrow(), job)).isInstanceOf(AccessDeniedException.class);

        var mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        String url = "/api/academics/ai-evaluations/" + job + "/times";
        mvc.perform(get(url).with(user(new CustomUserDetails(admin)))).andExpect(status().isOk())
                .andExpect(jsonPath("$.students[0].events[0].step").value("ocr")).andExpect(jsonPath("$.steps[0].seconds").value(5.0));
        mvc.perform(get(url).with(user(new CustomUserDetails(other)))).andExpect(status().isNotFound());

        // A failure says what happened until then, and broken times never stop a finished evaluation.
        String again = (String) jobs.forceRerun(admin, job, null, "V1").get("id");
        claim = jobs.claim();
        mvc.perform(post("/api/analysis-worker/" + again + "/fail").header("X-Worker-Token", "test-workstation-no-real-token-only-0002")
                .header("X-Job-Lease", claim.lease()).contentType("application/json").content(json.writeValueAsString(Map.of("timing", timing)))).andExpect(status().isOk());
        assertThat(jobs.times(admin, again)).containsEntry("status", "FAILED").containsEntry("recorded", true);
        assertThat(jobs.times(admin, again).get("finishedAt")).isNotNull();
        String third = (String) jobs.forceRerun(admin, job, null, "V1").get("id");
        claim = jobs.claim();
        jobs.complete(third, claim.lease(), new ResultBatch(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toList(), null, null, Map.of("students", "wrong", "steps", 4)));
        assertThat(jobs.times(admin, third)).containsEntry("status", "COMPLETED").containsEntry("recorded", false);
    }

    @Test
    void onlyTheOwnerCanRepeatAndOnlyExistingWorkIsRepeated() {
        String job = queue();
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        assertThatThrownBy(() -> jobs.forceRerun(other, job, null, "V1")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> jobs.forceRerun(users.findByEmail("rerun.t@example.test").orElseThrow(), job, null, "V1")).isInstanceOf(AccessDeniedException.class);
        for (var wrong : List.of(List.<StudentSelection>of(), List.of(new StudentSelection(week, "N349999")))) {
            assertThatThrownBy(() -> jobs.forceRerun(admin, job, wrong, "V1")).isInstanceOf(IllegalArgumentException.class);
        }
        jdbc.update("DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id WHERE h.student_id=?", IDS.get(0));
        jdbc.update("DELETE FROM academic_handins WHERE student_id=?", IDS.get(0));
        assertThat(jobs.forceRerun(admin, job, null, "V1")).containsEntry("studentCount", 2).containsEntry("leftOut", 1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pausedWorkWaitsGoesOnAndCancelledWorkFreesItsStudents() throws Exception {
        String job = queue();
        var one = List.of(job);
        // It waits: the workstation does not get it, and its students stay taken.
        assertThat(jobs.control(admin, Control.PAUSE, one)).containsEntry("changed", 1).containsEntry("unchanged", 0);
        assertThat(jobs.claim()).isNull();
        assertThat(jobs.detail(admin, job)).containsEntry("status", "PAUSED").containsEntry("canControl", true).containsEntry("canRerun", false);
        assertThatThrownBy(this::queue).isInstanceOf(DuplicateEvaluationException.class);
        assertThatThrownBy(() -> jobs.forceRerun(admin, job, null, "V1")).isInstanceOf(IllegalArgumentException.class);
        var shown = (Map<String, Map<String, Object>>) jobs.studentStatuses(admin, week).get("statuses");
        assertThat(shown.get(IDS.get(0))).containsEntry("status", "PAUSED");
        assertThat(jobs.control(admin, Control.PAUSE, one)).containsEntry("changed", 0).containsEntry("unchanged", 1);

        // While it runs: the next sign of life is refused, so the workstation stops. Pauses do not use up its three starts.
        for (int i = 0; i < 4; i++) {
            assertThat(jobs.control(admin, Control.CONTINUE, one)).containsEntry("changed", 1);
            var claim = jobs.claim();
            assertThat(claim.id()).isEqualTo(job);
            jobs.heartbeat(job, claim.lease());
            jobs.control(admin, Control.PAUSE, one);
            assertThatThrownBy(() -> jobs.heartbeat(job, claim.lease())).isInstanceOf(LeaseExpired.class);
            assertThatThrownBy(() -> jobs.fail(job, claim.lease(), "stopped")).isInstanceOf(LeaseExpired.class);
        }
        jobs.control(admin, Control.CONTINUE, one);
        var claim = jobs.claim();
        // Results that were ready in the moment of the pause are saved.
        jobs.control(admin, Control.PAUSE, one);
        jobs.complete(job, claim.lease(), new ResultBatch(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toList()));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED").containsEntry("reportCount", 3).containsEntry("canControl", false);
        for (var action : Control.values()) assertThat(jobs.control(admin, action, one)).containsEntry("changed", 0);

        // Cancelled while it runs: nothing is delivered any more, nobody gets a mail, earlier reports stay, and everyone is free again.
        String second = (String) jobs.forceRerun(admin, job, null, "V1").get("id");
        var late = jobs.claim();
        assertThat(jobs.control(admin, Control.CANCEL, List.of(second, job))).containsEntry("changed", 1).containsEntry("unchanged", 1);
        assertThatThrownBy(() -> jobs.complete(second, late.lease(), new ResultBatch(IDS.stream().map(id -> row(id, "DRAFT", 20, null, null)).toList())))
                .isInstanceOf(LeaseExpired.class);
        assertThat(jobs.detail(admin, second)).containsEntry("status", "CANCELLED").containsEntry("reportCount", 0).containsEntry("canRerun", true);
        assertThat(jobs.times(admin, second).get("finishedAt")).isNotNull();
        assertThat(jobs.claim()).isNull();
        shown = (Map<String, Map<String, Object>>) jobs.studentStatuses(admin, week).get("statuses");
        assertThat(shown.get(IDS.get(0))).containsEntry("status", "EVALUATED").containsEntry("jobId", job);
        String third = queue();

        // Only the administrator who asked for it.
        assertThat(jobs.control(other, Control.CANCEL, List.of(third))).containsEntry("changed", 0);
        assertThatThrownBy(() -> jobs.control(users.findByEmail("rerun.t@example.test").orElseThrow(), Control.CANCEL, List.of(third))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> jobs.control(admin, Control.PAUSE, List.of())).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE lab_evaluation_jobs SET evaluator='V3' WHERE id=?", third);
        assertThat(jobs.control(admin, Control.PAUSE, List.of(third))).containsEntry("changed", 0);
        jdbc.update("UPDATE lab_evaluation_jobs SET evaluator='V1' WHERE id=?", third);
        var mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        String url = "/api/academics/ai-evaluations/control";
        mvc.perform(post(url).with(user(new CustomUserDetails(admin))).contentType("application/json").content("{\"action\":\"CANCEL\",\"ids\":[\"" + third + "\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.changed").value(1));
        mvc.perform(post(url).with(user(new CustomUserDetails(admin))).contentType("application/json").content("{\"action\":\"DELETE\",\"ids\":[\"x\"]}"))
                .andExpect(status().is4xxClientError());
        mvc.perform(post(url).with(user(new CustomUserDetails(students.get(0)))).contentType("application/json").content("{\"action\":\"CANCEL\",\"ids\":[\"x\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void simultaneousClicksQueueOneRun() throws Exception {
        String job = queue();
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        Callable<Boolean> click = () -> {
            try {
                jobs.forceRerun(admin, job, null, "V1");
                return true;
            } catch (RuntimeException refused) {
                return false;
            }
        };
        try (var pool = Executors.newFixedThreadPool(4)) {
            int queued = 0;
            for (var answer : pool.invokeAll(Collections.nCopies(4, click))) if (answer.get()) queued++;
            assertThat(queued).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_jobs WHERE rerun_of=?", Integer.class, job)).isEqualTo(1);
    }

    @Test
    void zipHoldsReportsOcrManualAndEveryOriginalFile() throws Exception {
        String first = queue();
        finish(row(IDS.get(0), "DRAFT", 10, ocr("first reading"), "<html>first</html>"),
                row(IDS.get(1), "SKIPPED", 0, ocr("held reading"), "<html>must not be stored</html>"), row(IDS.get(2), "DRAFT", 11, null, null));
        String stored = jdbc.queryForObject("SELECT result_json FROM lab_evaluation_jobs WHERE id=?", String.class, first);
        assertThat(stored).doesNotContain("first reading", "<html>", "transcript", "reportHtml");

        // Handed in again after the evaluation: the ZIP keeps the files that were evaluated.
        works.submit(students.get(0), week, List.of(LabFixture.code("newer.c"), LabFixture.pdf("newer.pdf")));
        var files = unzip(new EvaluationExportService.ExportRequest(first, null));
        String root = "Week-01__W" + week + "/", students = root + "students/";
        var expected = new ArrayList<>(List.of("manifest.json", root + "lab-manual/Week_1_Manual.pdf",
                students + IDS.get(0) + "/evaluation.json", students + IDS.get(0) + "/report.html", students + IDS.get(0) + "/ocr.txt", students + IDS.get(0) + "/ocr.json",
                students + IDS.get(0) + "/ocr_first_reading.txt", students + IDS.get(1) + "/why_no_report.txt",
                students + IDS.get(1) + "/ocr.txt", students + IDS.get(1) + "/ocr.json", students + IDS.get(1) + "/ocr_first_reading.txt", students + IDS.get(2) + "/evaluation.json"));
        for (String id : IDS) for (String name : List.of("Main program.c", "notes " + id + ".ipynb", "r.pdf")) expected.add(students + id + "/original_files/" + name);
        assertThat(files.keySet()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(new String(files.get(root + "lab-manual/Week_1_Manual.pdf"))).startsWith("%PDF");
        assertThat(new String(files.get(students + IDS.get(0) + "/ocr.txt"))).contains("Page 1", "first reading");
        assertThat(new String(files.get(students + IDS.get(0) + "/ocr_first_reading.txt"))).contains("Page 1", "raw words").doesNotContain("first reading");
        assertThat(new String(files.get(students + IDS.get(1) + "/why_no_report.txt"))).contains("Status: SKIPPED", "Reason: ");
        // Unchanged, and each student's own.
        for (String id : IDS) {
            assertThat(new String(files.get(students + id + "/original_files/notes " + id + ".ipynb"))).isEqualTo(notebook(id));
            assertThat(new String(files.get(students + id + "/original_files/Main program.c"))).isEqualTo("int main(){return 0;}");
        }
        // Reports from before this change have no stored page or OCR text, and the ZIP says so.
        var manifest = json.readTree(files.get("manifest.json"));
        assertThat(manifest.at("/weeks/0/students/2/missing").toString()).contains("report.html", "ocr.txt");
        assertThat(manifest.at("/weeks/0/students/0/original_files")).hasSize(3);
        assertThat(manifest.at("/unavailable_files")).isEmpty();

        // A lost file is named in a notice and in the manifest. The rest is still there.
        String lost = jdbc.queryForObject("SELECT f.storage_key FROM academic_handin_files f JOIN academic_handins h ON h.id=f.handin_id "
                + "WHERE h.work_id=? AND h.student_id=? AND f.filename='r.pdf'", String.class, week, IDS.get(1));
        jdbc.update("UPDATE academic_handin_files SET storage_key='academics/lost.pdf' WHERE storage_key=?", lost);
        var partial = unzip(new EvaluationExportService.ExportRequest(first, null));
        expected.remove(students + IDS.get(1) + "/original_files/r.pdf");
        expected.add("MISSING_FILES_NOTICE.txt");
        assertThat(partial.keySet()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(new String(partial.get("MISSING_FILES_NOTICE.txt"))).startsWith("1 files").contains(IDS.get(1) + "/original_files/r.pdf (missing from file storage)");
        assertThat(json.readTree(partial.get("manifest.json")).at("/weeks/0/students/1/missing").toString()).contains("original_files/r.pdf");

        // For a week, the newest report counts. A later failed run does not hide an earlier report.
        jobs.forceRerun(admin, first, null, "V1");
        finish(row(IDS.get(0), "DRAFT", 18, ocr("second reading"), "<html>second</html>"),
                row(IDS.get(1), "DRAFT", 15, null, "<html>new</html>"), row(IDS.get(2), "FAILED", 0, null, null));
        var newest = unzip(new EvaluationExportService.ExportRequest(null, List.of(week)));
        assertThat(new String(newest.get(students + IDS.get(0) + "/report.html"))).contains("second");
        assertThat(newest).containsKeys(students + IDS.get(1) + "/evaluation.json", students + IDS.get(2) + "/evaluation.json");
        assertThat(new String(unzip(new EvaluationExportService.ExportRequest(first, null)).get(students + IDS.get(0) + "/report.html"))).contains("first");

        assertThatThrownBy(() -> exports.prepare(other, new EvaluationExportService.ExportRequest(first, null))).isInstanceOf(ResourceNotFoundException.class);
        for (var wrong : Arrays.asList(null, new EvaluationExportService.ExportRequest(null, List.of()),
                new EvaluationExportService.ExportRequest(first, List.of(week)), new EvaluationExportService.ExportRequest(null, List.of(1L)))) {
            assertThatThrownBy(() -> exports.prepare(admin, wrong)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private void subject(String name) {
        jdbc.update("UPDATE academic_lab_courses SET lab_name=? WHERE session_year=2094 AND branch='MME'", name);
    }

    private String queueV2() {
        var students = IDS.stream().map(id -> new StudentSelection(week, id)).toList();
        var filters = new AiExportService.FilterRequest(null, null, null, null, null, null, List.of(week), null, null);
        return (String) jobs.enqueue(admin, new Request(filters, List.of(week), null,
                List.of(new Assignment(week, "data_structures_lab", "", List.of("E1"))), students, "V2")).get("id");
    }

    private void finishV2(String evaluator, Result... rows) {
        var claim = jobs.claim();
        jobs.complete(claim.id(), claim.lease(), new ResultBatch(List.of(rows), evaluator));
    }

    private Result pages(Result row) {
        return new Result(row.workId(), row.studentId(), row.handinId(), row.revision(), row.status(), row.message(),
                row.evaluation(), row.transcript(), "<html>faculty page</html>", "<html>student page</html>");
    }

    private Result held(String id) {
        var row = row(id, "SKIPPED", 0, null, null);
        return new Result(week, id, row.handinId(), row.revision(), "NEEDS_REVIEW", "The record has a .zip file.", null);
    }

    @Test
    void v2RunsOnlyWhenChosenKeepsItsVersionAndSendsNoMail() {
        subject("DSP");
        String job = queueV2();
        var claim = jobs.claim();
        assertThat(claim.evaluator()).isEqualTo("V2");
        assertThat(claim.assignments().getFirst().profile()).isEqualTo("basic_python");
        // An answer of V1, or of a workstation that does not know versions, is refused. Nothing falls back.
        var first = pages(row(IDS.get(0), "DRAFT", 14, null, null));
        var draft = new LinkedHashMap<>(first.evaluation());
        draft.put("inputs_summary", Map.of("lab_profile", "data_science_python_lab", "execution_verified", false));
        var good = new Result(week, first.studentId(), first.handinId(), first.revision(), "DRAFT", "Draft", draft, null, first.reportHtml(), first.studentHtml());
        var rows = List.of(good, held(IDS.get(1)), row(IDS.get(2), "FAILED", 0, null, null));
        for (String wrong : Arrays.asList(null, "V1", "V3")) {
            assertThatThrownBy(() -> jobs.complete(claim.id(), claim.lease(), new ResultBatch(rows, wrong))).isInstanceOf(IllegalArgumentException.class);
        }
        // The profile must be the one of the subject.
        assertThatThrownBy(() -> jobs.complete(claim.id(), claim.lease(), new ResultBatch(List.of(first, rows.get(1), rows.get(2)), "V2")))
                .isInstanceOf(IllegalArgumentException.class);
        for (String wrong : List.of("9.9", "2.1<b>")) {
            assertThatThrownBy(() -> jobs.complete(claim.id(), claim.lease(), new ResultBatch(rows, "V2", wrong))).isInstanceOf(IllegalArgumentException.class);
        }
        jobs.complete(claim.id(), claim.lease(), new ResultBatch(rows, "V2", "2.1"));

        var done = jobs.detail(admin, job);
        assertThat(done).containsEntry("evaluator", "V2").containsEntry("evaluatorName", "V2.1").containsEntry("status", "PARTIAL").containsEntry("notification", "NOT_SENT")
                .containsEntry("silent", true).containsEntry("reportPages", Map.of(week + "/" + IDS.get(0), List.of("faculty", "student")));
        assertThat(jobs.reportPage(admin, job, week, IDS.get(0), "student")).containsEntry("html", "<html>student page</html>").containsEntry("evaluator", "V2.1");
        assertThatThrownBy(() -> jobs.reportPage(other, job, week, IDS.get(0), "faculty")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> jobs.reportPage(admin, job, week, IDS.get(1), "faculty")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> jobs.reportPage(admin, job, week, IDS.get(0), "x")).isInstanceOf(IllegalArgumentException.class);
        var statuses = (Map<?, ?>) jobs.studentStatuses(admin, week).get("statuses");
        assertThat((Map<String, Object>) statuses.get(IDS.get(1))).containsEntry("status", "NEEDS_REVIEW").containsEntry("message", "The record has a .zip file.");

        // Retry failed has no choice of version: it stays V2. Only the failed student is repeated.
        String retry = (String) jobs.retryFailed(admin, job).get("id");
        assertThat(jobs.detail(admin, retry)).containsEntry("evaluator", "V2").containsEntry("totalStudents", 1);
        finishV2("V2", row(IDS.get(2), "FAILED", 0, null, null));
        // A forced run uses the chosen version and keeps the earlier reports.
        String forced = (String) jobs.forceRerun(admin, job, null, "V1").get("id");
        assertThat(jobs.detail(admin, forced)).containsEntry("evaluator", "V1").containsEntry("evaluatorName", "V1").containsEntry("runNo", 2);
        var v1 = jobs.claim();
        assertThat(v1.assignments().getFirst().profile()).isEqualTo("data_structures_lab");
        jobs.complete(v1.id(), v1.lease(), new ResultBatch(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toList()));
        assertThat(jobs.forceRerun(admin, forced, null, "V2")).containsEntry("evaluator", "V2");
        assertThat(jobs.detail(admin, job).get("results")).isEqualTo(done.get("results"));
        verify(email, never()).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void aRenamedSubjectKeepsItsProfileItsReportsAndItsStudents() {
        subject("DSP");
        long course = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE session_year=2094 AND branch='MME'", Long.class);
        String before = queue();
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        String queued = queueV2(); // waiting while the name changes
        academicAdmin.renameCourse(admin, course, "Data Science with Python");
        academicAdmin.renameCourse(admin, course, "Python for Data Science");

        assertThat((List<Map<String, Object>>) jobs.detail(admin, before).get("workMeta")).singleElement()
                .satisfies(meta -> assertThat(meta).containsEntry("courseName", "Python for Data Science").containsKey("v2Profile").doesNotContainEntry("v2Profile", null));
        assertThat(jobs.detail(admin, before).get("results")).asList().hasSize(3);
        assertThat(jobs.claim()).satisfies(claim -> {
            assertThat(claim.id()).isEqualTo(queued);
            assertThat(claim.assignments().getFirst().profile()).isEqualTo("basic_python");
            assertThat(jobs.download(claim.id(), claim.lease())).isNotNull();
        });
        finishAll();
        assertThat(jobs.forceRerun(admin, before, null, "V1")).containsEntry("evaluator", "V1");
        // A subject without a profile does not get one from a rename.
        subject("RERUNS");
        jdbc.update("UPDATE academic_lab_courses SET evaluator_profile=NULL WHERE id=?", course);
        academicAdmin.renameCourse(admin, course, "Metallurgy");
        assertThat(jdbc.queryForMap("SELECT evaluator_profile FROM academic_lab_courses WHERE id=?", course)).containsEntry("evaluator_profile", null);
    }

    private void finishAll() {
        jdbc.update("UPDATE lab_evaluation_jobs SET state='FAILED',lease_id=NULL WHERE owner_id=? AND state='RUNNING'", admin.getId());
        jdbc.update("UPDATE lab_evaluation_students s JOIN lab_evaluation_jobs j ON j.id=s.job_id SET s.state='FAILED' WHERE j.owner_id=? AND s.state='RUNNING'", admin.getId());
    }

    @Test
    void v2IsRefusedWhereItCannotWork() {
        assertThatThrownBy(this::queueV2).hasMessageContaining("no profile for RERUNS");
        subject("WT");
        jdbc.update("UPDATE academic_work SET workbook_key=NULL WHERE id=?", week);
        jdbc.update("DELETE FROM academic_work_resources WHERE work_id=?", week);
        assertThatThrownBy(this::queueV2).hasMessageContaining("exactly one lab manual PDF");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_students WHERE work_id=?", Integer.class, week)).isZero();
        String old = queue(); // V1 is not affected
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        // V1 still needs a profile, whatever the page sends.
        var noProfile = new Request(new AiExportService.FilterRequest(null, null, null, null, null, null, List.of(week), null, null), List.of(week), null,
                List.of(new Assignment(week, null, "Arrays", List.of("E1"))), List.of(new StudentSelection(week, IDS.get(0))), "V1");
        assertThatThrownBy(() -> jobs.enqueue(admin, noProfile)).hasMessageContaining("valid subject profile");
        // Its pasted manual text cannot be used by V2.
        assertThatThrownBy(() -> jobs.forceRerun(admin, old, null, "V2")).hasMessageContaining("manual text");
        assertThatThrownBy(() -> jobs.forceRerun(admin, old, null, "V9")).isInstanceOf(IllegalArgumentException.class);
        // V1 has no state for work that needs a person.
        jobs.forceRerun(admin, old, null, "V1");
        var claim = jobs.claim();
        assertThatThrownBy(() -> jobs.complete(claim.id(), claim.lease(), new ResultBatch(IDS.stream().map(this::held).toList()))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void endpointsAreForAdministrators() throws Exception {
        String job = queue();
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        String url = "/api/academics/ai-evaluations", zip = "{\"jobId\":\"" + job + "\"}";
        for (String role : List.of("STUDENT", "TEACHER")) {
            mvc.perform(post(url + "/" + job + "/force-rerun").with(user("x").roles(role))).andExpect(status().isForbidden());
            mvc.perform(post(url + "/export").with(user("x").roles(role)).contentType("application/json").content(zip)).andExpect(status().isForbidden());
            mvc.perform(get(url + "/" + job + "/report?workId=" + week + "&studentId=x&view=faculty").with(user("x").roles(role))).andExpect(status().isForbidden());
        }
        var me = user(new CustomUserDetails(admin));
        mvc.perform(post(url + "/export").with(me).contentType("application/json").content(zip)).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/zip")).andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(post(url + "/" + job + "/force-rerun").with(me).contentType("application/json")
                .content("{\"students\":[{\"workId\":" + week + ",\"studentId\":\"" + IDS.get(0) + "\"}],\"evaluator\":\"V1\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.studentCount").value(1));
        mvc.perform(post(url + "/" + job + "/force-rerun").with(me).contentType("application/json").content("{\"evaluator\":\"V1\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_ACTIVE_EVALUATION"));
    }
}
