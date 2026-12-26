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
import com.selva.authportal.service.StorageCleanup;
import com.selva.authportal.service.StorageService;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The administrator's submissions page over 20 synthetic submissions from both submission systems. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminSubmissionsTest {

    private static final AcademicScope SCOPE = new AcademicScope(AcademicScope.currentSessionYear(),
            AcademicScope.currentSemester(), "CIVIL");
    private static final int YEAR = SCOPE.sessionYear(), TERM = SCOPE.semester();
    private static final long SHARED_ID = 900_016;

    @LocalServerPort private int port;
    @Autowired private UserRepository users;
    @Autowired private JwtService jwt;
    @Autowired private UserCacheService userCache;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StorageService storage;
    @Autowired private StorageCleanup cleanup;

    private LabFixture fixture;
    private User admin;
    private User teacher;
    private long course;
    private long labWeek;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        fixture = new LabFixture(works, academicAdmin, users, named);
        admin = fixture.user("Sub Admin", "adminsub.a@example.test", Role.ADMIN);
        teacher = fixture.user("Sub Teacher", "adminsub.t@example.test", Role.TEACHER);
        course = fixture.course(SCOPE, "ADMINSUB");
        // 1-12: ordinary old-style submissions of this term, sections 1 and 2.
        for (int i = 1; i <= 12; i++) legacy(i, i <= 8 ? 1 : 2, YEAR, TERM, i % 2 == 0 ? course : null, "2024-01-01 00:00:00");
        // 13-14: no stored term. The second was sent on 1 June, 00:30 in India, which is still 31 May in UTC.
        legacy(13, 1, null, null, null, "2023-12-05 10:00:00");
        legacy(14, 1, null, null, null, "2023-05-31 19:00:00");
        // 15: evaluated.
        legacy(15, 1, YEAR, TERM, null, "2024-01-01 00:00:00");
        jdbc.update("INSERT INTO student_evaluations(student_id,week,week_number,semester,session_year,final_score) VALUES('N320015','Week 3',3,?,?,'8')",
                TERM, YEAR);
        // 16-20: lab submissions; 16 has the same number as an old one, 17 has two revisions, 18 is graded.
        for (int i = 16; i <= 20; i++) student(i, "3");
        long lab = fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "3"), teacher);
        works.lab(teacher, lab);
        labWeek = fixture.publishedWeek(teacher, lab, 3);
        for (int i = 16; i <= 20; i++) handIn(i, "main.c");
        handIn(17, "second.c");
        jdbc.update("UPDATE academic_handins SET marks=70 WHERE student_id='N320018'");
        // The lab submission of student 16 and the old submission of student 1 share one number.
        long original = jdbc.queryForObject("SELECT id FROM academic_handins WHERE student_id=?", Long.class, id(16));
        jdbc.update("INSERT INTO academic_handins(id,work_id,student_id,revision,late,submitted_ms) SELECT ?,work_id,student_id,99,late,submitted_ms FROM academic_handins WHERE id=?",
                SHARED_ID, original);
        jdbc.update("UPDATE academic_handin_files SET handin_id=? WHERE handin_id=?", SHARED_ID, original);
        jdbc.update("DELETE FROM academic_handins WHERE id=?", original);
        jdbc.update("UPDATE academic_handins SET revision=1 WHERE id=?", SHARED_ID);
    }

    /** Two files with the same name each; student 2 has a file that is missing from storage. */
    private void legacy(int n, int section, Integer year, Integer term, Long course, String created) throws Exception {
        long user = student(n, "" + section).getId();
        long submission = n == 1 ? SHARED_ID : 900_100 + n;
        String folder = "submissions/admin-test/" + id(n);
        jdbc.update("""
                INSERT INTO submissions(id,user_id,student_id,week,year,section,branch,storage_path,session_year,semester,course_id,created_at,updated_at)
                VALUES (?,?,?,3,'E2',?,'CIVIL',?,?,?,?,?,?)
                """, submission, user, id(n), section, folder, year, term, course, created, created);
        for (String stored : List.of("a_program.c", "b_program.c")) {
            jdbc.update("INSERT INTO submission_files(submission_id,original_filename,stored_filename,file_extension,file_type,file_size_bytes) VALUES (?,'program.c',?,'c','SOURCE_CODE',5)",
                    submission, stored);
            if (n == 2 && stored.startsWith("b")) continue;
            byte[] content = (id(n) + stored).getBytes(StandardCharsets.UTF_8);
            storage.storeFile(new ByteArrayInputStream(content), folder + "/" + stored, "text/plain", content.length);
        }
    }

    private long handinId(int n) {
        return jdbc.queryForObject("SELECT MAX(id) FROM academic_handins WHERE student_id=?", Long.class, id(n));
    }

    private static String id(int n) {
        return "N3200%02d".formatted(n);
    }

    private long userId(int n) {
        return jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, id(n).toLowerCase() + "@rguktn.ac.in");
    }

    private User student(int n, String section) {
        return fixture.student(id(n), SCOPE, "E2", section);
    }

    private void handIn(int n, String name) throws Exception {
        works.submit(users.findById(userId(n)).orElseThrow(), labWeek, List.of(LabFixture.code(name), LabFixture.pdf("report.pdf")));
    }

    @AfterEach
    void clean() throws Exception {
        userCache.clear();
        storage.deletePrefix("submissions/admin-test");
        String works = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'";
        for (String sql : List.of(
                "DELETE FROM storage_cleanup",
                "DELETE FROM submissions WHERE student_id LIKE 'N3200%'",
                "DELETE FROM student_evaluations WHERE student_id LIKE 'N3200%'",
                "DELETE FROM teacher_feedbacks WHERE student_id LIKE 'N3200%'",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + works.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + works.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + works.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CIVIL'",
                "DELETE FROM academic_lab_courses WHERE lab_name='ADMINSUB'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N3200%'",
                "DELETE FROM academic_sections WHERE branch='CIVIL'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N3200%'",
                "DELETE FROM users WHERE email LIKE 'adminsub.%' OR email LIKE 'n3200%'")) {
            jdbc.update(sql);
        }
    }

    private HttpResponse<byte[]> call(User user, String method, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + jwt.generateToken(user, true))
                .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static final String LIST = "/api/admin/submissions?studentId=N3200&size=100&page=0";

    private String list(String filters) throws Exception {
        var response = call(admin, "GET", LIST + filters);
        assertThat(response.statusCode()).as(new String(response.body())).isEqualTo(200);
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private List<String> students(String filters) throws Exception {
        String json = list(filters);
        List<String> found = JsonPath.read(json, "$.submissions[*].studentId");
        assertThat((int) JsonPath.read(json, "$.totalItems")).isEqualTo(found.size());
        return found;
    }

    private static List<String> ids(int from, int to) {
        return IntStream.rangeClosed(from, to).mapToObj(AdminSubmissionsTest::id).toList();
    }

    private Map<String, String> zip(String filters) throws Exception {
        var response = call(admin, "GET", "/api/admin/submissions/zip?studentId=N3200&week=3" + filters);
        assertThat(response.statusCode()).isEqualTo(200);
        var out = new LinkedHashMap<String, String>();
        try (var in = new ZipInputStream(new ByteArrayInputStream(response.body()))) {
            for (var e = in.getNextEntry(); e != null; e = in.getNextEntry()) out.put(e.getName(), new String(in.readAllBytes()));
        }
        return out;
    }

    @Test
    void listsBothSystemsOnceWithCorrectTotals() throws Exception {
        String json = list("");
        assertThat((int) JsonPath.read(json, "$.totalItems")).isEqualTo(20);
        assertThat((int) JsonPath.read(json, "$.totalFiles")).isEqualTo(40);
        assertThat(JsonPath.<List<String>>read(json, "$.submissions[*].studentId")).containsExactlyInAnyOrderElementsOf(ids(1, 20));
        assertThat(JsonPath.<List<String>>read(json, "$.submissions[?(@.id==900016)].source")).containsExactlyInAnyOrder("LEGACY", "LAB");
        assertThat(JsonPath.<List<Integer>>read(json, "$.submissions[?(@.studentId=='N320017')].version")).containsExactly(2);
        assertThat(JsonPath.<List<String>>read(json, "$.submissions[?(@.studentId=='N320017')].files[*].originalFilename"))
                .containsExactly("second.c", "report.pdf");

        // The dashboard number is the size of the unfiltered list.
        String all = new String(call(admin, "GET", "/api/admin/submissions?page=0").body());
        String stats = new String(call(admin, "GET", "/api/admin/stats").body());
        assertThat((int) JsonPath.read(stats, "$.totalSubmissions")).isEqualTo((int) JsonPath.read(all, "$.totalItems"));
    }

    @Test
    void filtersUseTheStoredTermAndFallBackToTheIndianDate() throws Exception {
        assertThat(students("&sessionYear=" + YEAR + "&semester=" + TERM)).hasSize(18).doesNotContain(id(13), id(14));
        assertThat(students("&sessionYear=2023&semester=2")).containsExactly(id(13));
        assertThat(students("&sessionYear=2023&semester=1")).containsExactly(id(14));
        assertThat(students("&sessionYear=2023")).containsExactlyInAnyOrder(id(13), id(14));
        assertThat(students("&section=2")).containsExactlyInAnyOrderElementsOf(ids(9, 12));
        assertThat(students("&section=3")).containsExactlyInAnyOrderElementsOf(ids(16, 20));
        assertThat(students("&courseId=" + course)).hasSize(11);
        assertThat(students("&year=E2&week=3")).hasSize(20);
        assertThat(students("&year=E3")).isEmpty();
        assertThat(students("&week=4")).isEmpty();
        for (var search : Map.of("n320007", 1, "%25", 0, "N32001_", 0, "%20N320007%20", 1).entrySet()) {
            String json = new String(call(admin, "GET", "/api/admin/submissions?page=0&studentId=" + search.getKey()).body());
            assertThat((int) JsonPath.read(json, "$.totalItems")).as(search.getKey()).isEqualTo(search.getValue());
        }
    }

    /** Whether work came in time and whether it is evaluated are two questions that can be asked together. */
    @Test
    void submissionAndEvaluationStatusCombineWithEveryOtherFilter() throws Exception {
        jdbc.update("UPDATE academic_handins SET late=1 WHERE student_id IN ('N320018','N320019')");
        assertThat(students("&status=LATE")).containsExactlyInAnyOrder(id(18), id(19));
        assertThat(students("&status=ON_TIME")).containsExactlyInAnyOrder(id(16), id(17), id(20));
        assertThat(students("&evaluated=true")).containsExactlyInAnyOrder(id(15), id(18));
        assertThat(students("&evaluated=false")).hasSize(18).doesNotContain(id(15), id(18));
        assertThat(students("&status=LATE&evaluated=true")).containsExactly(id(18));
        assertThat(students("&status=LATE&evaluated=false")).containsExactly(id(19));
        assertThat(students("&status=EVALUATED")).containsExactlyInAnyOrder(id(15), id(18)); // the earlier address still works
        assertThat(students("&source=LAB")).containsExactlyInAnyOrderElementsOf(ids(16, 20));
        assertThat(students("&source=LEGACY")).containsExactlyInAnyOrderElementsOf(ids(1, 15));
        String one = "&status=LATE&evaluated=false&branch=CIVIL&year=E2&section=3&semester=" + TERM + "&sessionYear=" + YEAR
                + "&courseId=" + course;
        assertThat(students(one)).containsExactly(id(19));
        assertThat(zip(one).keySet()).isNotEmpty().allMatch(name -> name.contains(id(19)));
        assertThat(students("&branch=CSE")).isEmpty();
        for (String wrong : List.of("&status=SOMETHING", "&evaluated=perhaps", "&source=OTHER")) {
            assertThat(call(admin, "GET", LIST + wrong).statusCode()).as(wrong).isEqualTo(400);
        }
    }

    @Test
    void sortingCoversBothSystemsInBothDirections() throws Exception {
        List<String> up = students("&sort=STUDENT&ascending=true");
        assertThat(up).containsExactlyElementsOf(ids(1, 20));
        assertThat(students("&sort=STUDENT&ascending=false")).containsExactlyElementsOf(up.reversed());
        assertThat(students("&sort=SUBMITTED&ascending=true").getFirst()).isEqualTo(id(14));
        assertThat(call(admin, "GET", LIST + "&sort=name").statusCode()).isEqualTo(400);
    }

    @Test
    void pagesAreNewestFirstWithoutGapsOrRepeats() throws Exception {
        var seen = new java.util.ArrayList<String>();
        for (int page = 0; page < 4; page++) {
            String json = new String(call(admin, "GET", "/api/admin/submissions?studentId=N3200&size=6&page=" + page).body());
            assertThat((int) JsonPath.read(json, "$.totalItems")).isEqualTo(20);
            assertThat((int) JsonPath.read(json, "$.totalFiles")).isEqualTo(40);
            seen.addAll(JsonPath.read(json, "$.submissions[*].studentId"));
        }
        assertThat(seen).hasSize(20).doesNotHaveDuplicates().startsWith(id(17)).endsWith(id(14));
        assertThat(call(admin, "GET", "/api/admin/submissions?page=0&size=101").statusCode()).isEqualTo(400);
        assertThat(call(admin, "GET", "/api/admin/submissions?page=0&week=abc").statusCode()).isEqualTo(400);
    }

    /** The unfiltered list is read in a shorter way. It must show the same records, totals and order as the filtered lists. */
    @Test
    void theListWithoutFiltersAgreesWithTheFilteredOnes() throws Exception {
        String address = "/api/admin/submissions?size=100&page=0";
        String legacy = new String(call(admin, "GET", address + "&source=LEGACY").body());
        String lab = new String(call(admin, "GET", address + "&source=LAB").body());
        for (String order : List.of("", "&ascending=true")) {
            var seen = new java.util.ArrayList<Map<String, Object>>();
            for (int page = 0; seen.size() < (int) JsonPath.read(legacy, "$.totalItems") + (int) JsonPath.read(lab, "$.totalItems"); page++) {
                String json = new String(call(admin, "GET", "/api/admin/submissions?size=7&page=" + page + order).body());
                assertThat((int) JsonPath.read(json, "$.totalItems")).isEqualTo((int) JsonPath.read(legacy, "$.totalItems") + (int) JsonPath.read(lab, "$.totalItems"));
                assertThat((int) JsonPath.read(json, "$.totalFiles")).isEqualTo((int) JsonPath.read(legacy, "$.totalFiles") + (int) JsonPath.read(lab, "$.totalFiles"));
                List<Map<String, Object>> rows = JsonPath.read(json, "$.submissions");
                assertThat(rows).isNotEmpty();
                seen.addAll(rows);
            }
            var expected = new java.util.ArrayList<Map<String, Object>>(JsonPath.<List<Map<String, Object>>>read(legacy, "$.submissions"));
            expected.addAll(JsonPath.read(lab, "$.submissions"));
            assertThat(seen).containsExactlyInAnyOrderElementsOf(expected);
            var times = seen.stream().map(r -> java.time.Instant.parse((String) r.get("updatedAt"))).toList();
            assertThat(times).isSortedAccordingTo(order.isEmpty() ? java.util.Comparator.reverseOrder() : java.util.Comparator.naturalOrder());
        }
    }

    @Test
    void zipHoldsExactlyTheFilteredSubmissions() throws Exception {
        var everything = zip("");
        assertThat(everything).hasSize(40); // 39 readable files and the notice about the missing one
        assertThat(everything.get("MISSING_FILES_NOTICE.txt")).contains("1 of 40").contains(id(2));
        for (String filters : List.of("&section=2", "&courseId=" + course, "&sessionYear=2023&semester=1", "&section=3")) {
            var inZip = zip(filters).keySet().stream().filter(n -> n.contains("N3200"))
                    .map(n -> n.replaceAll(".*(N3200\\d\\d).*", "$1")).distinct().toList();
            assertThat(inZip).as(filters).containsExactlyInAnyOrderElementsOf(students("&week=3" + filters));
        }
        assertThat(zip("&section=2").entrySet().stream().filter(e -> e.getKey().contains(id(9))).toList())
                .extracting(Map.Entry::getKey, Map.Entry::getValue).containsExactly(
                        org.assertj.core.groups.Tuple.tuple("week-3-sec-2/N320009/program.c", "N320009a_program.c"),
                        org.assertj.core.groups.Tuple.tuple("week-3-sec-2/N320009/program (2).c", "N320009b_program.c"));
        assertThat(zip("&year=E4")).containsOnlyKeys("README.txt");
        var noWeek = call(admin, "GET", "/api/admin/submissions/zip?studentId=N3200");
        assertThat(noWeek.statusCode()).isEqualTo(400);
        assertThat(new String(noWeek.body())).contains("Choose a week");
    }

    @Test
    void deletesOnlyTheChosenSubmission() throws Exception {
        assertThat(call(admin, "DELETE", "/api/admin/submissions/lab/" + SHARED_ID).statusCode()).isEqualTo(200);
        assertThat(students("")).hasSize(19).contains(id(1)).doesNotContain(id(16));
        assertThat(call(admin, "DELETE", "/api/admin/submissions/" + SHARED_ID).statusCode()).isEqualTo(200);
        assertThat(students("")).hasSize(18).doesNotContain(id(1), id(16));
        assertThat(storage.fileExists("submissions/admin-test/N320001/a_program.c")).isFalse();
        assertThat(storage.fileExists("submissions/admin-test/N320003/a_program.c")).isTrue();
        assertThat(call(admin, "DELETE", "/api/admin/submissions/lab/" + SHARED_ID).statusCode()).isEqualTo(404);

        long graded = handinId(18);
        var labRefusal = call(admin, "DELETE", "/api/admin/submissions/lab/" + graded);
        var oldRefusal = call(admin, "DELETE", "/api/admin/submissions/900115");
        for (var refusal : List.of(labRefusal, oldRefusal)) {
            assertThat(refusal.statusCode()).isEqualTo(409);
            assertThat(new String(refusal.body())).contains("already been evaluated");
        }
        // All revisions of a lab submission go together.
        assertThat(call(admin, "DELETE", "/api/admin/submissions/lab/" + handinId(17)).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM academic_handins WHERE student_id='N320017'", Integer.class)).isZero();
        assertThat(students("")).hasSize(17).contains(id(15), id(18));
    }

    @Test
    void filesOpenAndOnlyAdministratorsGetIn() throws Exception {
        String json = list("&section=3");
        int file = JsonPath.<List<Integer>>read(json, "$.submissions[?(@.studentId=='N320020')].files[1].id").getFirst();
        var pdf = call(admin, "GET", "/api/academics/files/" + file);
        assertThat(pdf.statusCode()).isEqualTo(200);
        assertThat(new String(pdf.body())).startsWith("%PDF");
        String old = list("&section=2");
        int oldFile = JsonPath.<List<Integer>>read(old, "$.submissions[?(@.studentId=='N320009')].files[0].id").getFirst();
        assertThat(new String(call(admin, "GET", "/api/submissions/900109/files/" + oldFile).body())).isEqualTo("N320009a_program.c");

        for (String path : List.of(LIST, "/api/admin/submissions/zip?week=3", "/api/admin/submissions/filters")) {
            assertThat(call(teacher, "GET", path).statusCode()).as(path).isEqualTo(403);
        }
        assertThat(call(teacher, "DELETE", "/api/admin/submissions/lab/" + SHARED_ID).statusCode()).isEqualTo(403);
        String options = new String(call(admin, "GET", "/api/admin/submissions/filters").body());
        assertThat(JsonPath.<List<Integer>>read(options, "$.sessionYears")).contains(YEAR, 2023);
        assertThat(JsonPath.<List<Integer>>read(options, "$.sections")).contains(1, 2, 3);
    }

    @Test
    void feedbackIsFilteredAndPagedByTheDatabase() throws Exception {
        for (int i = 1; i <= 7; i++) {
            jdbc.update("INSERT INTO teacher_feedbacks(student_id,week,semester,session_year,reviewed,feedback_text,teacher_email,created_at,updated_at) VALUES (?,'Week 3',?,?,?,?,'t@example.test',NOW(6),NOW(6) + INTERVAL ? SECOND)",
                    id(i), TERM, YEAR, i > 3, i == 5 ? "100% correct" : "Fine", i);
        }
        String json = new String(call(admin, "GET", "/api/admin/feedbacks?query=N3200&size=3&page=1").body());
        assertThat((int) JsonPath.read(json, "$.totalItems")).isEqualTo(7);
        assertThat(JsonPath.<List<String>>read(json, "$.feedbacks[*].studentId")).containsExactly(id(4), id(3), id(2));
        String pending = new String(call(admin, "GET", "/api/admin/feedbacks?query=n3200&reviewed=false&week=Week%203&page=0").body());
        assertThat((int) JsonPath.read(pending, "$.totalItems")).isEqualTo(3);
        String percent = new String(call(admin, "GET", "/api/admin/feedbacks?query=100%25&page=0").body());
        assertThat(JsonPath.<List<String>>read(percent, "$.feedbacks[*].studentId")).containsExactly(id(5));
    }

    @Test
    void oldSubmissionsShowTheirRealTimeAndWhetherTheyWereEvaluated() throws Exception {
        String json = list("");
        // 5 December 2023, 10:00 UTC, whatever time zone the database server itself uses.
        assertThat(JsonPath.<List<String>>read(json, "$.submissions[?(@.studentId=='N320013')].createdAt"))
                .containsExactly("2023-12-05T10:00:00Z");
        // 15 has marks in the old system, 18 in the new one. A reviewed feedback record counts as well.
        jdbc.update("INSERT INTO teacher_feedbacks(student_id,week,semester,session_year,reviewed,created_at,updated_at) VALUES (?,'Week 3',?,?,TRUE,NOW(6),NOW(6)),(?,'Week 3',?,?,FALSE,NOW(6),NOW(6))",
                id(3), TERM, YEAR, id(5), TERM, YEAR);
        assertThat(JsonPath.<List<String>>read(list(""), "$.submissions[?(@.reviewed==true)].studentId"))
                .containsExactlyInAnyOrder(id(3), id(15), id(18));
        assertThat(students("&status=EVALUATED")).containsExactlyInAnyOrder(id(3), id(15), id(18));
        assertThat(students("&status=NOT_EVALUATED")).hasSize(17).doesNotContain(id(3), id(15), id(18));
        assertThat(zip("&status=EVALUATED")).hasSize(6);
    }

    @Test
    void filtersByBranchNameAndLatenessAndSortsOnRequest() throws Exception {
        jdbc.update("UPDATE academic_handins SET late=TRUE WHERE student_id=?", id(19));
        assertThat(students("&branch=CIVIL")).hasSize(20);
        assertThat(students("&branch=CSE")).isEmpty();
        assertThat(students("&studentName=student%20n320007")).containsExactly(id(7));
        assertThat(students("&studentName=%25")).isEmpty();
        assertThat(students("&status=LATE")).containsExactly(id(19));
        assertThat(students("&status=ON_TIME")).containsExactlyInAnyOrder(id(16), id(17), id(18), id(20));
        assertThat(students("&status=ON_TIME&section=3&branch=CIVIL&studentName=N320018")).containsExactly(id(18));
        assertThat(students("&sort=STUDENT&ascending=true")).containsExactlyElementsOf(ids(1, 20));
        assertThat(students("&sort=STUDENT")).containsExactlyElementsOf(ids(1, 20).reversed());
        assertThat(students("&sort=SUBMITTED&ascending=true")).startsWith(id(14), id(13));
        for (String wrong : List.of("&status=LOST", "&sort=password")) {
            assertThat(call(admin, "GET", LIST + wrong).statusCode()).as(wrong).isEqualTo(400);
        }
        String options = new String(call(admin, "GET", "/api/admin/submissions/filters").body());
        assertThat(JsonPath.<List<String>>read(options, "$.branches")).contains("CIVIL");
    }
}
