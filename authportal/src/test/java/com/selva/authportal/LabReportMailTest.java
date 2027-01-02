package com.selva.authportal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.email.EmailSendRequest;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.security.UserCacheService;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The student reports of AI evaluations as emails, over HTTP with a real database and a fake mail service. */
@SpringBootTest
class LabReportMailTest {

    private static final AcademicScope SCOPE = new AcademicScope(2094, 2, "CHEM");
    private static final String ONE = "N340001", TWO = "N340002", THREE = "N340003";
    private static final String PAGE = "<!DOCTYPE html><html><head><style>.page{width:210mm}</style></head><body>"
            + "<section class=\"page\"><header><div><h1>What you did</h1><p>Week 1</p></div><div class=\"who\">ID<br>Page 1 of 2</div></header>"
            + "<p class=\"box done\"><strong>Good work %1$s</strong></p></section>"
            + "<section class=\"page\"><header><div><h1>Your mistakes and the correct answers</h1></div></header>"
            + "<article><h3>1. Sum</h3><pre class=\"wrote\">a &lt; b<script>alert(1)</script></pre></article></section></body></html>";

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository users;
    @Autowired private JwtService jwt;
    @Autowired private UserCacheService userCache;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @MockitoBean private EmailService mail;

    private final List<EmailSendRequest> sent = new CopyOnWriteArrayList<>();
    private volatile String failFor = "";
    private MockMvc mvc;
    private User teacher;
    private User stranger;
    private User admin;
    private final User[] students = new User[3];
    private long week;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        clean();
        LabFixture fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Teacher", "labmail.t@example.test", Role.TEACHER);
        stranger = fixture.user("Stranger", "labmail.s@example.test", Role.TEACHER);
        admin = fixture.user("Admin", "labmail.admin@example.test", Role.ADMIN);
        students[0] = fixture.student(ONE, SCOPE, "E2", "1");
        students[1] = fixture.student(TWO, SCOPE, "E2", "1");
        students[2] = fixture.student(THREE, SCOPE, "E2", "1");
        fixture.student("N340004", SCOPE, "E2", "2");
        long course = fixture.course(SCOPE, "LABMAIL A");
        long lab = fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "1"), teacher);
        fixture.lab(SCOPE, fixture.course(SCOPE, "LABMAIL B"), fixture.section(SCOPE, "E2", "2"), teacher);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        for (User student : students) handIn(student);

        when(mail.isConfigured()).thenReturn(true);
        when(mail.sendEmail(any(EmailSendRequest.class))).thenAnswer(call -> {
            EmailSendRequest message = call.getArgument(0);
            if (message.getTo().equalsIgnoreCase(failFor)) throw new EmailDeliveryException("The email address was not accepted.", null);
            sent.add(message);
            return EmailSendResult.builder().success(true).messageId("<m" + sent.size() + ">").recipientEmail(message.getTo()).build();
        });
    }

    @AfterEach
    void clean() {
        userCache.clear();
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'";
        for (String sql : List.of(
                "DELETE FROM email_batches WHERE created_by LIKE 'labmail.%'",
                "DELETE FROM lab_evaluation_reviews WHERE student_id LIKE 'N34000%'",
                "DELETE FROM lab_evaluation_artifacts WHERE student_id LIKE 'N34000%'",
                "DELETE j FROM lab_evaluation_jobs j JOIN users u ON u.id=j.owner_id WHERE u.email LIKE 'labmail.%'",
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE FROM academic_lab_courses WHERE lab_name LIKE 'LABMAIL%'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N34000%'",
                "DELETE FROM academic_sections WHERE branch='CHEM'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N34000%'",
                "DELETE FROM users WHERE email LIKE 'labmail.%' OR email LIKE 'n34000%'")) {
            jdbc.update(sql);
        }
    }

    private void handIn(User student) throws Exception {
        works.submit(student, week, List.of(LabFixture.code("a.c"), LabFixture.pdf("r.pdf")));
        Thread.sleep(3); // evaluations are ordered by their time in milliseconds
    }

    /** A finished evaluation, stored as the workstation's answer is stored. */
    private String evaluated(String student, String state, String marks, String page) throws Exception {
        String job = UUID.randomUUID().toString();
        int revision = jdbc.queryForObject("SELECT MAX(revision) FROM academic_handins WHERE work_id=? AND student_id=?", Integer.class, week, student);
        jdbc.update("INSERT INTO lab_evaluation_jobs(id,owner_id,created_ms,state,work_ids,request_json) VALUES(?,?,?,'COMPLETED',?,'{}')",
                job, admin.getId(), System.currentTimeMillis(), "[" + week + "]");
        jdbc.update("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state,marks) VALUES(?,?,?,?,?,?)", job, week, student, revision, state, marks);
        if (page != null) jdbc.update("INSERT INTO lab_evaluation_artifacts(job_id,work_id,student_id,student_html) VALUES(?,?,?,?)", job, week, student, page);
        Thread.sleep(3);
        return job;
    }

    private void decided(String job, String student, String decision, String marks) {
        Map<String, Object> handin = jdbc.queryForMap("SELECT id,revision FROM academic_handins WHERE work_id=? AND student_id=? ORDER BY revision DESC LIMIT 1", week, student);
        jdbc.update("""
                INSERT INTO lab_evaluation_reviews(job_id,work_id,student_id,handin_id,revision,draft_ms,decision,marks,draft,reviewer_id,reviewed_ms)
                SELECT id,?,?,?,?,created_ms,?,?,'{}',?,created_ms FROM lab_evaluation_jobs WHERE id=?
                """, week, student, handin.get("id"), handin.get("revision"), decision, marks, teacher.getId(), job);
        if (marks != null) jdbc.update("UPDATE academic_handins SET marks=?, feedback='Explain <b>more</b>' WHERE id=?", marks, handin.get("id"));
    }

    @Test
    void teachersSeeTheirClassesAndAdministratorsOnlyClassesWithReports() throws Exception {
        evaluated(ONE, "EVALUATED", "[84]", PAGE);
        evaluated(TWO, "NEEDS_REVIEW", null, null);
        get(teacher, "").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].subject").value("LABMAIL A")).andExpect(jsonPath("$[0].year").value("E2")).andExpect(jsonPath("$[0].section").value("1"))
                .andExpect(jsonPath("$[0].weeks.length()").value(1)).andExpect(jsonPath("$[0].weeks[0].ready").value(1)).andExpect(jsonPath("$[0].weeks[0].sent").value(0))
                .andExpect(jsonPath("$[1].weeks.length()").value(0));
        get(admin, "").andExpect(jsonPath("$[?(@.subject=='LABMAIL A')]").isNotEmpty()).andExpect(jsonPath("$[?(@.subject=='LABMAIL B')]").isEmpty());
        get(stranger, "").andExpect(jsonPath("$.length()").value(0));
        get(students[0], "").andExpect(status().isForbidden());

        // Another teacher reaches neither the list, nor the email, nor the sending.
        get(stranger, "/" + week).andExpect(status().isNotFound());
        get(stranger, "/" + week + "/" + ONE).andExpect(status().isNotFound());
        send(stranger, false, ONE).andExpect(status().isNotFound());
        get(admin, "/" + week).andExpect(status().isOk());
        assertThat(sent).isEmpty();
    }

    @Test
    void theListSaysWhoCanGetAReportAndWhyOthersCannot() throws Exception {
        evaluated(ONE, "EVALUATED", "[84]", PAGE);
        evaluated(TWO, "NEEDS_REVIEW", null, null);
        decided(evaluated(THREE, "EVALUATED", "[40.5]", PAGE), THREE, "REJECTED", null);
        get(teacher, "/" + week).andExpect(jsonPath("$.week.students.length()").value(3)).andExpect(jsonPath("$.leftToday").isNumber())
                .andExpect(jsonPath("$.week.students[0].marks").value("84 / 100")).andExpect(jsonPath("$.week.students[0].checked").value(false))
                .andExpect(jsonPath("$.week.students[0].problem").isEmpty()).andExpect(jsonPath("$.week.students[0].mail").isEmpty())
                .andExpect(jsonPath("$.week.students[1].problem").value(containsString("A teacher must look")))
                .andExpect(jsonPath("$.week.students[2].problem").value(containsString("rejected")));
        send(teacher, false).andExpect(status().isBadRequest());
        send(teacher, false, ONE, THREE).andExpect(status().isConflict());
        send(teacher, false, ONE, "N349999").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_batches WHERE created_by LIKE 'labmail.%'", Integer.class)).isZero();

        // New work replaces the evaluation of the old work, and an address is never made up.
        handIn(students[0]);
        get(teacher, "/" + week).andExpect(jsonPath("$.week.students.length()").value(2));
        send(teacher, false, ONE).andExpect(status().isConflict());
        evaluated(ONE, "EVALUATED", "[50, 60]", PAGE);
        jdbc.update("UPDATE student_roster SET email='' WHERE student_id=?", ONE);
        get(teacher, "/" + week).andExpect(jsonPath("$.week.students[0].problem").value(containsString("no email address")))
                .andExpect(jsonPath("$.week.students[0].marks").isEmpty());
    }

    @Test
    void theStudentGetsTheNewestReportOnceAndAgainOnlyAfterAConfirmation() throws Exception {
        evaluated(ONE, "EVALUATED", "[20]", PAGE.formatted("old"));
        evaluated(ONE, "EVALUATED", "[84]", PAGE.formatted("new"));
        evaluated(TWO, "EVALUATED", "[70]", PAGE.formatted("two"));
        get(teacher, "/" + week + "/" + ONE).andExpect(status().isOk()).andExpect(content().string(containsString("Good work new")));
        assertThat(sent).isEmpty();

        send(teacher, false, ONE, TWO).andExpect(status().isAccepted()).andExpect(jsonPath("$.totalRecipients").value(2));
        until(() -> sent.size() == 2);
        EmailSendRequest first = sent.stream().filter(m -> m.getTo().startsWith("n340001")).findFirst().orElseThrow();
        assertThat(first.getSubject()).isEqualTo("[RGUKT Lab Portal] LABMAIL A Week 1 report - " + ONE);
        assertThat(first.getBody()).contains("Good work new", "84 / 100", "not final", "See you &lt;on&gt; Monday", "a &lt; b")
                .doesNotContain("Good work old", "<script", "210mm", "Page 1 of 2");
        assertThat(first.getAttachments()).hasSize(1);
        assertThat(first.getAttachments().getFirst().getName()).isEqualTo("Lab_Report_" + ONE + "_LABMAIL_A_Week_1.html");
        assertThat(new String(first.getAttachments().getFirst().getContent(), StandardCharsets.UTF_8)).isEqualTo(PAGE.formatted("new"));

        until(() -> "COMPLETED".equals(jdbc.queryForObject("SELECT status FROM email_batches WHERE created_by=?", String.class, teacher.getEmail())));
        get(teacher, "/" + week).andExpect(jsonPath("$.week.students[0].mail").value("SENT")).andExpect(jsonPath("$.week.students[0].mailMs").isNumber());
        get(teacher, "").andExpect(jsonPath("$[0].weeks[0].sent").value(2));
        send(teacher, false, ONE).andExpect(status().isConflict());
        send(admin, false, ONE).andExpect(status().isConflict()); // whoever sent it first
        send(teacher, true, ONE).andExpect(status().isAccepted());
        until(() -> sent.size() == 3);
    }

    @Test
    void marksOfTheTeacherStandInTheEmail() throws Exception {
        decided(evaluated(ONE, "EVALUATED", "[84]", PAGE), ONE, "APPROVED", "91.50");
        get(teacher, "/" + week).andExpect(jsonPath("$.week.students[0].checked").value(true)).andExpect(jsonPath("$.week.students[0].marks").value("91.5 / 100"));
        send(admin, false, ONE).andExpect(status().isAccepted());
        until(() -> sent.size() == 1);
        assertThat(sent.getFirst().getBody()).contains("91.5 / 100", "confirmed these marks", "Explain &lt;b&gt;more").doesNotContain("not final");
    }

    @Test
    void oneFailureStaysVisibleAndOnlyItIsRepeated() throws Exception {
        evaluated(ONE, "EVALUATED", "[84]", PAGE);
        String job = evaluated(TWO, "EVALUATED", "[70]", PAGE);
        failFor = students[1].getEmail();
        send(teacher, false, ONE, TWO).andExpect(status().isAccepted());
        until(() -> "PARTIALLY_FAILED".equals(jdbc.queryForObject("SELECT status FROM email_batches WHERE created_by=?", String.class, teacher.getEmail())));
        get(teacher, "/" + week).andExpect(jsonPath("$.week.students[1].mail").value("FAILED"))
                .andExpect(jsonPath("$.week.students[1].mailError").value("The email address was not accepted."));
        long batch = jdbc.queryForObject("SELECT id FROM email_batches WHERE created_by=?", Long.class, teacher.getEmail());

        failFor = "";
        // A teacher who lost the class, or a report that was rejected meanwhile, stops the repetition.
        jdbc.update("DELETE FROM academic_lab_faculty WHERE faculty_id=?", teacher.getId());
        call(teacher, post("/api/email/batches/" + batch + "/retry")).andExpect(status().isNotFound());
        jdbc.update("INSERT INTO academic_lab_faculty(lab_id,faculty_id) SELECT lab_id,? FROM academic_work WHERE id=?", teacher.getId(), week);
        assertThat(sent).hasSize(1);
        call(teacher, post("/api/email/batches/" + batch + "/retry")).andExpect(status().isOk());
        until(() -> sent.size() == 2);
        assertThat(sent.get(1).getTo()).isEqualTo(students[1].getEmail());
        assertThat(sent.get(1).getBody()).contains("70 / 100");

        decided(job, TWO, "REJECTED", null);
        send(teacher, true, TWO).andExpect(status().isConflict());
        get(teacher, "").andExpect(jsonPath("$[0].weeks[0].ready").value(1)).andExpect(jsonPath("$[0].weeks[0].sent").value(1));
    }

    private ResultActions get(User user, String path) throws Exception {
        return call(user, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/email/lab-reports" + path));
    }

    private ResultActions send(User user, boolean again, String... students) throws Exception {
        return call(user, post("/api/email/lab-reports/" + week).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("studentIds", List.of(students), "message", "See you <on> Monday", "again", again))));
    }

    private <B extends AbstractMockHttpServletRequestBuilder<B>> ResultActions call(User user, AbstractMockHttpServletRequestBuilder<B> request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateToken(user)));
    }

    private static void until(BooleanSupplier done) throws InterruptedException {
        Instant end = Instant.now().plus(Duration.ofSeconds(20));
        while (!done.getAsBoolean()) {
            assertThat(Instant.now()).as("finished in time").isBefore(end);
            Thread.sleep(50);
        }
    }
}
