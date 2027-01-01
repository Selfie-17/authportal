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
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Evaluator v0 with real hand-ins. The workstation is replaced by its questions and answers. The knowledge store is a list in
 * memory that only this test uses: pgvector itself is tested in PgVectorStoreTest, against a real database.
 */
@SpringBootTest(properties = {"RGUKT_WORKER_TOKEN=test-workstation-no-real-token-only-0004", "app.knowledge.embedding-model=test-embedding"})
class V0EvaluationTest {
    private static final AcademicScope SCOPE = new AcademicScope(2096, 1, "CIVIL");
    private static final List<String> IDS = List.of("N360001", "N360002");
    private static final String SHA = "a".repeat(64), SETTINGS = "b".repeat(64), WORKER = "/api/analysis-worker/";

    static class ListStore implements KnowledgeStore {
        record Row(Scope scope, String model, Chunk chunk) {}
        final List<Row> rows = new ArrayList<>();
        String off;
        boolean broken;

        @Override public String unavailable() { return off; }

        private void work() { if (broken) throw new IllegalStateException("password=secret"); }

        @Override public Map<Key, String> known(Scope scope, String model) {
            work();
            var found = new HashMap<Key, String>();
            for (var r : rows) if (r.scope().equals(scope) && r.model().equals(model)) found.put(r.chunk().key(), r.chunk().sha());
            return found;
        }

        @Override public void save(Scope scope, String model, List<Chunk> chunks) {
            work();
            for (var c : chunks) {
                rows.removeIf(r -> r.scope().equals(scope) && r.model().equals(model) && r.chunk().key().equals(c.key()));
                rows.add(new Row(scope, model, c));
            }
        }

        @Override public void keepOnly(Scope scope, String model, Set<Key> present) {
            rows.removeIf(r -> r.scope().equals(scope) && r.model().equals(model) && !present.contains(r.chunk().key()));
        }

        @Override public List<Hit> search(Scope s, String model, float[] query, int limit) {
            work();
            return rows.stream().filter(r -> r.model().equals(model) && r.scope().institution().equals(s.institution()) && r.scope().courseId() == s.courseId()
                            && r.scope().semester() == s.semester() && (r.scope().workId() == 0 || r.scope().workId() == s.workId()))
                    .map(r -> new Hit(r.chunk().key().sourceType(), r.chunk().key().sourceId(), r.chunk().key().part(), r.chunk().label(), r.chunk().content(),
                            r.chunk().sha(), r.scope().workId(), cosine(r.chunk().vector(), query)))
                    .sorted(Comparator.comparingDouble(Hit::similarity).reversed()).limit(limit).toList();
        }

        private static double cosine(float[] a, float[] b) {
            double ab = 0, aa = 0, bb = 0;
            for (int i = 0; i < a.length; i++) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i]; }
            return ab / Math.sqrt(aa * bb);
        }
    }

    @TestConfiguration
    static class Stores {
        @Bean @Primary ListStore listStore() { return new ListStore(); }
    }

    @Autowired private ListStore store;
    @Autowired private UserRepository users;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private LabEvaluationService jobs;
    @Autowired private WebApplicationContext app;
    @Autowired private ObjectMapper json;
    @MockitoBean private EmailService email;

    private MockMvc mvc;
    private User admin, teacher, stranger;
    private List<User> students;
    private long lab, week, next;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        var fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Zero Teacher", "zero.t@example.test", Role.TEACHER);
        stranger = fixture.user("Zero Stranger", "zero.s@example.test", Role.TEACHER);
        admin = fixture.user("Zero Admin", "zero.admin@example.test", Role.ADMIN);
        students = new ArrayList<>();
        for (String id : IDS) students.add(fixture.student(id, SCOPE, "E2", "1"));
        lab = fixture.lab(SCOPE, fixture.course(SCOPE, "OOPS"), fixture.section(SCOPE, "E2", "1"), teacher);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        next = fixture.publishedWeek(teacher, lab, 2);
        for (var s : students) for (long w : List.of(week, next)) hand(s, w);
    }

    private void hand(User student, long work) throws Exception {
        works.submit(student, work, List.of(LabFixture.pdf("r.pdf"), new MockMultipartFile("files", "Main.java", "text/plain", "class Main {}".getBytes())));
    }

    @AfterEach
    void clean() {
        store.rows.clear();
        store.off = null;
        store.broken = false;
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'";
        for (String sql : List.of("DELETE FROM lab_document_extractions WHERE provider='PaddleOCR-VL'",
                "DELETE j FROM lab_evaluation_jobs j JOIN users u ON u.id=j.owner_id WHERE u.email LIKE 'zero.%'",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE FROM knowledge_concepts", "DELETE FROM knowledge_outcomes",
                "DELETE FROM academic_lab_courses WHERE session_year=2096 AND branch='CIVIL'", "DELETE FROM academic_enrollments WHERE student_id LIKE 'N36000%'",
                "DELETE FROM academic_sections WHERE branch='CIVIL'", "DELETE FROM student_roster WHERE student_id LIKE 'N36000%'",
                "DELETE FROM users WHERE email LIKE 'zero.%' OR email LIKE 'n36000%'")) jdbc.update(sql);
    }

    // ---- the workstation ----

    private String queue(String evaluator, long work, String... ids) {
        var chosen = Arrays.stream(ids.length == 0 ? IDS.toArray(String[]::new) : ids).map(id -> new StudentSelection(work, id)).toList();
        var filters = new AiExportService.FilterRequest(null, null, null, null, null, null, List.of(work), null, null);
        boolean first = "V1".equals(evaluator);
        return (String) jobs.enqueue(admin, new Request(filters, List.of(work), null,
                List.of(new Assignment(work, first ? "oop_java_lab" : null, first ? "Classes" : "", List.of("E1"))), chosen, evaluator)).get("id");
    }

    private JsonNode ask(Claim claim, String action, Object payload, int expected) throws Exception {
        String answer = mvc.perform(post(WORKER + claim.id() + "/v0/" + action).header("X-Worker-Token", "test-workstation-no-real-token-only-0004")
                        .header("X-Job-Lease", claim.lease()).contentType("application/json").content(json.writeValueAsString(payload)))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return answer.isEmpty() ? null : json.readTree(answer);
    }

    private static Map<String, Object> chunk(String type, String source, String label, String content, boolean subject, float... vector) {
        var chunk = new HashMap<String, Object>(Map.of("sourceType", type, "sourceId", source, "part", 0, "label", label, "content", content, "subject", subject));
        if (vector.length > 0) chunk.put("vector", vector);
        return chunk;
    }

    private static List<Map<String, Object>> material(boolean vectors) {
        return List.of(chunk("LAB_MANUAL", "page-1", "Lab manual, page 1", "Write a class with a private field.", false, vectors ? new float[]{1, 0, 0} : new float[0]),
                chunk("COURSE_PROFILE", "oop_java_lab", "Course profile", "Classes hide their fields.", true, vectors ? new float[]{.8f, .6f, 0} : new float[0]),
                chunk("RUBRIC", "rubric", "Rubric", "Five dimensions with 20 marks each.", true, vectors ? new float[]{0, 0, 1} : new float[0]));
    }

    private Map<String, Object> preparation(long work, List<?> chunks) {
        return Map.of("workId", work, "profile", "oop_java_lab", "concepts", List.of(Map.of("name", "classes  and Objects", "confidence", .8, "place", "Lab manual, page 1"),
                        Map.of("name", "Interfaces", "confidence", .3, "place", "Lab manual, page 1"), Map.of("name", "Not in the list", "confidence", .9, "place", "x")),
                "facts", Map.of("source", "Course profile oop_java_lab (v2.2)", "outcomes", List.of(Map.of("code", "CO3", "text", "Class & Object")),
                        "concepts", List.of(Map.of("name", "Classes and objects", "outcomes", List.of("CO3"), "dimensions", List.of("D4"), "related", List.of("Interfaces", "Nothing")),
                                Map.of("name", "Interfaces", "outcomes", List.of(), "dimensions", List.of(), "related", List.of()))), "chunks", chunks);
    }

    private Map<String, Object> question(long work, String id, float[]... vectors) {
        return Map.of("workId", work, "studentId", id, "profile", "oop_java_lab", "vectors", vectors,
                "concepts", List.of(Map.of("name", "Classes and objects", "confidence", .6, "place", "Main.java")));
    }

    private Claim prepared(long work, String... ids) throws Exception {
        queue(null, work, ids);
        var claim = jobs.claim();
        var answer = ask(claim, "prepare", preparation(work, material(false)), 200);
        if (answer.path("missing").size() > 0) {
            var all = material(true);
            var missing = new ArrayList<>();
            answer.path("missing").forEach(i -> missing.add(all.get(i.asInt())));
            ask(claim, "vectors", Map.of("workId", work, "chunks", missing), 200);
        }
        return claim;
    }

    private Result row(long work, String id, String status, Map<String, Object> context) {
        var hand = jdbc.queryForMap("SELECT id,revision FROM academic_handins WHERE work_id=? AND student_id=? ORDER BY revision DESC LIMIT 1", work, id);
        var dims = IntStream.rangeClosed(1, 5).mapToObj(i -> Map.of("id", "D" + i, "score", 15)).toList();
        Map<String, Object> draft = !"DRAFT".equals(status) ? null : Map.of("status", "provisional", "student", Map.of("id", id),
                "inputs_summary", Map.of("lab_profile", "oop_java_lab", "execution_verified", false),
                "faculty_view", Map.of("experiments", List.of(Map.of("experiment_id", "E1", "marks", Map.of("total", 75, "dimensions", dims))),
                        "concepts_needing_practice", List.of(Map.of("concept", "Loops"))));
        return new Result(work, id, ((Number) hand.get("id")).longValue(), ((Number) hand.get("revision")).intValue(), status, "Test " + status, draft,
                null, draft == null ? null : "<html>faculty</html>", draft == null ? null : "<html>student</html>", context);
    }

    private static Map<String, Object> trace() {
        return Map.of("ocr", Map.of("state", "OK", "reused", true, "pages", 2), "code", List.of(Map.of("name", "Main.java", "language", "Java", "lines", 1)),
                "model", "qwen3.5:9b", "configVersion", "v0 0.1, kit v2.2, 0123456789", "evidence", List.of());
    }

    private void finish(Claim claim, Result... rows) { jobs.complete(claim.id(), claim.lease(), new ResultBatch(List.of(rows), "V0", "0.1")); }

    // ---- versions ----

    @Test
    void withoutAChoiceV0RunsAndEveryEvaluationKeepsItsVersion() throws Exception {
        String job = queue(null, week);
        assertThat(jobs.detail(admin, job)).containsEntry("evaluator", "V0").containsEntry("evaluatorName", "v0.4").containsEntry("silent", true);
        assertThat(jobs.detail(admin, job).get("config").toString()).contains("PaddleOCR-VL", "test-embedding");
        var claim = jobs.claim();
        assertThat(claim.evaluator()).isEqualTo("V0");
        assertThat(claim.assignments()).singleElement().extracting(Assignment::profile).isEqualTo("oop_java_lab");
        jobs.heartbeat(claim.id(), claim.lease(), new Progress("context", 1, 2));
        assertThat(jobs.detail(admin, job).get("message")).isEqualTo("Looking up course knowledge 1 of 2");
        var rows = List.of(row(week, IDS.get(0), "DRAFT", trace()), row(week, IDS.get(1), "FAILED", null));
        // Nobody else can answer for v0, and a draft must say what it was based on.
        for (String wrong : Arrays.asList(null, "V1", "V2")) assertThatThrownBy(() -> jobs.complete(claim.id(), claim.lease(), new ResultBatch(rows, wrong))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> finish(claim, row(week, IDS.get(0), "DRAFT", null), rows.get(1))).hasMessageContaining("context");
        finish(claim, rows.toArray(Result[]::new));
        assertThat(jobs.detail(admin, job)).containsEntry("status", "PARTIAL").containsEntry("notification", "NOT_SENT");

        // Retry stays with v0. The legacy evaluator runs when it is chosen, and the first result stays what it was.
        String retry = (String) jobs.retryFailed(admin, job).get("id");
        assertThat(jobs.detail(admin, retry)).containsEntry("evaluator", "V0").containsEntry("totalStudents", 1);
        finish(jobs.claim(), row(week, IDS.get(1), "FAILED", null));
        String old = (String) jobs.forceRerun(admin, job, null, "legacy").get("id");
        assertThat(jobs.detail(admin, old)).containsEntry("evaluator", "V2");
        var second = jobs.claim();
        assertThat(second.evaluator()).isEqualTo("V2");
        ask(second, "prepare", preparation(week, List.of()), 400); // questions of v0 are closed for others
        jobs.complete(second.id(), second.lease(), new ResultBatch(List.of(row(week, IDS.get(0), "DRAFT", null), row(week, IDS.get(1), "FAILED", null)), "V2", "2.2"));
        assertThat(jobs.detail(admin, old)).containsEntry("evaluatorName", "V2.2");
        assertThat(jobs.detail(admin, job)).containsEntry("evaluatorName", "v0.1").containsEntry("status", "PARTIAL");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_contexts WHERE job_id=?", Integer.class, old)).isZero();
        String again = (String) jobs.forceRerun(admin, old, List.of(new StudentSelection(week, IDS.get(0))), null).get("id");
        assertThat(jobs.detail(admin, again)).containsEntry("evaluator", "V0");
        verifyNoInteractions(email);
    }

    @Test
    void thePageGetsTheDefaultFromTheServer() throws Exception {
        String url = "/api/academics/ai-evaluations/versions";
        mvc.perform(get(url).with(user(new CustomUserDetails(admin)))).andExpect(status().isOk()).andExpect(jsonPath("$.defaultVersion").value("V0"))
                .andExpect(jsonPath("$.legacyVersion").value("V2")).andExpect(jsonPath("$.versions[0].label").value("v0.4 – Context-Aware Evaluation"))
                .andExpect(jsonPath("$.versions[1].label").value("Legacy – Existing Evaluation"));
        // The page names the version that the workstation runs.
        assertThat(java.nio.file.Files.readString(java.nio.file.Path.of("../lab-evaluator/pipeline/ingest.py"))).contains("\"v0\": \"0.4\"");
        mvc.perform(get(url).with(user(new CustomUserDetails(students.getFirst())))).andExpect(status().isForbidden());
        assertThat(new EvaluationVersions("legacy").choose(null)).isEqualTo("V2");
        assertThat(new EvaluationVersions("v0").choose(" v1 ")).isEqualTo("V1");
        assertThatThrownBy(() -> new EvaluationVersions("v9")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue("V9", week)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSubjectWithoutAProfileIsRefusedAndNotGivenToAnotherEvaluator() {
        jdbc.update("UPDATE academic_lab_courses SET lab_name='Metallurgy',evaluator_profile=NULL WHERE session_year=2096 AND branch='CIVIL'");
        assertThatThrownBy(() -> queue(null, week)).hasMessageContaining("Evaluator v0.4 has no profile for Metallurgy");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_jobs j JOIN users u ON u.id=j.owner_id WHERE u.email LIKE 'zero.%'", Integer.class)).isZero();
    }

    // ---- OCR text ----

    @Test
    void theTextOfARecordIsStoredOnceAndOnlyForExactlyThisFileAndSetting() throws Exception {
        queue(null, week, IDS.get(0));
        var claim = jobs.claim();
        var asked = new LinkedHashMap<String, Object>(Map.of("workId", week, "studentId", IDS.get(0), "contentSha", SHA, "configSha", SETTINGS));
        assertThat(ask(claim, "find-record", asked, 200).path("pages")).isEmpty();
        var read = new LinkedHashMap<>(asked);
        read.putAll(Map.of("settings", "{}", "model", "PaddleOCR-VL-1.6", "pages", List.of(Map.of("page", 1, "state", "OK", "text", "if a => b:\n    prnt(a)", "meta", "{\"n\":1}"),
                Map.of("page", 2, "state", "UNREAD", "text", "", "meta", "{}"))));
        ask(claim, "save-record", read, 200);
        // A better second reading fills the page that could not be read, and changes no page that could.
        read.put("pages", List.of(Map.of("page", 1, "state", "OK", "text", "changed", "meta", "{}"), Map.of("page", 2, "state", "OK", "text", "page two", "meta", "{\"n\":2}")));
        ask(claim, "save-record", read, 200);
        var pages = ask(claim, "find-record", asked, 200).path("pages");
        assertThat(pages.findValuesAsText("text")).containsExactly("if a => b:\n    prnt(a)", "page two");
        assertThat(pages.at("/0/meta").asText()).isEqualTo("{\"n\":1}");
        for (var other : List.of(Map.of("contentSha", "c".repeat(64)), Map.of("configSha", "c".repeat(64)))) {
            var different = new LinkedHashMap<>(asked);
            different.putAll(other);
            assertThat(ask(claim, "find-record", different, 200).path("pages")).isEmpty();
        }
        for (var bad : List.of(Map.of("contentSha", "x"), Map.of("studentId", IDS.get(1)), Map.of("workId", next), Map.of("pages", List.of()),
                Map.of("pages", List.of(Map.of("page", 2, "state", "OK", "text", "a", "meta", "{}"))), Map.of("pages", List.of(Map.of("page", 1, "state", "OK", "text", " ", "meta", "{}"))))) {
            var wrong = new LinkedHashMap<>(read);
            wrong.putAll(bad);
            ask(claim, "save-record", wrong, 400);
        }
    }

    // ---- both searches ----

    @Test
    void theNotesOfTheTeacherAreSearchedForEachQuestionAndOnlyInTheWeeksOfTheJob() throws Exception {
        var claim = prepared(week, "N360001");
        ask(claim, "vectors", Map.of("workId", week, "chunks", List.of(chunk("COURSE_MATERIAL", "notes.md", "Course material: notes.md", "A getter reads a private field.", false, .9f, .4f, 0))), 200);
        var answer = ask(claim, "search", Map.of("workId", week, "kind", "COURSE_MATERIAL", "vectors", new float[][]{{1, 0, 0}, {0, 0, 1}}), 200).path("results");
        assertThat(answer.size()).isEqualTo(2);
        // The manual fits the first question better, but only the notes were asked for.
        assertThat(answer.get(0).size()).isEqualTo(1);
        assertThat(answer.get(0).get(0).path("label").asText()).isEqualTo("Course material: notes.md");
        assertThat(answer.get(0).get(0).path("source").asText()).isEqualTo("COURSE_MATERIAL/notes.md#0");
        assertThat(answer.get(1).size()).isZero(); // not similar enough
        for (var wrong : List.of(Map.of("workId", week, "kind", "STUDENT_WORK", "vectors", new float[][]{{1, 0, 0}}), Map.of("workId", week, "kind", "COURSE_MATERIAL", "vectors", new float[][]{}),
                Map.of("workId", week, "kind", "COURSE_MATERIAL", "vectors", new float[][]{{0, 0, 0}}), Map.of("workId", week, "kind", "COURSE_MATERIAL", "vectors", new float[41][3]),
                Map.of("workId", next, "kind", "COURSE_MATERIAL", "vectors", new float[][]{{1, 0, 0}}))) ask(claim, "search", wrong, 400);
        store.off = "off";
        ask(claim, "search", Map.of("workId", week, "kind", "COURSE_MATERIAL", "vectors", new float[][]{{1, 0, 0}}), 400);
    }

    @Test
    void bothSearchesTogetherGiveOneContextWithSources() throws Exception {
        var claim = prepared(week, IDS.get(0));
        var found = ask(claim, "context", question(week, IDS.get(0), new float[]{1, 0, 0}, new float[]{.9f, .1f, 0}), 200);
        assertThat(List.of(found.path("vectorState").asText(), found.path("graphState").asText(), found.path("embeddingModel").asText())).containsExactly("OK", "OK", "test-embedding");
        // The material of the week stands first. The rubric is not similar, so it is no result.
        assertThat(found.path("items").findValuesAsText("ref")).containsExactly("K1", "K2", "G1");
        assertThat(found.at("/items/0/label").asText()).isEqualTo("Lab manual, page 1");
        assertThat(found.at("/items/0/score").asDouble()).isEqualTo(1.0);
        assertThat(found.at("/items/1/thisWeek").asBoolean()).isFalse();
        var path = found.at("/items/2");
        assertThat(path.path("text").asText()).isEqualTo("Week 1 (Week 1) → covers → Classes and objects → supports → CO3 (Class & Object) → judged under → D4 Conceptual understanding; named in the submission: Main.java");
        assertThat(List.of(path.path("status").asText(), path.path("score").asDouble())).containsExactly("INFERRED", .8);
        assertThat(path.path("source").asText()).contains("Found in the material of the week", "Course profile oop_java_lab");
        assertThat(found.path("earlier")).isEmpty();

        finish(claim, row(week, IDS.get(0), "DRAFT", trace()));
        var stored = jdbc.queryForMap("SELECT * FROM lab_evaluation_contexts WHERE job_id=?", claim.id());
        assertThat(stored).containsEntry("vector_state", "OK").containsEntry("vector_count", 2).containsEntry("graph_count", 1).containsEntry("ocr_reused", true)
                .containsEntry("code_files", 1).containsEntry("model", "qwen3.5:9b").containsEntry("state", "DRAFT").containsEntry("config_version", "v0 0.1, kit v2.2, 0123456789");
    }

    @Test
    void materialIsStoredOncePerChangeAndNeverStudentWork() throws Exception {
        var claim = prepared(week, IDS.get(0));
        assertThat(store.rows).hasSize(3);
        assertThat(ask(claim, "prepare", preparation(week, material(false)), 200).path("missing")).isEmpty();
        var changed = new ArrayList<>(material(false));
        changed.set(0, chunk("LAB_MANUAL", "page-1", "Lab manual, page 1", "A new text.", false));
        changed.remove(2);
        assertThat(ask(claim, "prepare", preparation(week, changed), 200).path("missing").toString()).isEqualTo("[0]");
        assertThat(store.rows).extracting(r -> r.chunk().key().sourceType()).doesNotContain("RUBRIC");
        for (var bad : List.of(chunk("STUDENT_RECORD", "x", "x", "x", false, 1), chunk("LAB_MANUAL", "x", "x", " ", false, 1), chunk("LAB_MANUAL", "x", "x", "y".repeat(4001), false, 1),
                chunk("LAB_MANUAL", "x", "x", "x", false, 0, 0), chunk("LAB_MANUAL", "x", "x", "x", false)))
            ask(claim, "vectors", Map.of("workId", week, "chunks", List.of(bad)), 400);
        ask(claim, "vectors", Map.of("workId", week, "chunks", List.of(chunk("RUBRIC", "a", "a", "a", false, 1, 0), chunk("RUBRIC", "b", "b", "b", false, 1))), 400);
        ask(claim, "vectors", Map.of("workId", next, "chunks", material(true)), 400); // not a week of this job
    }

    @Test
    void anotherSubjectAndAnotherWeekAreNotFound() throws Exception {
        var claim = prepared(week, IDS.get(0));
        long course = jdbc.queryForObject("SELECT course_id FROM academic_labs WHERE id=?", Long.class, lab);
        var text = new KnowledgeStore.Chunk(new KnowledgeStore.Key("LAB_MANUAL", "s", 0), "Secret", "secret", "s", new float[]{1, 0, 0});
        for (var scope : List.of(new KnowledgeStore.Scope("RGUKT", course + 1, 1, 0), new KnowledgeStore.Scope("RGUKT", course, 2, 0), new KnowledgeStore.Scope("OTHER", course, 1, 0),
                new KnowledgeStore.Scope("RGUKT", course, 1, next))) store.save(scope, "test-embedding", List.of(text));
        assertThat(ask(claim, "context", question(week, IDS.get(0), new float[]{1, 0, 0}), 200).toString()).contains("private field").doesNotContain("ecret");
    }

    @Test
    void everyWayToFailHasItsOwnNameAndNoneLooksLikeAResult() throws Exception {
        var claim = prepared(week, IDS.get(0));
        var far = question(week, IDS.get(0), new float[]{0, 1, 0}, new float[]{0, 1, 0});
        store.rows.removeIf(r -> r.chunk().key().sourceType().equals("COURSE_PROFILE"));
        assertThat(ask(claim, "context", far, 200).path("vectorState").asText()).isEqualTo("EMPTY");
        assertThat(ask(claim, "context", question(week, IDS.get(0)), 200).path("vectorState").asText()).isEqualTo("EMBEDDING_FAILED");
        store.broken = true;
        var broken = ask(claim, "context", far, 200);
        assertThat(List.of(broken.path("vectorState").asText(), broken.path("graphState").asText())).containsExactly("FAILED", "OK");
        assertThat(broken.toString()).doesNotContain("secret");
        assertThat(ask(claim, "prepare", preparation(week, material(false)), 200).path("vector").asText()).isEqualTo("FAILED");
        store.broken = false;
        store.off = "Not set up here.";
        var off = ask(claim, "context", far, 200);
        assertThat(List.of(off.path("vectorState").asText(), off.path("vectorReason").asText())).containsExactly("NOT_CONFIGURED", "Not set up here.");
        assertThat(off.path("items").findValuesAsText("kind")).containsOnly("RELATION");
        assertThat(ask(claim, "prepare", preparation(week, material(false)), 200).path("vector").asText()).isEqualTo("NOT_CONFIGURED");
        ask(claim, "vectors", Map.of("workId", week, "chunks", material(true)), 400);
        jdbc.update("DELETE FROM knowledge_links WHERE work_id=?", week);
        assertThat(ask(claim, "context", far, 200).path("graphState").asText()).isEqualTo("EMPTY");
        // The workstation that could not ask at all leaves a row that says so.
        jdbc.update("DELETE FROM lab_evaluation_contexts WHERE job_id=?", claim.id());
        finish(claim, row(week, IDS.get(0), "DRAFT", trace()));
        assertThat(jdbc.queryForMap("SELECT vector_state,graph_state FROM lab_evaluation_contexts WHERE job_id=?", claim.id())).containsEntry("vector_state", "NOT_ASKED").containsEntry("graph_state", "NOT_ASKED");
    }

    /** The file is written by the tests of the workstation, so both sides are tested with the same questions. */
    @Test
    void theQuestionsOfTheWorkstationAreUnderstood() throws Exception {
        String text = java.nio.file.Files.readString(java.nio.file.Path.of("../lab-evaluator/tests/v0_questions.json"));
        var questions = json.readTree(text.replaceAll("\"workId\": \\d+", "\"workId\": " + week).replaceAll("DEMO\\d+", IDS.get(0)));
        queue(null, week, IDS.get(0));
        var claim = jobs.claim();
        assertThat(ask(claim, "find-record", questions.path("find-record"), 200).path("pages")).isEmpty();
        ask(claim, "save-record", questions.path("save-record"), 200);
        var stored = ask(claim, "find-record", questions.path("find-record"), 200).path("pages");
        assertThat(stored).isEqualTo(questions.path("save-record").path("pages"));
        var prepared = ask(claim, "prepare", questions.path("prepare"), 200);
        assertThat(List.of(prepared.path("graph").asText(), prepared.path("vector").asText(), prepared.path("model").asText())).containsExactly("OK", "OK", "test-embedding");
        assertThat(prepared.path("missing")).hasSameSizeAs(questions.path("prepare").path("chunks"));
        ask(claim, "vectors", questions.path("vectors"), 200);
        assertThat(ask(claim, "prepare", questions.path("prepare"), 200).path("missing")).isEmpty();
        var found = ask(claim, "context", questions.path("context"), 200);
        assertThat(List.of(found.path("vectorState").asText(), found.path("graphState").asText())).containsExactly("OK", "OK");
        assertThat(found.path("items").findValuesAsText("ref")).contains("K1", "G1");
        for (var item : found.path("items")) assertThat(item.fieldNames()).toIterable().contains("ref", "kind", "text", "label", "status", "score", "thisWeek", "source");
    }

    // ---- the graph ----

    @Test
    void anAdministratorConfirmsOrRefusesWhatAProgramFoundAndThatStays() throws Exception {
        var claim = prepared(week, IDS.get(0));
        long link = ask(claim, "context", question(week, IDS.get(0)), 200).at("/items/0/linkId").asLong();
        String url = "/api/academics/ai-evaluations/relationships/" + link;
        for (User other : List.of(teacher, students.getFirst())) mvc.perform(post(url).with(user(new CustomUserDetails(other))).contentType("application/json").content("{\"status\":\"VERIFIED\"}")).andExpect(status().isForbidden());
        mvc.perform(post(url).with(user(new CustomUserDetails(admin))).contentType("application/json").content("{\"status\":\"SURE\"}")).andExpect(status().isBadRequest());
        mvc.perform(post(url).with(user(new CustomUserDetails(admin))).contentType("application/json").content("{\"status\":\"VERIFIED\"}")).andExpect(status().isNoContent());
        ask(claim, "prepare", preparation(week, List.of()), 200); // found again by the program
        var confirmed = ask(claim, "context", question(week, IDS.get(0)), 200).at("/items/0");
        assertThat(List.of(confirmed.path("status").asText(), confirmed.path("linkId").isNull())).containsExactly("VERIFIED", true);
        mvc.perform(post(url).with(user(new CustomUserDetails(admin))).contentType("application/json").content("{\"status\":\"REJECTED\"}")).andExpect(status().isNoContent());
        ask(claim, "prepare", preparation(week, List.of()), 200);
        assertThat(ask(claim, "context", question(week, IDS.get(0)), 200).path("graphState").asText()).isEqualTo("EMPTY");
        mvc.perform(post("/api/academics/ai-evaluations/relationships/99999999").with(user(new CustomUserDetails(admin))).contentType("application/json").content("{\"status\":\"VERIFIED\"}")).andExpect(status().isNotFound());
    }

    @Test
    void onlyTheStudentsOwnEarlierFeedbackIsShownAndNeverAMark() throws Exception {
        for (var s : List.of(List.of(IDS.get(0), "Explain your loops, " + IDS.get(0) + ".", "9.5"), List.of(IDS.get(1), "A private note about someone else.", "3.5")))
            jdbc.update("UPDATE academic_handins SET feedback=?,marks=?,reviewed_ms=1,submitted_ms=1 WHERE work_id=? AND student_id=?", s.get(1), s.get(2), week, s.get(0));
        var claim = prepared(next, IDS.get(0));
        var found = ask(claim, "context", question(next, IDS.get(0), new float[]{1, 0, 0}), 200);
        assertThat(found.path("earlier")).hasSize(1);
        assertThat(found.at("/earlier/0/feedback").asText()).isEqualTo("Explain your loops, the student.");
        assertThat(found.toString()).doesNotContain("9.5", "3.5", "private note", IDS.get(0), IDS.get(1));
        // Another student of the class is not part of this job.
        ask(claim, "context", question(next, IDS.get(1)), 400);
        ask(claim, "context", question(week, IDS.get(0)), 400);
    }

    // ---- who may see it ----

    @Test
    void theContextIsForTheLabsTeachersAndAdministratorsOnly() throws Exception {
        var claim = prepared(week, IDS.get(0));
        ask(claim, "context", question(week, IDS.get(0), new float[]{1, 0, 0}), 200);
        finish(claim, row(week, IDS.get(0), "DRAFT", trace()));
        String url = "/api/academics/weeks/" + week + "/ai-drafts/context?studentId=" + IDS.get(0) + "&jobId=" + claim.id();
        for (User allowed : List.of(teacher, admin)) mvc.perform(get(url).with(user(new CustomUserDetails(allowed))).header("Authorization", "Bearer x")).andExpect(status().isOk())
                .andExpect(jsonPath("$.vectorState").value("OK")).andExpect(jsonPath("$.retrieval.items[0].ref").value("K1")).andExpect(jsonPath("$.trace.code[0].name").value("Main.java"));
        mvc.perform(get(url).with(user(new CustomUserDetails(stranger))).header("Authorization", "Bearer x")).andExpect(status().is4xxClientError());
        for (User student : students) mvc.perform(get(url).with(user(new CustomUserDetails(student))).header("Authorization", "Bearer x")).andExpect(status().isForbidden());
        mvc.perform(get(url.replace(claim.id(), "none")).with(user(new CustomUserDetails(admin))).header("Authorization", "Bearer x")).andExpect(status().isNotFound());
        // The worker questions need the token and the lease.
        String ask = WORKER + claim.id() + "/v0/context";
        mvc.perform(post(ask).with(user(new CustomUserDetails(admin))).header("X-Job-Lease", claim.lease()).contentType("application/json").content("{}")).andExpect(status().is4xxClientError());
        ask(claim, "context", question(week, IDS.get(0)), 409); // the job is finished
    }
}
