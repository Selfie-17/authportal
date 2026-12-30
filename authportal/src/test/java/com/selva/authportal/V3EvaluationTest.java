package com.selva.authportal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.*;
import com.selva.authportal.service.LabEvaluationService.*;
import com.selva.authportal.testsupport.LabFixture;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Evaluator V3 with real hand-ins, an invented Gemini on this computer and stored answers instead of the workstation. */
@SpringBootTest(properties = {"RGUKT_WORKER_TOKEN=test-workstation-no-real-token-only-0003", "app.v3.gemini.api-key=test-key-never-shown",
        "app.v3.gemini.billing-confirmed=true", "app.v3.gemini.backoff-ms=2", "app.v3.gemini.timeout-seconds=1", "app.v3.gemini.retries=2"})
class V3EvaluationTest {
    private static final AcademicScope SCOPE = new AcademicScope(2095, 1, "CHEM");
    private static final List<String> IDS = List.of("N350001", "N350002", "N350003");
    private static final Map<String, Object> BUSY = Map.of("status", 503), SLOW = Map.of("slow", true);

    // ---- the invented Gemini: it answers by the word that stands on the page ----
    private static HttpServer server;
    private static final Map<String, Deque<Map<String, Object>>> SCRIPT = new ConcurrentHashMap<>();
    private static final List<String> ASKED = new CopyOnWriteArrayList<>();
    private static final AtomicInteger NOW = new AtomicInteger(), MOST = new AtomicInteger();
    private static final ObjectMapper JSON = new ObjectMapper();

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
        server.createContext("/", exchange -> {
            MOST.accumulateAndGet(NOW.incrementAndGet(), Math::max);
            try {
                var body = JSON.readTree(exchange.getRequestBody());
                byte[] pdf = Base64.getDecoder().decode(body.at("/contents/0/parts/0/inlineData/data").asText());
                String all = new String(pdf, StandardCharsets.ISO_8859_1), page = all.replaceAll("(?s).*?\\((\\w+) page\\).*", "$1");
                ASKED.add(page);
                assertThat(exchange.getRequestHeaders().getFirst("x-goog-api-key")).isEqualTo("test-key-never-shown");
                assertThat(exchange.getRequestURI().toString()).doesNotContain("key");
                var next = SCRIPT.getOrDefault(page, new ArrayDeque<>()).pollFirst();
                int status = next == null ? 200 : (int) next.getOrDefault("status", 200);
                if (next != null && next.containsKey("slow")) Thread.sleep(1500);
                else Thread.sleep(20);
                if (next != null && next.containsKey("after")) exchange.getResponseHeaders().add("Retry-After", (String) next.get("after"));
                Object value = next != null && next.containsKey("body") ? next.get("body") : answer(List.of(Map.of("kind", "code", "text", "if a => b:\n    prnt(" + page + ")")), "STOP");
                byte[] data = JSON.writeValueAsBytes(status == 200 ? value : next.getOrDefault("body", Map.of("error", Map.of("message", "private words of Google"))));
                exchange.sendResponseHeaders(status, data.length);
                exchange.getResponseBody().write(data);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                NOW.decrementAndGet();
                exchange.close();
            }
        });
        server.start();
        registry.add("app.v3.gemini.url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stop() { server.stop(0); }

    private static Map<String, Object> answer(List<?> blocks, String finish) {
        try {
            return Map.of("candidates", List.of(Map.of("finishReason", finish, "content", Map.of("parts", List.of(Map.of("text",
                            JSON.writeValueAsString(Map.of("blocks", blocks, "unclear", List.of()))))))),
                    "usageMetadata", Map.of("promptTokenCount", 1000, "candidatesTokenCount", 200, "thoughtsTokenCount", 5));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, Object> limit(String delay, String quota) {
        return Map.of("status", 429, "body", Map.of("error", Map.of("details", List.of(Map.of("retryDelay", delay),
                Map.of("violations", List.of(Map.of("quotaId", quota)))))));
    }

    @SafeVarargs
    private static void script(String page, Map<String, Object>... answers) { SCRIPT.put(page, new java.util.concurrent.ConcurrentLinkedDeque<>(List.of(answers))); }

    /** A real PDF with one word on each page. The words are not compressed, so the invented Gemini can find them. */
    static byte[] pdf(String... words) {
        var out = new StringBuilder("%PDF-1.4\n");
        var at = new ArrayList<Integer>();
        var objects = new ArrayList<String>();
        objects.add("<</Type/Catalog/Pages 2 0 R>>");
        objects.add("<</Type/Pages/Count " + words.length + "/Kids[" + String.join(" ", IntStream.range(0, words.length).mapToObj(i -> (4 + 2 * i) + " 0 R").toList()) + "]>>");
        objects.add("<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>");
        for (int i = 0; i < words.length; i++) {
            objects.add("<</Type/Page/Parent 2 0 R/MediaBox[0 0 3000 300]/Resources<</Font<</F1 3 0 R>>>>/Contents " + (5 + 2 * i) + " 0 R>>");
            String text = "BT /F1 12 Tf 20 200 Td (" + words[i] + " page) Tj ET";
            objects.add("<</Length " + text.length() + ">>stream\n" + text + "\nendstream");
        }
        for (int i = 0; i < objects.size(); i++) {
            at.add(out.length());
            out.append(i + 1).append(" 0 obj").append(objects.get(i)).append("endobj\n");
        }
        int start = out.length();
        out.append("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
        at.forEach(offset -> out.append(String.format("%010d 00000 n \n", offset)));
        out.append("trailer<</Size ").append(objects.size() + 1).append("/Root 1 0 R>>\nstartxref\n").append(start).append("\n%%EOF\n");
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    @Autowired private UserRepository users;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private LabEvaluationService jobs;
    @Autowired private V3Evaluations v3;
    @Autowired private AiDraftReviewService reviews;
    @Autowired private EvaluationExportService exports;
    @Autowired private WebApplicationContext app;
    @Autowired private ObjectMapper json;
    @MockitoBean private EmailService email;

    private User admin, other, teacher;
    private List<User> students;
    private long week;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        SCRIPT.clear();
        ASKED.clear();
        until(() -> NOW.get() == 0); // a slow answer of the test before this one
        MOST.set(0);
        var fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Three Teacher", "three.t@example.test", Role.TEACHER);
        admin = fixture.user("Three Admin", "three.admin@example.test", Role.ADMIN);
        other = fixture.user("Other Three", "three.other@example.test", Role.ADMIN);
        students = new ArrayList<>();
        for (String id : IDS) students.add(fixture.student(id, SCOPE, "E2", "1"));
        long lab = fixture.lab(SCOPE, fixture.course(SCOPE, "OOPS"), fixture.section(SCOPE, "E2", "1"), teacher);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        for (int i = 0; i < IDS.size(); i++) handIn(i, record("a" + i, "b" + i));
    }

    private void handIn(int i, MockMultipartFile... files) throws Exception {
        var all = new ArrayList<org.springframework.web.multipart.MultipartFile>(List.of(files));
        all.add(new MockMultipartFile("files", "Main.java", "text/plain", ("class Main { int x = " + i + " }").getBytes()));
        works.submit(students.get(i), week, all);
    }

    private static MockMultipartFile record(String... words) { return new MockMultipartFile("files", "My record.pdf", "application/pdf", pdf(words)); }

    @AfterEach
    void clean() {
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'";
        for (String sql : List.of(
                "DELETE j FROM lab_evaluation_jobs j JOIN users u ON u.id=j.owner_id WHERE u.email LIKE 'three.%'",
                "DELETE FROM lab_document_extractions",
                "DELETE v FROM lab_evaluation_reviews v " + mine.formatted("v.work_id"),
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE FROM academic_lab_courses WHERE session_year=2095 AND branch='CHEM'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N35000%'",
                "DELETE FROM academic_sections WHERE branch='CHEM'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N35000%'",
                "DELETE FROM users WHERE email LIKE 'three.%' OR email LIKE 'n35000%'")) jdbc.update(sql);
    }

    private String queue(String evaluator, String... ids) {
        var chosen = Arrays.stream(ids.length == 0 ? IDS.toArray(String[]::new) : ids).map(id -> new StudentSelection(week, id)).toList();
        var filters = new AiExportService.FilterRequest(null, null, null, null, null, null, List.of(week), null, null);
        boolean first = "V1".equals(evaluator);
        return (String) jobs.enqueue(admin, new Request(filters, List.of(week), null,
                List.of(new Assignment(week, first ? "oop_java_lab" : null, first ? "Classes" : "", List.of("E1"))), chosen, evaluator)).get("id");
    }

    private static void until(BooleanSupplier done) {
        long end = System.currentTimeMillis() + 15_000;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > end) fail("This did not happen in time");
            try { Thread.sleep(15); } catch (InterruptedException ex) { throw new IllegalStateException(ex); }
        }
    }

    private String state(String column, String id) {
        return jdbc.queryForObject("SELECT " + column + " FROM lab_evaluation_tasks WHERE student_id=? ORDER BY job_ms DESC LIMIT 1", String.class, id);
    }

    /** Lets the first queue work until nobody waits for Gemini. */
    private void readAll() {
        until(() -> {
            v3.poll();
            return jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_tasks WHERE ocr_state IN ('QUEUED','PROCESSING','RETRYING')", Integer.class) == 0;
        });
    }

    private static String student(Claim claim, JdbcTemplate jdbc) { return jdbc.queryForObject("SELECT student_id FROM lab_evaluation_tasks WHERE id=?", String.class, claim.id()); }

    private Result row(String id, String status, int score) {
        var hand = jdbc.queryForMap("SELECT id,revision FROM academic_handins WHERE work_id=? AND student_id=? ORDER BY revision DESC LIMIT 1", week, id);
        var dims = IntStream.rangeClosed(1, 5).mapToObj(i -> Map.of("id", "D" + i, "score", score)).toList();
        Map<String, Object> draft = !"DRAFT".equals(status) ? null : Map.of("status", "provisional", "student", Map.of("id", id),
                "inputs_summary", Map.of("lab_profile", "oop_java_lab", "execution_verified", false),
                "faculty_view", Map.of("experiments", List.of(Map.of("experiment_id", "E1", "marks", Map.of("total", score * 5, "dimensions", dims)))));
        return new Result(week, id, ((Number) hand.get("id")).longValue(), ((Number) hand.get("revision")).intValue(), status, "Test " + status, draft,
                Map.of("page_count", 1, "sections", List.of(Map.of("pages", List.of(1), "legibility", "medium", "text", "text of " + id))), "<html>faculty</html>", "<html>student</html>");
    }

    /** The workstation answers for the next student. */
    private String evaluate(String status) {
        var claim = v3.claim();
        String id = student(claim, jdbc);
        long at = System.currentTimeMillis();
        v3.complete(claim.id(), claim.lease(), new ResultBatch(List.of(row(id, status, 15)), "V3", "3", Map.of("steps", List.of(Map.of("at", at, "step", "gpu_wait", "seconds", 1)),
                "students", List.of(Map.of("workId", week, "studentId", id, "events", List.of(Map.of("at", at, "step", "evaluation", "seconds", 30),
                        Map.of("at", at, "step", "model", "stage", "code_reader", "attempt", 1, "seconds", 9, "result", "ok"), Map.of("at", at, "step", "report", "seconds", 0.4)))))));
        return id;
    }

    /** Next automatic tries are due at once. */
    private void hurry() { jdbc.update("UPDATE lab_evaluation_tasks SET next_ms=0"); }

    private JsonNode progress(String job, String id) {
        for (JsonNode s : json.valueToTree(v3.progress(admin, job)).path("students")) if (id.equals(s.path("studentId").asText())) return s;
        throw new AssertionError(id);
    }

    @Test
    void aRecordIsReadThenEvaluatedAndTheWorkstationNeverGetsThePdf() throws Exception {
        String job = queue("V3", IDS.get(0));
        assertThat(v3.claim()).as("nothing to evaluate before the record is read").isNull();
        readAll();
        assertThat(ASKED).containsExactlyInAnyOrder("a0", "b0");
        var claim = v3.claim();
        assertThat(claim.evaluator()).isEqualTo("V3");
        assertThat(claim.assignments()).singleElement().extracting(Assignment::profile).isEqualTo("oop_java_lab");
        var pages = json.valueToTree(claim.extraction()).path("pages");
        // Exactly as written, with the mistakes and the indentation.
        assertThat(pages.at("/0/text").asText()).isEqualTo("if a => b:\n    prnt(a0)");
        assertThat(pages.at("/1/status").asText()).isEqualTo("ok");
        assertThat(json.writeValueAsString(claim)).doesNotContain(IDS.get(0), "My record", "test-key");

        var out = new ByteArrayOutputStream();
        v3.download(claim.id(), claim.lease()).writeTo(out);
        var files = new TreeMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) files.put(entry.getName(), zip.readAllBytes());
        }
        assertThat(files.keySet().stream().filter(name -> name.endsWith(".pdf"))).singleElement().asString().contains("/manual/");
        assertThat(files.keySet()).anyMatch(name -> name.endsWith("/code/Main.java")).noneMatch(name -> name.contains(IDS.get(1)));
        assertThat(new String(files.get(files.keySet().stream().filter(n -> n.endsWith("Main.java")).findFirst().orElseThrow()))).isEqualTo("class Main { int x = 0 }");

        for (var stage : List.of(List.of("code_analysis", "Code analysis"), List.of("question_checks", "Questions and marks"))) {
            v3.heartbeat(claim.id(), claim.lease(), new Progress(stage.get(0), 0, 0));
            assertThat(progress(job, IDS.get(0)).path("stage").asText()).isEqualTo(stage.get(1));
        }
        v3.heartbeat(claim.id(), claim.lease(), new Progress("scoring", 0, 0));
        assertThat(progress(job, IDS.get(0)).path("stage").asText()).isEqualTo("Checking marks");
        v3.complete(claim.id(), claim.lease(), new ResultBatch(List.of(row(IDS.get(0), "DRAFT", 15)), "V3", "3", null));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED").containsEntry("reportCount", 1).containsEntry("evaluatorName", "V3").containsEntry("silent", true);
        assertThat(jobs.detail(admin, job).get("config").toString()).contains("Gemini API", "gemini-3.5-flash-lite", "qwen3.5:9b").doesNotContain("test-key");
        // The answer that comes twice changes nothing.
        assertThatThrownBy(() -> v3.complete(claim.id(), claim.lease(), new ResultBatch(List.of(row(IDS.get(0), "DRAFT", 1)), "V3", "3", null))).isInstanceOf(LeaseExpired.class);
        assertThat(jdbc.queryForObject("SELECT marks FROM lab_evaluation_students WHERE job_id=?", String.class, job)).contains("75");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_extraction_pages WHERE raw_key IS NOT NULL", Integer.class)).isEqualTo(2);
        var archive = new ByteArrayOutputStream();
        exports.prepare(admin, new EvaluationExportService.ExportRequest(job, null)).write(archive);
        assertThat(archive.size()).isPositive();
        verifyNoInteractions(email);
    }

    @Test
    void oneStudentIsEvaluatedWhileAnotherIsStillReadAndEachReportIsThereAtOnce() {
        script("a2", SLOW);
        String job = queue("V3");
        until(() -> { v3.poll(); return "COMPLETED".equals(state("ocr_state", IDS.get(0))) && "COMPLETED".equals(state("ocr_state", IDS.get(1))); });
        assertThat(state("ocr_state", IDS.get(2))).isEqualTo("PROCESSING");
        String first = evaluate("DRAFT");
        var detail = jobs.detail(admin, job);
        assertThat(detail).containsEntry("status", "RUNNING").containsEntry("reportCount", 1);
        assertThat((List<?>) detail.get("results")).hasSize(1);
        // The teacher can already open it.
        assertThat(json.valueToTree(reviews.drafts(teacher, week, first)).toString()).contains("\"evaluator\":\"V3\"");
        evaluate("NEEDS_REVIEW");
        readAll();
        evaluate("DRAFT");
        assertThat(jobs.detail(admin, job)).containsEntry("status", "PARTIAL").containsEntry("reportCount", 2).containsEntry("skipped", 1).containsEntry("failed", 0);
        assertThat(MOST.get()).isLessThanOrEqualTo(3);
        var p = progress(job, first);
        assertThat(p.path("ocrSeconds").isNumber() && p.path("evaluationSeconds").isNumber() && p.path("reportSavedAt").isTextual()).isTrue();
        assertThat(p.path("skippedStages").toString()).contains("PaddleOCR", "Qwen page reading");
        assertThat(p.at("/gemini/inputTokens").asInt()).isEqualTo(2000);
        assertThat(p.at("/gemini/outputTokens").asInt()).isEqualTo(410);
        assertThat(p.path("reportSeconds").asDouble()).isEqualTo(0.4);
        var times = json.valueToTree(jobs.times(admin, job));
        assertThat(times.path("students")).hasSize(3);
        assertThat(times.toString()).contains("\"paddle_ocr\"", "\"skipped\"", "\"ocr_page\"", "\"model_queue\"", "\"gpu_wait\"");
        var compared = json.valueToTree(v3.comparison(admin));
        assertThat(compared).anySatisfy(row -> {
            assertThat(row.path("evaluatorName").asText()).isEqualTo("V3");
            assertThat(row.path("reports").asInt()).isEqualTo(2);
            assertThat(row.path("averageEvaluationSeconds").asDouble()).isEqualTo(30.0);
        });
    }

    @Test
    void busyTimedOutAndMalformedAnswersAreRepeatedAndGoodPagesAreKept() {
        script("a0", BUSY, SLOW);                                                      // works at the third request
        script("b0", limit("0.01s", "PerMinutePerProject"), Map.of("body", answer(List.of("no block"), "STOP")));
        script("a1", BUSY, BUSY, BUSY, BUSY);                                           // needs a second round
        String job = queue("V3", IDS.get(0), IDS.get(1));
        v3.poll(); // once, so the second round waits
        until(() -> "COMPLETED".equals(state("ocr_state", IDS.get(0))) && "RETRYING".equals(state("ocr_state", IDS.get(1))));
        assertThat(jdbc.queryForList("SELECT result FROM lab_extraction_calls WHERE page=1 AND task_id=(SELECT id FROM lab_evaluation_tasks WHERE student_id=?) ORDER BY id", String.class, IDS.get(0)))
                .containsExactly("unavailable", "timeout", "ok");
        assertThat(jdbc.queryForList("SELECT result FROM lab_extraction_calls WHERE page=2 AND task_id=(SELECT id FROM lab_evaluation_tasks WHERE student_id=?) ORDER BY id", String.class, IDS.get(0)))
                .containsExactly("rate_limited", "not_json", "ok");
        assertThat(state("message", IDS.get(1))).contains("overloaded", "1 of 2 pages", "Trying again by itself").doesNotContain("private words");
        hurry();
        readAll();
        assertThat(Collections.frequency(ASKED, "b1")).as("a good page is read only once").isEqualTo(1);
        assertThat(progress(job, IDS.get(1)).at("/gemini/retries").asInt()).isEqualTo(3);
        assertThat(evaluate("DRAFT")).isEqualTo(IDS.get(0));
        assertThat(evaluate("DRAFT")).isEqualTo(IDS.get(1));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED");
    }

    @Test
    void aFailedReadingBlocksNobodyAndOnlyItIsRepeated() throws Exception {
        var many = new ArrayList<Map<String, Object>>(Collections.nCopies(9, BUSY));
        SCRIPT.put("a1", new java.util.concurrent.ConcurrentLinkedDeque<>(many));
        String job = queue("V3");
        until(() -> { hurry(); v3.poll(); return "FAILED".equals(state("ocr_state", IDS.get(1))) && "COMPLETED".equals(state("ocr_state", IDS.get(0))) && "COMPLETED".equals(state("ocr_state", IDS.get(2))); });
        evaluate("DRAFT");
        evaluate("DRAFT");
        assertThat(jobs.detail(admin, job)).containsEntry("status", "PARTIAL").containsEntry("failed", 1).containsEntry("canRetry", true);
        assertThat(progress(job, IDS.get(1)).path("message").asText()).contains("1 of 2 pages");
        int before = ASKED.size();
        assertThatThrownBy(() -> v3.retry(admin, job, new V3Evaluations.Selection(null, "EVALUATION"))).hasMessageContaining("Nothing");
        assertThatThrownBy(() -> v3.retry(admin, job, new V3Evaluations.Selection(List.of(new StudentSelection(week, IDS.get(0))), null))).hasMessageContaining("Nothing");
        var mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        String url = "/api/academics/ai-evaluations/" + job;
        mvc.perform(post(url + "/retry-failed").with(user(new CustomUserDetails(other)))).andExpect(status().isNotFound());
        mvc.perform(post(url + "/retry-failed").with(user(new CustomUserDetails(admin)))).andExpect(status().isAccepted()).andExpect(jsonPath("$.studentCount").value(1));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "RUNNING").containsEntry("reportCount", 2);
        assertThatThrownBy(() -> queue("V2", IDS.get(1))).isInstanceOf(DuplicateEvaluationException.class);
        readAll();
        assertThat(ASKED.subList(before, ASKED.size())).containsExactly("a1");
        assertThat(evaluate("DRAFT")).isEqualTo(IDS.get(1));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED").containsEntry("reportCount", 3).containsEntry("canRetry", false);

        mvc.perform(get(url + "/extraction").param("workId", "" + week).param("studentId", IDS.get(1)).with(user(new CustomUserDetails(admin))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pages.length()").value(2)).andExpect(jsonPath("$.pages[0].blocks[0].kind").value("code"));
        for (String page : List.of("/progress", "/extraction?workId=" + week + "&studentId=" + IDS.get(1)))
            mvc.perform(get(url + page).with(user(new CustomUserDetails(other)))).andExpect(status().isNotFound());
        mvc.perform(get("/api/academics/ai-evaluations/comparison").with(user(new CustomUserDetails(teacher)))).andExpect(status().isForbidden());
        assertThatThrownBy(() -> v3.progress(teacher, job)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aFailedEvaluationIsRepeatedWithoutGemini() {
        String job = queue("V3", IDS.get(0));
        readAll();
        int asked = ASKED.size();
        // The model is not available, the program stops, the answer is malformed: three tries, then a person decides.
        var claim = v3.claim();
        v3.complete(claim.id(), claim.lease(), new ResultBatch(List.of(row(IDS.get(0), "FAILED", 0)), "V3", "3", null));
        assertThat(state("eval_state", IDS.get(0))).isEqualTo("RETRYING");
        assertThat(jobs.detail(admin, job)).containsEntry("status", "RUNNING");
        hurry();
        claim = v3.claim();
        v3.fail(claim.id(), claim.lease(), null);
        hurry();
        var third = v3.claim();
        assertThatThrownBy(() -> v3.complete(third.id(), third.lease(), new ResultBatch(List.of(row(IDS.get(0), "DRAFT", 15)), "V2", "2.2", null))).isInstanceOf(IllegalArgumentException.class);
        assertThat(state("eval_state", IDS.get(0))).isEqualTo("FAILED");
        assertThat(jobs.detail(admin, job)).containsEntry("status", "FAILED").containsEntry("failed", 1);
        assertThat(v3.claim()).isNull();

        v3.retry(admin, job, new V3Evaluations.Selection(null, "EVALUATION"));
        evaluate("DRAFT");
        assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED");
        assertThat(ASKED).hasSize(asked);
        // A new run of the same record uses the saved text as well.
        jobs.forceRerun(admin, job, null, "V3");
        readAll();
        assertThat(state("ocr_reused", IDS.get(0))).isEqualTo("1");
        evaluate("DRAFT");
        assertThat(ASKED).hasSize(asked);
    }

    @Test
    void afterARestartEveryStageGoesOnWhereItWas() {
        script("b0", SLOW);
        String job = queue("V3", IDS.get(0));
        v3.poll();
        until(() -> jdbc.queryForObject("SELECT COUNT(*) FROM lab_extraction_pages WHERE state='OK'", Integer.class) == 1);
        // Stopped while page 2 is read: the old claim is worth nothing any more, and page 1 is not read again.
        v3.resume();
        readAll();
        assertThat(Collections.frequency(ASKED, "a0")).isEqualTo(1);
        // Stopped between the two stages: the text is there. Stopped during the evaluation: the lease runs out.
        v3.resume();
        var lost = v3.claim();
        jdbc.update("UPDATE lab_evaluation_tasks SET lease_until=1 WHERE id=?", lost.id());
        assertThat(v3.claim()).as("the pause before the next try").isNull();
        assertThatThrownBy(() -> v3.heartbeat(lost.id(), lost.lease(), null)).isInstanceOf(LeaseExpired.class);
        hurry();
        int asked = ASKED.size();
        evaluate("DRAFT");
        assertThat(ASKED).hasSize(asked);
        assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_students WHERE job_id=?", Integer.class, job)).isEqualTo(1);
    }

    @Test
    void anUnreadablePageIsMarkedAndNeverCountedAsEmpty() {
        script("a0", Map.of("body", answer(List.of(), "SAFETY")));
        script("b0", Map.of("body", answer(List.of(), "STOP")));
        script("a1", Map.of("body", answer(List.of(), "RECITATION")), Map.of("body", answer(List.of(), "RECITATION")), Map.of("body", answer(List.of(), "RECITATION")));
        script("b1", Map.of("body", answer(List.of(), "MAX_TOKENS")));
        String job = queue("V3", IDS.get(0), IDS.get(1));
        readAll();
        assertThat(jdbc.queryForList("SELECT p.state FROM lab_extraction_pages p JOIN lab_evaluation_tasks t ON t.extraction_id=p.extraction_id ORDER BY t.student_id,p.page", String.class))
                .containsExactly("UNREAD", "EMPTY", "UNREAD", "UNREAD");
        evaluate("NEEDS_REVIEW");
        evaluate("NEEDS_REVIEW");
        assertThat(progress(job, IDS.get(0)).at("/pages/unread").asInt()).isEqualTo(1);
        // Held submissions are repeated only when somebody asks for that student. Then only the unread page goes out again.
        assertThatThrownBy(() -> v3.retry(admin, job, null)).hasMessageContaining("Nothing");
        ASKED.clear();
        jdbc.update("UPDATE lab_evaluation_tasks SET ocr_work_ms=50000 WHERE student_id=?", IDS.get(0));
        v3.retry(admin, job, new V3Evaluations.Selection(List.of(new StudentSelection(week, IDS.get(0))), "OCR"));
        readAll();
        assertThat(ASKED).containsExactly("a0");
        // The pages of the first try are kept, so its time is kept as well.
        assertThat(jdbc.queryForObject("SELECT ocr_work_ms FROM lab_evaluation_tasks WHERE student_id=?", Long.class, IDS.get(0))).isGreaterThan(50000);
    }

    @Test
    void wrongSettingsStopAtOnceAndNamedInPlainWords() {
        script("a0", limit("18310s", "GenerateRequestsPerDayPerProjectPerModel-FreeTier"));
        script("a1", Map.of("status", 404));
        script("a2", limit("900s", "PerDayPerProject"));
        String job = queue("V3");
        until(() -> { v3.poll(); return List.of("FAILED", "RETRYING").contains(state("ocr_state", IDS.get(0))) && "FAILED".equals(state("ocr_state", IDS.get(1))) && "RETRYING".equals(state("ocr_state", IDS.get(2))); });
        assertThat(state("message", IDS.get(0))).contains("free tier");
        assertThat(state("message", IDS.get(1))).contains("GEMINI_OCR_MODEL");
        // A long wait is spent in the queue, not by holding a place.
        assertThat(jdbc.queryForObject("SELECT next_ms FROM lab_evaluation_tasks WHERE student_id=?", Long.class, IDS.get(2))).isGreaterThan(System.currentTimeMillis() + 800_000);
        assertThat(Collections.frequency(ASKED, "a0") + Collections.frequency(ASKED, "a1") + Collections.frequency(ASKED, "a2")).isEqualTo(3);
        assertThat(jobs.detail(admin, job)).containsEntry("status", "RUNNING");
    }

    @Test
    void thePdfIsChosenLikeInV2() throws Exception {
        byte[] output = pdf("word ".repeat(60));
        handIn(0, record("a0", "b0"), new MockMultipartFile("files", "Output.pdf", "application/pdf", output));
        handIn(1, record("c1"), new MockMultipartFile("files", "Second.pdf", "application/pdf", pdf("d1")));
        handIn(2, LabFixture.pdf("broken.pdf"));
        String job = queue("V3");
        readAll();
        assertThat(state("ocr_state", IDS.get(0))).isEqualTo("COMPLETED");
        assertThat(state("note", IDS.get(0))).contains("Check the typed PDF by hand: Output.pdf");
        assertThat(state("message", IDS.get(1))).contains("found 2");
        assertThat(state("message", IDS.get(2))).contains("could not be opened");
        assertThat(ASKED).containsExactlyInAnyOrder("a0", "b0");
        var claim = v3.claim();
        assertThat(claim.extraction().get("note").toString()).contains("Output.pdf");
        v3.complete(claim.id(), claim.lease(), new ResultBatch(List.of(row(IDS.get(0), "DRAFT", 10)), "V3", "3", null));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "PARTIAL").containsEntry("skipped", 2).containsEntry("failed", 0);
    }

    @Test
    void theSameFileOfTwoStudentsIsReadOnceAndTwoJobsNeverShareAStudent() throws Exception {
        handIn(1, record("a0", "b0"));
        queue("V3", IDS.get(0), IDS.get(1));
        assertThatThrownBy(() -> queue("V3", IDS.get(0))).isInstanceOf(DuplicateEvaluationException.class);
        until(() -> { hurry(); v3.poll(); return "COMPLETED".equals(state("ocr_state", IDS.get(0))) && "COMPLETED".equals(state("ocr_state", IDS.get(1))); });
        assertThat(ASKED).containsExactlyInAnyOrder("a0", "b0");
    }

    @Test
    void studentsWhoFinishTogetherEndTheJobOnce() throws Exception {
        for (int round = 0; round < 4; round++) {
            String job = queue("V3");
            readAll();
            var claims = List.of(v3.claim(), v3.claim(), v3.claim());
            try (var pool = Executors.newFixedThreadPool(3)) {
                for (var done : pool.invokeAll(claims.stream().map(c -> (java.util.concurrent.Callable<Object>) () -> {
                    v3.complete(c.id(), c.lease(), new ResultBatch(List.of(row(student(c, jdbc), "DRAFT", 15)), "V3", "3", null));
                    return null;
                }).toList())) done.get();
            }
            assertThat(jobs.detail(admin, job)).containsEntry("status", "COMPLETED").containsEntry("reportCount", 3);
        }
    }

    @Test
    void theOldVersionsKeepTheirOwnQueueAndTheOlderRequestGoesFirst() {
        String old = queue("V1", IDS.get(0));
        jdbc.update("UPDATE lab_evaluation_jobs SET created_ms=created_ms-1000 WHERE id=?", old);
        String third = queue("V3", IDS.get(1));
        readAll();
        String second = queue("V2", IDS.get(2));
        jdbc.update("UPDATE lab_evaluation_jobs SET created_ms=created_ms+1000 WHERE id=?", second);
        var claim = v3.claim();
        assertThat(claim.id()).isEqualTo(old);
        assertThat(claim.evaluator()).isEqualTo("V1");
        assertThat(claim.extraction()).isNull();
        v3.heartbeat(old, claim.lease(), null);
        v3.fail(old, claim.lease(), null);
        assertThat(jobs.detail(admin, old)).containsEntry("status", "FAILED").containsEntry("evaluatorName", "V1");
        assertThat(evaluate("DRAFT")).isEqualTo(IDS.get(1));
        var v2 = v3.claim();
        assertThat(v2.id()).isEqualTo(second);
        v3.complete(second, v2.lease(), new ResultBatch(List.of(row(IDS.get(2), "DRAFT", 12)), "V2", "2.2", null));
        assertThat(jobs.detail(admin, second)).containsEntry("status", "COMPLETED").containsEntry("evaluatorName", "V2.2");
        assertThat(jobs.detail(admin, third)).containsEntry("status", "COMPLETED");
        assertThatThrownBy(() -> v3.progress(admin, second)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> v3.retry(admin, second, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(ASKED).containsExactlyInAnyOrder("a1", "b1");
    }

    /** Without a confirmed paid key nothing is queued, nothing is sent, and the page gets the reason. */
    @Test
    void studentRecordsWaitForAPaidKey() throws Exception {
        for (var reader : List.of(new GeminiReader(json, "", "gemini-3.5-flash-lite", "http://127.0.0.1:1", true, 1, 1, 0, 1, "q"),
                new GeminiReader(json, "secret-key", "gemini-3.5-flash-lite", "http://127.0.0.1:1", false, 1, 1, 0, 1, "q"))) {
            assertThat(reader.unavailable()).isNotNull().doesNotContain("secret-key");
            assertThat(reader.config().toString()).doesNotContain("secret-key");
        }
        assertThat(json.valueToTree(jobs.studentStatuses(admin, week)).at("/weekMeta").has("v3Unavailable")).isTrue();
        assertThat(jobs.studentStatuses(admin, week).toString()).contains("v3Unavailable=null");
    }
}
