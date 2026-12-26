package com.selva.authportal;

import com.jayway.jsonpath.JsonPath;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.security.UserCacheService;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.StorageService;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Who may see, replace and delete old-style submissions, over HTTP with a real database and files. */
@SpringBootTest
class SubmissionAccessTest {

    private static final int SESSION = AcademicScope.currentSessionYear();
    private static final int SEMESTER = AcademicScope.currentSemester();
    private static final AcademicScope SCOPE = new AcademicScope(SESSION, SEMESTER, "MME");

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository users;
    @Autowired private JwtService jwt;
    @Autowired private UserCacheService userCache;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private StorageService storage;

    private MockMvc mvc;
    private LabFixture fixture;
    private User teacherA;
    private User teacherB;
    private User unassigned;
    private User admin;
    private User asha;
    private User bala;
    private long courseA;
    private long courseB;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        clean();
        fixture = new LabFixture(works, academicAdmin, users, named);
        teacherA = fixture.user("Teacher A", "access.a@example.test", Role.TEACHER);
        teacherB = fixture.user("Teacher B", "access.b@example.test", Role.TEACHER);
        unassigned = fixture.user("Teacher C", "access.c@example.test", Role.TEACHER);
        admin = fixture.user("Admin", "access.admin@example.test", Role.ADMIN);
        asha = fixture.student("N280001", SCOPE, "E2", "1");
        bala = fixture.student("N280002", SCOPE, "E2", "2");
        long one = fixture.section(SCOPE, "E2", "1");
        long two = fixture.section(SCOPE, "E2", "2");
        courseA = fixture.course(SCOPE, "ACCESS A");
        courseB = fixture.course(SCOPE, "ACCESS B");
        fixture.lab(SCOPE, courseA, one, teacherA);
        fixture.lab(SCOPE, courseB, one, teacherB);
        fixture.lab(SCOPE, courseB, two, teacherB);
    }

    @AfterEach
    void clean() {
        userCache.clear();
        for (String sql : List.of(
                "DELETE FROM student_evaluations WHERE student_id LIKE 'N28000%'",
                "DELETE FROM teacher_feedbacks WHERE student_id LIKE 'N28000%'",
                "DELETE FROM submissions WHERE student_id LIKE 'N28000%'",
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='MME'",
                "DELETE FROM academic_lab_courses WHERE lab_name LIKE 'ACCESS%'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N28000%'",
                "DELETE FROM academic_sections WHERE branch='MME'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N28000%'",
                "DELETE FROM users WHERE email LIKE 'access.%' OR email LIKE 'n28000%'")) {
            jdbc.update(sql);
        }
    }

    @Test
    void teachersReachOnlyTheirOwnClassesAndSubjectsEverywhere() throws Exception {
        long ashaA = id(upload(asha, "N280001", 1, courseA, "a.c"));
        long ashaB = id(upload(asha, "N280001", 1, courseB, "b.c"));
        long ashaNone = id(upload(asha, "N280001", 1, null, "none.c"));
        long balaB = id(upload(bala, "N280002", 1, courseB, "bala.c"));

        assertThat(listed(teacherA)).containsExactlyInAnyOrder(ashaA, ashaNone);
        assertThat(listed(teacherB)).containsExactlyInAnyOrder(ashaB, ashaNone, balaB);
        assertThat(listed(unassigned)).isEmpty();
        assertThat(listed(admin)).contains(ashaA, ashaB, ashaNone, balaB);

        assertThat(paged(teacherA)).containsExactlyInAnyOrder(ashaA, ashaNone);
        assertThat(paged(unassigned)).isEmpty();
        assertThat(paged(admin)).contains(ashaA, ashaB, ashaNone, balaB);

        assertThat(zip(teacherA)).anyMatch(n -> n.endsWith("a.c")).noneMatch(n -> n.endsWith("bala.c") || n.endsWith("/b.c"));
        assertThat(zip(unassigned)).containsExactly("README.txt");

        for (long id : new long[]{ashaB, balaB}) {
            call(teacherA, get("/api/submissions/" + id + "/files/" + file(id))).andExpect(status().isForbidden());
        }
        for (long id : new long[]{ashaA, balaB}) {
            call(unassigned, get("/api/submissions/" + id + "/files/" + file(id))).andExpect(status().isForbidden());
        }
        assertThat(body(call(teacherA, get("/api/submissions/" + ashaA + "/files/" + file(ashaA))).andReturn())).contains("a.c");
        call(teacherA, get("/api/submissions/teacher").param("courseId", "" + courseB)).andExpect(status().isForbidden());
        call(teacherA, get("/api/submissions/teacher/download-zip").param("week", "1").param("courseId", "" + courseB))
                .andExpect(status().isForbidden());
        call(teacherA, delete("/api/submissions/" + ashaA)).andExpect(status().isForbidden());

        // Records from before terms were stored are placed by their date; another year's class gives no access.
        jdbc.update("UPDATE submissions SET session_year=NULL, semester=NULL WHERE id=?", ashaNone);
        assertThat(listed(teacherA)).contains(ashaNone);
        jdbc.update("UPDATE submissions SET created_at = created_at - INTERVAL 1 YEAR WHERE id=?", ashaNone);
        assertThat(listed(teacherA)).doesNotContain(ashaNone);

        // Losing the assignment ends access at once.
        jdbc.update("DELETE FROM academic_lab_faculty WHERE faculty_id=?", teacherA.getId());
        assertThat(listed(teacherA)).isEmpty();
    }

    @Test
    void evaluationEndpointsFollowTheSameRulesInBothSemesters() throws Exception {
        for (int semester : new int[]{1, 2}) {
            jdbc.update("INSERT INTO student_evaluations(student_id,week,week_number,semester,session_year,provider,final_score) VALUES ('N280001','Week 1',1,?,?,'gemini','7 / 10')", semester, SESSION);
            String term = "&semester=" + semester + "&sessionYear=" + SESSION;
            int own = semester == SEMESTER ? 200 : 403;
            call(teacherA, get("/api/teacher/evaluations/report?studentId=N280001&week=1" + term)).andExpect(status().is(own));
            call(unassigned, get("/api/teacher/evaluations/report?studentId=N280001&week=1" + term)).andExpect(status().isForbidden());
            call(unassigned, get("/api/teacher/evaluations/pdf?studentId=N280001&week=1" + term)).andExpect(status().isForbidden());
            call(unassigned, delete("/api/teacher/evaluations/report?studentId=N280001&week=1" + term)).andExpect(status().isForbidden());
            call(unassigned, get("/api/teacher/evaluations/grid?semester=" + semester + "&sessionYear=" + SESSION))
                    .andExpect(jsonPath("$.rows.length()").value(0));
        }
        call(unassigned, delete("/api/teacher/evaluations/report?studentId=N280001")).andExpect(status().isForbidden());
        call(asha, get("/api/teacher/evaluations/grid")).andExpect(status().isForbidden());
        assertThat(count("student_evaluations")).isEqualTo(2);
    }

    @Test
    void studentsSubmitOnlyForThemselvesAndConsentIsNeverAssumed() throws Exception {
        upload(asha, "N280002", 1, null, "x.c").andExpect(status().isForbidden());
        assertThat(count("submissions")).isZero();
        upload(asha, "n280001", 1, null, "x.c").andExpect(status().isCreated()).andExpect(jsonPath("$.trainingConsent").value(false));

        // An administrator's upload belongs to the student, not to the administrator.
        upload(admin, "N280002", 1, null, "x.c").andExpect(status().isCreated()).andExpect(jsonPath("$.userId").value(bala.getId()));
        upload(admin, "N289999", 1, null, "x.c").andExpect(status().isBadRequest());
    }

    /** Issue 141: the submission and its audit record are stored together or not at all. */
    @Test
    void aSubmissionWhoseAuditRecordCannotBeStoredIsNotStoredEither() throws Exception {
        long first = id(upload(asha, "N280001", 3, null, "kept.c"));
        String keptKey = key(first);
        java.util.Set<String> written = java.util.concurrent.ConcurrentHashMap.newKeySet();
        org.mockito.Mockito.doAnswer(call -> {
            written.add(call.getArgument(1));
            return call.callRealMethod();
        }).when(storage).storeFile(any(), any(String.class), any(), anyLong());
        jdbc.execute("CREATE TRIGGER audit_down BEFORE INSERT ON audit_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit storage is down'");
        try {
            upload(asha, "N280001", 4, null, "new.c").andExpect(status().is5xxServerError());
            upload(asha, "N280001", 3, null, "replacement.c").andExpect(status().is5xxServerError());
        } finally {
            jdbc.execute("DROP TRIGGER audit_down");
        }
        // Nothing of the failed uploads is left, and the earlier submission is untouched.
        assertThat(written).hasSize(2).allMatch(stored -> !storage.fileExists(stored));
        assertThat(jdbc.queryForList("SELECT id FROM submissions WHERE student_id='N280001'", Long.class)).containsExactly(first);
        assertThat(jdbc.queryForObject("SELECT version FROM submissions WHERE id=?", Integer.class, first)).isEqualTo(1);
        assertThat(key(first)).isEqualTo(keptKey);
        assertThat(storage.fileExists(keptKey)).isTrue();
        // The same upload works once the records can be stored again, with exactly one record.
        long second = id(upload(asha, "N280001", 4, null, "new.c").andExpect(status().is2xxSuccessful()));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE target_type='SUBMISSION' AND target_id=?", Integer.class, "" + second)).isEqualTo(1);
    }

    @Test
    void resubmissionKeepsOldFilesUntilTheNewOnesAreSafe() throws Exception {
        long none = id(upload(asha, "N280001", 2, null, "old.c"));
        long neighbour = id(upload(asha, "N280001", 2, courseA, "neighbour.c"));
        String oldKey = key(none);

        doThrow(new IOException("down")).when(storage).storeFile(any(), contains("second.c"), any(), anyLong());
        MockMultipartHttpServletRequestBuilder broken = form("N280001", 2, null);
        broken.file(code("first.c")).file(code("second.c"));
        call(asha, broken).andExpect(status().isServiceUnavailable());
        assertThat(key(none)).isEqualTo(oldKey);
        assertThat(storage.fileExists(oldKey)).isTrue();

        upload(asha, "N280001", 2, null, "new.c").andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2)).andExpect(jsonPath("$.files.length()").value(1))
                .andExpect(jsonPath("$.id").value(none));
        assertThat(storage.fileExists(key(none))).isTrue();
        assertThat(storage.fileExists(oldKey)).isFalse();
        assertThat(storage.fileExists(key(neighbour))).isTrue();

        // A file still used by another record is not removed.
        jdbc.update("UPDATE submission_files SET storage_key=? WHERE submission_id=?", key(none), neighbour);
        call(asha, delete("/api/submissions/" + none)).andExpect(status().isOk());
        assertThat(storage.fileExists(key(neighbour))).isTrue();
    }

    @Test
    void anotherTermNeverReplacesOlderWork() throws Exception {
        long before = id(upload(asha, "N280001", 3, null, "last-year.c"));
        jdbc.update("UPDATE submissions SET session_year=NULL, semester=NULL, created_at=created_at - INTERVAL 1 YEAR WHERE id=?", before);
        long now = id(upload(asha, "N280001", 3, null, "this-year.c").andExpect(status().isCreated()));
        assertThat(now).isNotEqualTo(before);
        assertThat(storage.fileExists(key(before))).isTrue();
        assertThat(id(upload(asha, "N280001", 3, null, "again.c").andExpect(status().isOk()))).isEqualTo(now);
    }

    @Test
    void evaluatedWorkCannotBeReplacedOrDeletedByAnyone() throws Exception {
        long id = id(upload(asha, "N280001", 4, courseA, "a.c"));
        long other = id(upload(asha, "N280001", 4, courseB, "b.c"));
        jdbc.update("INSERT INTO teacher_feedbacks(student_id,week,semester,session_year,course_id,reviewed) VALUES ('N280001','Week 4',?,?,?,TRUE)",
                SEMESTER, SESSION, courseA);
        upload(asha, "N280001", 4, courseA, "changed.c").andExpect(status().isConflict());
        call(asha, delete("/api/submissions/" + id)).andExpect(status().isConflict());
        call(admin, delete("/api/admin/submissions/" + id)).andExpect(status().isConflict());
        assertThat(storage.fileExists(key(id))).isTrue();
        call(admin, delete("/api/admin/submissions/" + other)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='SUBMISSION_DELETED' AND target_id=?", Integer.class, "" + other)).isEqualTo(1);

        jdbc.update("UPDATE teacher_feedbacks SET reviewed=FALSE WHERE student_id='N280001'");
        call(asha, delete("/api/submissions/" + id)).andExpect(status().isOk());
    }

    // --- helpers --------------------------------------------------------------------------------

    private ResultActions call(User user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateToken(user)));
    }

    private ResultActions call(User user, MockMultipartHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateToken(user)));
    }

    private MockMultipartHttpServletRequestBuilder form(String studentId, int week, Long course) {
        MockMultipartHttpServletRequestBuilder form = multipart("/api/submissions");
        form.param("studentId", studentId).param("week", "" + week).param("year", "E2").param("section", "1");
        if (course != null) form.param("courseId", "" + course);
        return form;
    }

    private static MockMultipartFile code(String name) {
        return new MockMultipartFile("files", name, "text/plain", ("// " + name).getBytes());
    }

    private ResultActions upload(User user, String studentId, int week, Long course, String name) throws Exception {
        return call(user, form(studentId, week, course).file(code(name)));
    }

    private static long id(ResultActions result) throws Exception {
        return ((Number) JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    @Test
    void theFeedbackListGivesTheVersionThatProtectsNewerFeedback() throws Exception {
        upload(asha, "N280001", 1, courseA, "a.c").andExpect(status().is2xxSuccessful());
        String opened = version();
        assertThat(save("first", opened).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(save("from an old page", opened).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(version()).isNotEqualTo(opened);
        assertThat(save("second", version()).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT feedback_text FROM teacher_feedbacks WHERE student_id='N280001'", String.class)).containsExactly("second");
    }

    private String version() throws Exception {
        return JsonPath.read(call(teacherA, get("/api/teacher/submissions-page").param("search", "N280001")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.content[0].feedbackVersion");
    }

    private ResultActions save(String text, String version) throws Exception {
        return call(teacherA, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/teacher/evaluations/feedback")
                .contentType("application/json").content("{\"studentId\":\"N280001\",\"week\":\"Week 1\",\"semester\":" + SEMESTER + ",\"sessionYear\":" + SESSION
                        + ",\"courseId\":" + courseA + ",\"reviewed\":false,\"feedbackText\":\"" + text + "\",\"version\":\"" + version + "\"}"));
    }

    private List<Long> listed(User user) throws Exception {
        return ids(call(user, get("/api/submissions/teacher").param("studentId", "N28000")), "$[*].id");
    }

    private List<Long> paged(User user) throws Exception {
        return ids(call(user, get("/api/teacher/submissions-page").param("search", "N28000")), "$.content[*].id");
    }

    private static List<Long> ids(ResultActions result, String path) throws Exception {
        List<Number> found = JsonPath.read(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), path);
        return found.stream().map(Number::longValue).toList();
    }

    private String body(MvcResult result) throws Exception {
        return new String(bytes(result));
    }

    private byte[] bytes(MvcResult result) throws Exception {
        if (result.getRequest().isAsyncStarted()) result = mvc.perform(asyncDispatch(result)).andReturn();
        return result.getResponse().getContentAsByteArray();
    }

    private List<String> zip(User user) throws Exception {
        byte[] bytes = bytes(call(user, get("/api/submissions/teacher/download-zip").param("week", "1")).andExpect(status().isOk()).andReturn());
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) names.add(entry.getName());
        }
        return names;
    }

    private long file(long submission) {
        return jdbc.queryForObject("SELECT MIN(id) FROM submission_files WHERE submission_id=?", Long.class, submission);
    }

    private String key(long submission) {
        return jdbc.queryForObject("SELECT storage_key FROM submission_files WHERE submission_id=?", String.class, submission);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE student_id LIKE 'N28000%'", Integer.class);
    }
}
