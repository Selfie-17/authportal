package com.selva.authportal;

import com.jayway.jsonpath.JsonPath;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.StorageUnavailableException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.security.UserCacheService;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.AcademicWorkService.ReviewInput;
import com.selva.authportal.service.AcademicWorkService.SubmissionsOverviewFilter;
import com.selva.authportal.service.AcademicWorkService.WorkInput;
import com.selva.authportal.service.StorageCleanup;
import com.selva.authportal.service.StorageService;
import com.selva.authportal.testsupport.LabFixture;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/** Lab weeks, hand-ins, reviews and downloads against a real database, real files and a real local server. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LabWorkFlowTest {

    private static final AcademicScope SCOPE = new AcademicScope(AcademicScope.currentSessionYear(),
            AcademicScope.currentSemester(), "CIVIL");

    @LocalServerPort private int port;
    @Autowired private UserRepository users;
    @Autowired private JwtService jwt;
    @Autowired private UserCacheService userCache;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private StorageCleanup cleanup;
    @Autowired private com.selva.authportal.service.LabEvaluationService evaluations;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    @MockitoSpyBean private StorageService storage;

    private LabFixture fixture;
    private User teacher;
    private User admin;
    private User asha;
    private User bala;
    private long lab;
    private long otherLab;

    @BeforeEach
    void setUp() {
        clean();
        fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Lab Teacher", "labflow.t@example.test", Role.TEACHER);
        admin = fixture.user("Lab Admin", "labflow.admin@example.test", Role.ADMIN);
        asha = fixture.student("N310001", SCOPE, "E2", "1");
        bala = fixture.student("N310002", SCOPE, "E2", "1");
        fixture.student("N310003", SCOPE, "E2", "2");
        long course = fixture.course(SCOPE, "LABFLOW");
        lab = fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "1"), teacher);
        otherLab = fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "2"), teacher);
        works.lab(teacher, lab);
        works.lab(teacher, otherLab);
    }

    @AfterEach
    void clean() {
        reset(storage);
        userCache.clear();
        String works = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'";
        for (String sql : List.of(
                "DELETE FROM storage_cleanup",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + works.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + works.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + works.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE FROM academic_lab_courses WHERE lab_name='LABFLOW'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N31000%'",
                "DELETE FROM academic_sections WHERE branch='CIVIL'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N31000%'",
                "DELETE FROM users WHERE email LIKE 'labflow.%' OR email LIKE 'n31000%'")) {
            jdbc.update(sql);
        }
    }

    private long handIn(User student, long week, String name) throws IOException {
        return works.submit(student, week, List.of(LabFixture.code(name), LabFixture.pdf("report.pdf")));
    }

    private static SubmissionsOverviewFilter filter(long week, String status) {
        return new SubmissionsOverviewFilter(null, null, null, null, null, null, null, week, null, status, null, 0, 50);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rows(User actor, long week, String status) {
        return (List<Map<String, Object>>) works.submissionsStudents(actor, filter(week, status)).get("rows");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> overview(long week) {
        return ((List<Map<String, Object>>) works.submissionsOverview(teacher, filter(week, null)).get("rows")).getFirst();
    }

    private HttpResponse<byte[]> download(User user, String path) throws Exception {
        String token = jwt.generateToken(user, true);
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static Map<String, String> unzip(byte[] bytes) throws IOException {
        var out = new LinkedHashMap<String, String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) out.put(e.getName(), new String(zip.readAllBytes()));
        }
        return out;
    }

    @Test
    void unpublishingKeepsHandedInWorkVisible() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        handIn(asha, week, "a.c");
        assertThat(rows(teacher, week, null)).hasSize(2);
        works.unpublishWeek(teacher, lab, week);

        for (User staff : List.of(teacher, admin)) {
            assertThat(rows(staff, week, null)).singleElement()
                    .satisfies(r -> assertThat(r).containsEntry("studentId", "N310001").containsEntry("published", false));
        }
        assertThat(overview(week)).containsEntry("submittedCount", 1).containsEntry("pendingCount", 0);
        assertThat((List<?>) works.tracker(teacher, week).get("students")).hasSize(1);
        assertThat(works.history(asha, week, null)).hasSize(1);
        assertThatThrownBy(() -> works.history(bala, week, null)).hasMessageContaining("unavailable");
        assertThatThrownBy(() -> handIn(asha, week, "b.c")).hasMessageContaining("unavailable");
    }

    @Test
    void reviewKeepsTimingRecordsTheReviewerAndDetectsConflicts() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        jdbc.update("UPDATE academic_work SET deadline_ms=1 WHERE id=?", week);
        long late = handIn(asha, week, "a.c");
        jdbc.update("UPDATE academic_work SET deadline_ms=NULL WHERE id=?", week);
        long onTime = handIn(bala, week, "b.c");

        works.review(teacher, late, new ReviewInput("Good", new BigDecimal("80"), 0));
        works.review(teacher, onTime, new ReviewInput("Read it", null, 0));
        assertThatThrownBy(() -> works.review(teacher, late, new ReviewInput("Mine", new BigDecimal("10"), 0)))
                .isInstanceOf(ConflictException.class);

        assertThat(rows(teacher, week, "LATE")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("submissionStatus", "LATE").containsEntry("reviewStatus", "Graded"));
        assertThat(rows(teacher, week, "ON_TIME")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("submissionStatus", "SUBMITTED").containsEntry("reviewStatus", "Reviewed"));
        assertThat(rows(teacher, week, "REVIEWED")).hasSize(2);
        assertThat(works.history(teacher, week, "N310001").getFirst())
                .containsEntry("reviewedBy", "Lab Teacher").containsEntry("version", 1).containsEntry("marks", new BigDecimal("80.00"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='LAB_REVIEW_SAVED' AND target_id=?",
                Integer.class, "" + late)).isEqualTo(1);
    }

    @Test
    void transferredStudentsLeaveTheOldClassButKeepTheirWork() throws Exception {
        long done = fixture.publishedWeek(teacher, lab, 1);
        long open = fixture.publishedWeek(teacher, lab, 2);
        handIn(asha, done, "a.c");
        jdbc.update("UPDATE academic_enrollments SET section_id=? WHERE student_id='N310001'", fixture.section(SCOPE, "E2", "2"));

        assertThat(rows(teacher, open, null)).extracting(r -> r.get("studentId")).containsExactly("N310002");
        assertThat(overview(open)).containsEntry("enrolledCount", 1);
        assertThat(rows(teacher, done, null)).extracting(r -> r.get("studentId")).contains("N310001");
        assertThat(works.studentWorks(asha, lab)).extracting(r -> r.get("id")).containsExactly(done);
        assertThatThrownBy(() -> handIn(asha, open, "b.c")).hasMessageContaining("unavailable");
    }

    @Test
    void copyingBringsTheMaterialsAndNeverOverwritesUsedWeeks() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 3);
        long copy = works.copy(teacher, week, otherLab);
        assertThat(copy).isEqualTo(fixture.week(otherLab, 3));
        assertThat(works.listResources(teacher, copy)).hasSize(1);
        assertThatThrownBy(() -> works.copy(teacher, week, otherLab)).isInstanceOf(ConflictException.class);

        // Both weeks use one stored file; removing the first use leaves the other one working.
        String key = jdbc.queryForObject("SELECT storage_key FROM academic_work_resources WHERE work_id=?", String.class, copy);
        works.deleteWeek(teacher, lab, week);
        assertThat(storage.fileExists(key)).isTrue();
        works.deleteWeek(teacher, otherLab, copy);
        assertThat(storage.fileExists(key)).isFalse();
    }

    @Test
    void savingAWeekFollowsTheSameRulesAsPublishing() {
        long week = fixture.week(lab, 4);
        assertThatThrownBy(() -> works.save(teacher, lab, week, new WorkInput(4, "T", "", true, true, true, null, 0, true), null))
                .hasMessageContaining("at least one lab material");
        assertThatThrownBy(() -> works.save(teacher, lab, week, new WorkInput(13, "T", "", true, true, true, null, 0, false), null))
                .hasMessageContaining("1 to 12");
    }

    @Test
    void replacingAMaterialKeepsTheOriginalUntilTheNewOneIsSafe() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        long resource = ((Number) works.listResources(teacher, week).getFirst().get("id")).longValue();
        String oldKey = jdbc.queryForObject("SELECT storage_key FROM academic_work_resources WHERE id=?", String.class, resource);

        doThrow(new StorageUnavailableException("down", null)).when(storage).storeFile(any(), anyString(), any(), anyLong());
        assertThatThrownBy(() -> works.replaceResource(teacher, resource, LabFixture.pdf("new.pdf"))).isInstanceOf(StorageUnavailableException.class);
        assertThat(works.listResources(teacher, week)).singleElement().satisfies(r -> assertThat(r).containsEntry("originalFilename", "Week_1_Manual.pdf"));
        assertThat(storage.fileExists(oldKey)).isTrue();

        reset(storage);
        assertThat(works.replaceResource(teacher, resource, LabFixture.pdf("new.pdf"))).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("originalFilename", "new.pdf"));
        assertThat(storage.fileExists(oldKey)).isFalse();
    }

    @Test
    void uploadsHoldNoDatabaseConnectionAndFailedOnesLeaveNoFiles() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        var busy = new ArrayList<Integer>();
        var keys = new ArrayList<String>();
        doAnswer(call -> {
            busy.add(pool.getActiveConnections());
            keys.add(call.getArgument(1));
            return call.callRealMethod();
        }).when(storage).storeFile(any(), anyString(), any(), anyLong());
        handIn(asha, week, "a.c");
        assertThat(busy).containsExactly(0, 0);

        // Unpublished while the files were travelling: nothing is recorded and the files go again.
        keys.clear();
        doAnswer(call -> {
            keys.add(call.getArgument(1));
            Object result = call.callRealMethod();
            jdbc.update("UPDATE academic_work SET published_ms=NULL WHERE id=?", week);
            return result;
        }).when(storage).storeFile(any(), anyString(), any(), anyLong());
        assertThatThrownBy(() -> handIn(bala, week, "b.c")).hasMessageContaining("unavailable");
        assertThat(keys).hasSize(2).noneMatch(storage::fileExists);
    }

    @Test
    void filesThatCannotBeDeletedAreTriedAgain() throws Exception {
        doThrow(new StorageUnavailableException("down", null)).when(storage).deleteFile("academics/x");
        cleanup.delete(List.of("academics/x"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storage_cleanup", Integer.class)).isEqualTo(1);
        reset(storage);
        jdbc.update("UPDATE storage_cleanup SET next_try_ms=0");
        cleanup.retry();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storage_cleanup", Integer.class)).isZero();
    }

    @Test
    void oneUnreadableFileDoesNotSpoilTheZip() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        handIn(asha, week, "a.c");
        handIn(bala, week, "b.c");
        var keys = jdbc.queryForList("""
                SELECT f.storage_key FROM academic_handin_files f JOIN academic_handins h ON h.id=f.handin_id
                WHERE h.work_id=? ORDER BY h.student_id, f.id""", String.class, week);
        storage.deleteFile(keys.get(0));
        doAnswer(call -> breaksOff()).when(storage).openStream(keys.get(1));

        var response = download(teacher, "/api/academics/weeks/" + week + "/zip");
        var files = unzip(response.body());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(files.keySet()).hasSize(3).anyMatch(n -> n.endsWith("b.c")).contains("MISSING_FILES_NOTICE.txt");
        assertThat(files.get("MISSING_FILES_NOTICE.txt")).contains("2 of 4", "a.c", "report.pdf");
    }

    @Test
    void failedDownloadsAreNeverReportedAsSuccess() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        handIn(asha, week, "a.c");
        var file = jdbc.queryForMap("""
                SELECT f.id, f.storage_key FROM academic_handin_files f JOIN academic_handins h ON h.id=f.handin_id
                WHERE h.work_id=? ORDER BY f.id LIMIT 1""", week);
        String key = (String) file.get("storage_key");
        String path = "/api/academics/files/" + file.get("id");
        assertThat(download(asha, path).statusCode()).isEqualTo(200);

        doThrow(new StorageUnavailableException("timeout", new IOException("Connection reset"))).when(storage).openStream(key);
        var unavailable = download(asha, path);
        assertThat(unavailable.statusCode()).isEqualTo(503);
        assertThat(JsonPath.<String>read(new String(unavailable.body()), "$.code")).isEqualTo("STORAGE_UNAVAILABLE");

        // Breaks after the answer has begun: the browser must see a broken download, not a short file.
        doAnswer(call -> breaksOff()).when(storage).openStream(key);
        assertThatThrownBy(() -> download(asha, path)).isInstanceOf(IOException.class);

        reset(storage);
        storage.deleteFile(key);
        assertThat(download(asha, path).statusCode()).isEqualTo(404);
    }

    private static InputStream breaksOff() {
        return new InputStream() {
            private int sent;

            @Override
            public int read() {
                if (sent++ < 200_000) return 'x';
                throw new StorageUnavailableException("interrupted", new IOException("Connection reset"));
            }
        };
    }

    @Test
    void staffChangesAndRefusalsAreAuditedForAdministratorsOnly() throws Exception {
        long week = fixture.week(lab, 5);
        String path = "/api/academics/faculty/labs/" + lab + "/weeks/" + week + "/publish";
        var refused = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + jwt.generateToken(teacher)).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(refused.statusCode()).isEqualTo(400);

        assertThat(download(teacher, "/api/admin/audit-events").statusCode()).isEqualTo(403);
        String events = new String(download(admin, "/api/admin/audit-events?actorId=" + teacher.getId()).body());
        assertThat(JsonPath.<List<String>>read(events, "$.items[*].action")).contains("PUBLISH_WEEK");
        assertThat(JsonPath.<List<String>>read(events, "$.items[?(@.action=='PUBLISH_WEEK')].outcome")).containsOnly("FAILED");
        assertThat(events).doesNotContain("@example.test");
        assertThat(download(admin, "/health/ready").statusCode()).isEqualTo(200);
    }

    @Test
    void auditRecordsCanBeFoundByDayAndText() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 6);
        jdbc.execute("ALTER TABLE academic_handins AUTO_INCREMENT = 700000001"); // a small number could also occur in other records
        long handin = handIn(asha, week, "a.c");
        String today = java.time.LocalDate.now(AcademicScope.ZONE).toString();
        String path = "/api/admin/audit-events?actorId=&action=LAB_WORK_SUBMITTED&search=" + handin;
        assertThat(count(path + "&from=" + today + "&to=" + today)).isEqualTo(1);
        assertThat(count(path + "&to=" + java.time.LocalDate.parse(today).minusDays(1))).isZero();
        assertThat(count(path + "&from=" + java.time.LocalDate.parse(today).plusDays(1))).isZero();
        assertThat(count("/api/admin/audit-events?search=%25")).isZero(); // a percent sign is text, not a wildcard
        assertThat(count("/api/admin/audit-events?action=LAB_COURSE_ASSIGNED&search=faculty+%5B" + teacher.getId() + "%5D")).isPositive();
        assertThat(download(admin, "/api/admin/audit-events?from=yesterday").statusCode()).isEqualTo(400);
        assertThat(download(admin, "/api/admin/audit-events?from=2026-02-02&to=2026-02-01").statusCode()).isEqualTo(400);
        for (String address : List.of("/api/admin/audit-events?search=x", "/api/admin/audit-events/options")) {
            assertThat(download(teacher, address).statusCode()).isEqualTo(403);
            assertThat(download(asha, address).statusCode()).isEqualTo(403);
        }
        // Filters together, and unknown values.
        String mine = "/api/admin/audit-events?module=SUBMISSIONS&role=SYSTEM&outcome=DONE&action=LAB_WORK_SUBMITTED&search=" + handin;
        assertThat(count(mine)).isEqualTo(1);
        assertThat(count(mine.replace("SYSTEM", "STUDENT"))).isZero(); // submitted without a signed-in person here
        assertThat(count(mine + "&actorId=" + teacher.getId())).isZero();
        assertThat(count(mine.replace("SUBMISSIONS", "MARKS"))).isZero();
        assertThat(count(mine.replace("DONE", "FAILED"))).isZero();
        assertThat(count("/api/admin/audit-events?actor=nobody-has-this-name")).isZero();
        assertThat(download(admin, "/api/admin/audit-events?module=OTHER").statusCode()).isEqualTo(400);
        assertThat(download(admin, "/api/admin/audit-events?size=101").statusCode()).isEqualTo(400);
        assertThat(download(admin, "/api/admin/audit-events?page=-1").statusCode()).isEqualTo(400);
        // The pages follow each other without gaps, and the order can be turned around.
        String first = new String(download(admin, "/api/admin/audit-events?size=2").body());
        String both = new String(download(admin, "/api/admin/audit-events?size=4").body());
        String second = new String(download(admin, "/api/admin/audit-events?size=2&page=1").body());
        List<Integer> joined = new ArrayList<>(JsonPath.<List<Integer>>read(first, "$.items[*].id"));
        joined.addAll(JsonPath.<List<Integer>>read(second, "$.items[*].id"));
        assertThat(joined).isEqualTo(JsonPath.<List<Integer>>read(both, "$.items[*].id"));
        String oldest = new String(download(admin, "/api/admin/audit-events?size=1&oldestFirst=true").body());
        assertThat(JsonPath.<Integer>read(oldest, "$.items[0].id")).isLessThan(joined.getLast());
        assertThat(JsonPath.<List<String>>read(new String(download(admin, "/api/admin/audit-events/options").body()), "$.actions")).contains("LAB_WORK_SUBMITTED");
    }

    private int count(String path) throws Exception {
        var response = download(admin, path);
        assertThat(response.statusCode()).isEqualTo(200);
        return JsonPath.<Integer>read(new String(response.body()), "$.totalItems");
    }

    private void rules(long week, boolean allowLate, Long deadline, List<String> types, Integer files, Integer mb) throws IOException {
        int version = jdbc.queryForObject("SELECT version FROM academic_work WHERE id=?", Integer.class, week);
        works.save(teacher, lab, week, new WorkInput(1, "Week 1", "", true, true, allowLate, deadline, version, false, types, files, mb), null);
    }

    @Test
    void theDeadlineDecidesByTheTimeOfArrival() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        long soon = System.currentTimeMillis() + 60_000;
        rules(week, false, soon, null, null, null);
        long first = handIn(asha, week, "a.c");
        assertThat(works.studentWorks(asha, lab).getFirst()).containsEntry("deadline", soon).containsEntry("late", false);

        // Exactly at the deadline is on time, one millisecond later is not.
        var work = Map.<String, Object>of("deadline", 1_000L, "allowLate", true, "requireCode", false, "requirePdf", false);
        for (var expected : Map.of(999L, false, 1_000L, false, 1_001L, true).entrySet()) {
            assertThat((Object) ReflectionTestUtils.invokeMethod(works, "checkRules", work, List.of(), expected.getKey()))
                    .as("" + expected.getKey()).isEqualTo(expected.getValue());
        }

        // A deadline moved into the past closes the week, but does not turn earlier work into late work.
        rules(week, false, System.currentTimeMillis() - 1, null, null, null);
        assertThatThrownBy(() -> handIn(bala, week, "b.c")).hasMessageContaining("deadline has passed");
        rules(week, true, System.currentTimeMillis() - 1, null, null, null);
        long late = handIn(bala, week, "b.c");
        rules(week, true, null, null, null, null);
        assertThat(jdbc.queryForObject("SELECT late FROM academic_handins WHERE id=?", Boolean.class, first)).isFalse();
        assertThat(jdbc.queryForObject("SELECT late FROM academic_handins WHERE id=?", Boolean.class, late)).isTrue();
        assertThat(overview(week)).containsEntry("lateCount", 1);
    }

    @Test
    void aWeekCanLimitTypesNumberAndSizeOfFiles() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        long before = handIn(asha, week, "early.py");
        rules(week, true, null, List.of("C", ".pdf", ".c"), 2, 1);
        assertThat(works.studentWorks(asha, lab).getFirst()).containsEntry("allowedExtensions", ".c,.pdf")
                .containsEntry("maxFiles", 2).containsEntry("maxFileMb", 1);

        assertThatThrownBy(() -> handIn(asha, week, "a.py")).hasMessageContaining("a.py is not an accepted file type").hasMessageContaining(".c, .pdf");
        assertThatThrownBy(() -> works.submit(asha, week, List.of(LabFixture.code("a.c"), LabFixture.code("b.c"), LabFixture.pdf("r.pdf"))))
                .hasMessageContaining("up to 2 files");
        assertThatThrownBy(() -> works.submit(asha, week, List.of(LabFixture.code("a.c"), LabFixture.code("b.c"))))
                .hasMessageContaining("all required file types");
        var large = new org.springframework.mock.web.MockMultipartFile("files", "big.c", "text/plain", " ".repeat(1024 * 1024 + 1).getBytes());
        assertThatThrownBy(() -> works.submit(asha, week, List.of(large, LabFixture.pdf("r.pdf")))).hasMessageContaining("larger than 1 MB");
        handIn(asha, week, "a.c");

        // Work handed in under earlier rules stays available, and a copied week keeps the rules.
        assertThat(works.history(asha, week, null)).extracting(h -> h.get("id")).contains(before).hasSize(2);
        long copy = works.copy(teacher, week, otherLab);
        assertThat(jdbc.queryForObject("SELECT allowed_extensions FROM academic_work WHERE id=?", String.class, copy)).isEqualTo(".c,.pdf");
    }

    @Test
    void impossibleRulesAndOtherTeachersAreRefused() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        assertThatThrownBy(() -> rules(week, true, null, List.of(".c"), null, null)).hasMessageContaining("every required type");
        assertThatThrownBy(() -> rules(week, true, null, List.of(".exe", ".c", ".pdf"), null, null)).hasMessageContaining(".exe");
        assertThatThrownBy(() -> rules(week, true, null, null, 1, null)).hasMessageContaining("from 2 to 20");
        assertThatThrownBy(() -> rules(week, true, null, null, null, 21)).hasMessageContaining("1 to 20 MB");
        User stranger = fixture.user("Other Teacher", "labflow.other@example.test", Role.TEACHER);
        var input = new WorkInput(1, "Week 1", "", true, true, true, null, 1, false);
        for (User other : List.of(stranger, admin, asha)) {
            assertThatThrownBy(() -> works.save(other, lab, week, input, null)).hasMessageContaining("unavailable");
        }

        // A draft cannot be published after its deadline, but a hidden week can be shown again.
        jdbc.update("UPDATE academic_work SET deadline_ms=1 WHERE id=?", week);
        works.unpublishWeek(teacher, lab, week);
        works.publishWeek(teacher, lab, week, new AcademicWorkService.TitleInput("Week 1", null));
        long draft = fixture.week(lab, 2);
        works.uploadResources(teacher, draft, List.of(LabFixture.pdf("Manual.pdf")), "LAB_MANUAL", null);
        jdbc.update("UPDATE academic_work SET deadline_ms=1 WHERE id=?", draft);
        assertThatThrownBy(() -> works.publishWeek(teacher, lab, draft, new AcademicWorkService.TitleInput("Week 2", null)))
                .hasMessageContaining("deadline after the publish time");
    }

    @Test
    void aCopySavedDuringADeletionKeepsTheSharedFile() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 3);
        String key = jdbc.queryForObject("SELECT storage_key FROM academic_work_resources WHERE work_id=?", String.class, week);
        var other = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT COUNT(*) FROM academic_work", Long.class); // this transaction's view is now fixed
                try {
                    other.submit(() -> works.copy(teacher, week, otherLab)).get();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                works.deleteWeek(teacher, lab, week);
            });
        } finally {
            other.shutdown();
        }
        assertThat(storage.fileExists(key)).isTrue();
    }

    @Test
    void lateArrivalsGetWeeksWithoutDeadlineAndLeaversDisappearFromTotals() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 4);
        jdbc.update("UPDATE academic_work SET deadline_ms=NULL, allow_late=FALSE WHERE id=?", week);
        long left = handIn(asha, week, "a.c");
        assertThat(assigned(week)).isEqualTo(2L);
        // N310003 moves into this class, and N310002, who handed in nothing, leaves it.
        academicAdmin.enrollExisting(SCOPE, new AcademicAdminService.EnrollmentInput("N310003", "E2", "1"));
        academicAdmin.enrollExisting(SCOPE, new AcademicAdminService.EnrollmentInput("N310002", "E2", "2"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM academic_work_audience WHERE work_id=? AND student_id='N310003'", Long.class, week)).isEqualTo(1);
        assertThat(assigned(week)).isEqualTo(2L);
        assertThat(left).isPositive();
    }

    @SuppressWarnings("unchecked")
    private long assigned(long week) {
        return ((List<Map<String, Object>>) academicAdmin.overview(SCOPE, true).get("weeks")).stream()
                .filter(w -> ((Number) w.get("id")).longValue() == week)
                .map(w -> ((Number) w.get("assigned")).longValue()).findFirst().orElseThrow();
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAiDraftNeverDescribesWorkHandedInAfterIt() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 5);
        long first = handIn(asha, week, "a.c");
        String job = java.util.UUID.randomUUID().toString();
        jdbc.update("INSERT INTO lab_evaluation_jobs(id,owner_id,created_ms,state,work_ids,request_json) VALUES (?,?,?,'COMPLETED',?,'{}')",
                job, admin.getId(), System.currentTimeMillis() + 1, "[" + week + "]");
        jdbc.update("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state) VALUES (?,?,'N310001',1,'EVALUATED')", job, week);
        assertThat((Map<String, Object>) evaluations.studentStatuses(admin, week).get("statuses")).containsKey("N310001");

        jdbc.update("DELETE FROM academic_handin_files WHERE handin_id=?", first);
        jdbc.update("DELETE FROM academic_handins WHERE id=?", first);
        Thread.sleep(5);
        handIn(asha, week, "different.c");
        assertThat((Map<String, Object>) evaluations.studentStatuses(admin, week).get("statuses")).doesNotContainKey("N310001");
        jdbc.update("DELETE FROM lab_evaluation_students WHERE job_id=?", job);
        jdbc.update("DELETE FROM lab_evaluation_jobs WHERE id=?", job);
    }

    /** The editor of the teacher sends title and rules together; an older page that sends only the title changes no rule. */
    @Test
    void theWeekEditorSavesDeadlineAndFileRules() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        long soon = System.currentTimeMillis() + 60_000;
        var rules = new AcademicWorkService.RulesInput(true, false, false, soon, List.of("c", ".PDF"), 3, 2);
        int version = jdbc.queryForObject("SELECT version FROM academic_work WHERE id=?", Integer.class, week);
        works.updateWeekTitle(teacher, lab, week, new AcademicWorkService.TitleInput("Week 1", version, rules));
        assertThat(works.studentWorks(asha, lab).getFirst()).containsEntry("deadline", soon).containsEntry("allowLate", false)
                .containsEntry("requirePdf", false).containsEntry("allowedExtensions", ".c,.pdf").containsEntry("maxFiles", 3)
                .containsEntry("maxFileMb", 2).containsKey("serverTime");
        long before = handIn(asha, week, "a.c");
        assertThatThrownBy(() -> works.updateWeekTitle(teacher, lab, week, new AcademicWorkService.TitleInput("Week 1", version, rules)))
                .hasMessageContaining("changed");
        assertThatThrownBy(() -> works.updateWeekTitle(teacher, lab, week, new AcademicWorkService.TitleInput("Week 1", null, rules)))
                .hasMessageContaining("Reopen");
        works.updateWeekTitle(teacher, lab, week, new AcademicWorkService.TitleInput("New title", version + 1));
        assertThat(works.studentWorks(asha, lab).getFirst()).containsEntry("deadline", soon).containsEntry("maxFiles", 3);

        // Clearing the deadline opens the week again, and earlier work stays as it was handed in.
        jdbc.update("UPDATE academic_work SET deadline_ms=1 WHERE id=?", week);
        assertThatThrownBy(() -> handIn(bala, week, "b.c")).hasMessageContaining("deadline has passed");
        works.publishWeek(teacher, lab, week, new AcademicWorkService.TitleInput("New title", version + 2,
                new AcademicWorkService.RulesInput(true, true, false, null, List.of(), null, null)));
        assertThat(jdbc.queryForMap("SELECT late, revision FROM academic_handins WHERE id=?", before)).containsEntry("revision", 1)
                .containsEntry("late", false);
        assertThat(jdbc.queryForObject("SELECT late FROM academic_handins WHERE id=?", Boolean.class, handIn(bala, week, "b.c"))).isFalse();
    }

    @Test
    void theWeekEditorRefusesRulesThatCannotWork() throws Exception {
        long week = fixture.publishedWeek(teacher, lab, 1);
        int version = jdbc.queryForObject("SELECT version FROM academic_work WHERE id=?", Integer.class, week);
        long now = System.currentTimeMillis();
        var wrong = java.util.Map.of(
                "at least one required", new AcademicWorkService.RulesInput(false, false, true, null, null, null, null),
                "file limit", new AcademicWorkService.RulesInput(true, true, true, null, null, 1, null),
                "file size limit", new AcademicWorkService.RulesInput(true, true, true, null, null, null, 0),
                "Unsupported submission file type", new AcademicWorkService.RulesInput(true, true, true, null, List.of(".exe", ".c", ".pdf"), null, null),
                "every required type", new AcademicWorkService.RulesInput(true, true, true, null, List.of(".c"), null, null),
                "within the next five years", new AcademicWorkService.RulesInput(true, true, true, now + 9L * 366 * 86_400_000, null, null, null));
        wrong.forEach((message, rules) -> assertThatThrownBy(() -> works.updateWeekTitle(teacher, lab, week,
                new AcademicWorkService.TitleInput("Week 1", version, rules))).as(message).hasMessageContaining(message));
        assertThatThrownBy(() -> works.updateWeekTitle(teacher, lab, week, new AcademicWorkService.TitleInput("Week 1", version,
                new AcademicWorkService.RulesInput(true, true, true, 1L, null, null, null)))).hasMessageContaining("five years");
        assertThat(jdbc.queryForObject("SELECT version FROM academic_work WHERE id=?", Integer.class, week)).isEqualTo(version);
        var valid = new AcademicWorkService.TitleInput("Week 1", version,
                new AcademicWorkService.RulesInput(true, true, true, null, null, null, null));
        for (User outsider : List.of(fixture.user("No Lab", "labflow.nolab@example.test", com.selva.authportal.model.Role.TEACHER), admin, asha)) {
            assertThatThrownBy(() -> works.updateWeekTitle(outsider, lab, week, valid)).as(outsider.getEmail()).isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> works.publishWeek(outsider, lab, week, valid)).as(outsider.getEmail()).isInstanceOf(RuntimeException.class);
        }
    }
}
