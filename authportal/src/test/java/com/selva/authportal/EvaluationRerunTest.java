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
    private long week;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        var fixture = new LabFixture(works, academicAdmin, users, named);
        User teacher = fixture.user("Rerun Teacher", "rerun.t@example.test", Role.TEACHER);
        admin = fixture.user("Rerun Admin", "rerun.admin@example.test", Role.ADMIN);
        other = fixture.user("Other Admin", "rerun.other@example.test", Role.ADMIN);
        var students = new ArrayList<User>();
        for (String id : IDS) students.add(fixture.student(id, SCOPE, "E2", "1"));
        long lab = fixture.lab(SCOPE, fixture.course(SCOPE, "RERUNS"), fixture.section(SCOPE, "E2", "1"), teacher);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        for (User student : students) works.submit(student, week, List.of(LabFixture.code("a.c"), LabFixture.pdf("r.pdf")));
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
                "DELETE FROM academic_lab_courses WHERE lab_name='RERUNS'",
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
                List.of(new Assignment(week, "data_structures_lab", "Arrays", List.of("E1"))), students)).get("id");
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

    private static Map<String, Object> ocr(String text) {
        return Map.of("page_count", 1, "sections", List.of(Map.of("pages", List.of(1), "legibility", "medium", "text", text)));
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

        var queued = jobs.forceRerun(admin, first, null);
        assertThat(queued).containsEntry("studentCount", 3).containsEntry("leftOut", 0);
        String second = (String) queued.get("id");
        assertThat(jobs.detail(admin, second)).containsEntry("runNo", 2).containsEntry("rerunOf", first)
                .containsEntry("silent", true).containsEntry("notification", "NOT_SENT").containsEntry("skipped", 0);
        // While it waits or runs, nothing can be queued twice and it cannot be repeated itself.
        assertThatThrownBy(() -> jobs.forceRerun(admin, first, null)).isInstanceOf(DuplicateEvaluationException.class);
        assertThatThrownBy(() -> jobs.forceRerun(admin, second, null)).isInstanceOf(IllegalArgumentException.class);

        assertThat(finish(IDS.stream().map(id -> row(id, "DRAFT", 16, null, null)).toArray(Result[]::new)).fresh()).isTrue();
        verify(email, times(1)).sendEmail(anyString(), anyString(), anyString());
        assertThat(jobs.detail(admin, second)).containsEntry("status", "COMPLETED").containsEntry("notification", "NOT_SENT");
        assertThat(jobs.detail(admin, first).get("results")).isEqualTo(before.get("results"));
        // A run of a run still belongs to the first job.
        String third = (String) jobs.forceRerun(admin, second, List.of(new StudentSelection(week, IDS.get(1)))).get("id");
        assertThat(jobs.detail(admin, third)).containsEntry("runNo", 3).containsEntry("rerunOf", first).containsEntry("totalStudents", 1);
        // Retrying the failed part of a silent run is silent too.
        finish(row(IDS.get(1), "FAILED", 0, null, null));
        jobs.retryFailed(admin, third);
        finish(row(IDS.get(1), "DRAFT", 12, null, null));
        verify(email, times(1)).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void onlyTheOwnerCanRepeatAndOnlyExistingWorkIsRepeated() {
        String job = queue();
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        assertThatThrownBy(() -> jobs.forceRerun(other, job, null)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> jobs.forceRerun(users.findByEmail("rerun.t@example.test").orElseThrow(), job, null)).isInstanceOf(AccessDeniedException.class);
        for (var wrong : List.of(List.<StudentSelection>of(), List.of(new StudentSelection(week, "N349999")))) {
            assertThatThrownBy(() -> jobs.forceRerun(admin, job, wrong)).isInstanceOf(IllegalArgumentException.class);
        }
        jdbc.update("DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id WHERE h.student_id=?", IDS.get(0));
        jdbc.update("DELETE FROM academic_handins WHERE student_id=?", IDS.get(0));
        assertThat(jobs.forceRerun(admin, job, null)).containsEntry("studentCount", 2).containsEntry("leftOut", 1);
    }

    @Test
    void simultaneousClicksQueueOneRun() throws Exception {
        String job = queue();
        finish(IDS.stream().map(id -> row(id, "DRAFT", 10, null, null)).toArray(Result[]::new));
        Callable<Boolean> click = () -> {
            try {
                jobs.forceRerun(admin, job, null);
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
    void zipHoldsReportsOcrManualAndPdfsOnRequest() throws Exception {
        String first = queue();
        finish(row(IDS.get(0), "DRAFT", 10, ocr("first reading"), "<html>first</html>"),
                row(IDS.get(1), "SKIPPED", 0, ocr("held reading"), "<html>must not be stored</html>"), row(IDS.get(2), "DRAFT", 11, null, null));
        String stored = jdbc.queryForObject("SELECT result_json FROM lab_evaluation_jobs WHERE id=?", String.class, first);
        assertThat(stored).doesNotContain("first reading", "<html>", "transcript", "reportHtml");

        var files = unzip(new EvaluationExportService.ExportRequest(first, null, false));
        String root = "Week-01__W" + week + "/", students = root + "students/";
        assertThat(files.keySet()).containsExactlyInAnyOrder("manifest.json", root + "lab-manual/Week_1_Manual.pdf",
                students + IDS.get(0) + "/evaluation.json", students + IDS.get(0) + "/report.html", students + IDS.get(0) + "/ocr.txt", students + IDS.get(0) + "/ocr.json",
                students + IDS.get(1) + "/ocr.txt", students + IDS.get(1) + "/ocr.json", students + IDS.get(2) + "/evaluation.json");
        assertThat(new String(files.get(root + "lab-manual/Week_1_Manual.pdf"))).startsWith("%PDF");
        assertThat(new String(files.get(students + IDS.get(0) + "/ocr.txt"))).contains("Page 1", "first reading");
        // Reports from before this change have no stored page or OCR text, and the ZIP says so.
        assertThat(json.readTree(files.get("manifest.json")).at("/weeks/0/students/2/missing").toString()).contains("report.html", "ocr.txt");

        var withPdfs = unzip(new EvaluationExportService.ExportRequest(first, null, true));
        assertThat(withPdfs.keySet()).containsAll(files.keySet()).contains(students + IDS.get(0) + "/record.pdf", students + IDS.get(1) + "/record.pdf");
        assertThat(withPdfs).hasSize(files.size() + 3);

        // For a week, the newest report counts. A later failed run does not hide an earlier report.
        jobs.forceRerun(admin, first, null);
        finish(row(IDS.get(0), "DRAFT", 18, ocr("second reading"), "<html>second</html>"),
                row(IDS.get(1), "DRAFT", 15, null, "<html>new</html>"), row(IDS.get(2), "FAILED", 0, null, null));
        var newest = unzip(new EvaluationExportService.ExportRequest(null, List.of(week), false));
        assertThat(new String(newest.get(students + IDS.get(0) + "/report.html"))).contains("second");
        assertThat(newest).containsKeys(students + IDS.get(1) + "/evaluation.json", students + IDS.get(2) + "/evaluation.json");
        assertThat(new String(unzip(new EvaluationExportService.ExportRequest(first, null, false)).get(students + IDS.get(0) + "/report.html"))).contains("first");

        assertThatThrownBy(() -> exports.prepare(other, new EvaluationExportService.ExportRequest(first, null, false))).isInstanceOf(ResourceNotFoundException.class);
        for (var wrong : Arrays.asList(null, new EvaluationExportService.ExportRequest(null, List.of(), false),
                new EvaluationExportService.ExportRequest(first, List.of(week), false), new EvaluationExportService.ExportRequest(null, List.of(1L), false))) {
            assertThatThrownBy(() -> exports.prepare(admin, wrong)).isInstanceOf(IllegalArgumentException.class);
        }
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
        }
        var me = user(new CustomUserDetails(admin));
        mvc.perform(post(url + "/export").with(me).contentType("application/json").content(zip)).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/zip")).andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(post(url + "/" + job + "/force-rerun").with(me).contentType("application/json")
                .content("{\"students\":[{\"workId\":" + week + ",\"studentId\":\"" + IDS.get(0) + "\"}]}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.studentCount").value(1));
        mvc.perform(post(url + "/" + job + "/force-rerun").with(me)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_ACTIVE_EVALUATION"));
    }
}
