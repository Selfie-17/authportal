package com.selva.authportal;

import com.selva.authportal.email.EmailSendRequest;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.event.FeedbackSavedEvent;
import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.model.EmailAutomationConfig;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.EmailAutomationConfigRepository;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.security.UserCacheService;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.EmailBatchService;
import com.selva.authportal.service.EmailDeliveries;
import com.selva.authportal.service.EmailWorker;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every way to send email, over HTTP with a real database and a fake mail service. */
@SpringBootTest
class EmailFlowTest {

    private static final int SESSION = AcademicScope.currentSessionYear();
    private static final int SEMESTER = AcademicScope.currentSemester();
    private static final AcademicScope SCOPE = new AcademicScope(SESSION, SEMESTER, "CHEM");

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository users;
    @Autowired private JwtService jwt;
    @Autowired private UserCacheService userCache;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EmailBatchService batches;
    @Autowired private EmailDeliveries deliveries;
    @Autowired private EmailWorker worker;
    @Autowired private com.selva.authportal.service.AutomaticEmails automatic;
    @Autowired private org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor emailBatchExecutor;
    @Autowired private com.selva.authportal.service.EvaluationService evaluations;
    @Autowired private EmailAutomationConfigRepository automation;
    @MockitoBean private EmailService mail;

    private final List<EmailSendRequest> sent = new CopyOnWriteArrayList<>();
    private volatile String failFor = "";
    private MockMvc mvc;
    private User teacher;
    private User stranger;
    private User admin;
    private long course;
    private long otherCourse;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        clean();
        LabFixture fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Teacher", "mailflow.t@example.test", Role.TEACHER);
        stranger = fixture.user("Stranger", "mailflow.s@example.test", Role.TEACHER);
        admin = fixture.user("Admin", "mailflow.admin@example.test", Role.ADMIN);
        fixture.student("N290001", SCOPE, "E2", "1");
        fixture.student("N290002", SCOPE, "E2", "1");
        fixture.student("N290003", SCOPE, "E2", "2");
        course = fixture.course(SCOPE, "MAILFLOW A");
        otherCourse = fixture.course(SCOPE, "MAILFLOW B");
        fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "1"), teacher);
        fixture.lab(SCOPE, otherCourse, fixture.section(SCOPE, "E2", "2"), stranger);
        evaluation("N290001", course, SESSION);
        evaluation("N290002", course, SESSION);
        evaluation("N290003", otherCourse, SESSION);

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
        for (String sql : List.of(
                "DELETE FROM email_batches WHERE created_by LIKE 'mailflow.%' OR created_by='SYSTEM'",
                "DELETE FROM email_automation_configs",
                "DELETE FROM email_automation_queue WHERE student_id LIKE 'N29000%'",
                "DELETE FROM audit_events WHERE action LIKE 'AUTOMATIC_EMAIL%'",
                "DELETE FROM teacher_feedbacks WHERE student_id LIKE 'N29000%'",
                "DELETE FROM student_evaluations WHERE student_id LIKE 'N29000%'",
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.branch='CHEM'",
                "DELETE FROM academic_lab_courses WHERE lab_name LIKE 'MAILFLOW%'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N29000%'",
                "DELETE FROM academic_sections WHERE branch='CHEM'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N29000%'",
                "DELETE FROM users WHERE email LIKE 'mailflow.%' OR email LIKE 'n29000%'")) {
            jdbc.update(sql);
        }
    }

    private void evaluation(String student, Long subject, int session) {
        jdbc.update("INSERT INTO student_evaluations(student_id,week,week_number,semester,session_year,course_id,provider,final_score) VALUES (?,'Week 1',1,?,?,?,'gemini','7 / 10')",
                student, SEMESTER, session, subject);
    }

    @Test
    void teachersCannotUseAdministratorFunctionsOrStrangeAddresses() throws Exception {
        json(teacher, "/send", "{'to':'x@outside.test','subject':'s','body':'b'}").andExpect(status().isForbidden());
        json(teacher, "/automation", "{'enabled':true}").andExpect(status().isForbidden());
        json(teacher, "/oauth/exchange-code", "{'code':'c'}").andExpect(status().isForbidden());
        call(teacher, get("/api/email/oauth/connect-url?redirectUri=http://localhost:5173/oauth/gmail-callback")).andExpect(status().isForbidden());
        json(teacher, "/send-raw", "{'recipientEmail':'x@outside.test','content':'hi'}").andExpect(status().isForbidden());
        json(teacher, "/send-raw", "{'recipientEmail':'" + address("N290003") + "','content':'hi'}").andExpect(status().isForbidden());
        json(teacher, "/send-student-report", report("N290003", "")).andExpect(status().isForbidden());
        json(teacher, "/send-student-report", report("N290001", "'recipientEmail':'" + address("N290002") + "'")).andExpect(status().isForbidden());
        json(teacher, "/test-report", "{'studentId':'N290001','week':'1','testRecipientEmail':'x@outside.test'}").andExpect(status().isForbidden());
        json(teacher, "/send-batch", batch("'N290003'", false)).andExpect(status().isBadRequest());
        assertThat(sent).isEmpty();

        json(teacher, "/send-raw", "{'recipientEmail':'" + address("N290001") + "','content':'hi'}").andExpect(status().isOk());
        json(admin, "/send", "{'to':'x@outside.test','subject':'s','body':'b'}").andExpect(status().isOk());
        assertThat(sent).hasSize(2);
    }

    @Test
    void historyAndNumbersBelongToTheSender() throws Exception {
        json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isOk());
        long id = jdbc.queryForObject("SELECT r.id FROM email_batch_recipients r WHERE r.student_id='N290001'", Long.class);
        long batch = jdbc.queryForObject("SELECT batch_id FROM email_batch_recipients WHERE id=?", Long.class, id);
        call(teacher, get("/api/email/history?page=0")).andExpect(jsonPath("$.totalItems").value(1));
        call(admin, get("/api/email/history?page=0&query=N29000")).andExpect(jsonPath("$.totalItems").value(1));
        call(stranger, get("/api/email/history?page=0")).andExpect(jsonPath("$.totalItems").value(0));
        call(stranger, get("/api/email/history")).andExpect(jsonPath("$.length()").value(0));
        call(stranger, get("/api/email/batches")).andExpect(jsonPath("$.length()").value(0));
        call(stranger, get("/api/email/batches/" + batch)).andExpect(status().isForbidden());
        call(stranger, post("/api/email/batches/" + batch + "/retry")).andExpect(status().isForbidden());
        call(stranger, post("/api/email/retry/" + id)).andExpect(status().isForbidden());
        call(stranger, get("/api/email/statistics")).andExpect(jsonPath("$.successfullySent").value(0));
        call(teacher, get("/api/email/statistics")).andExpect(jsonPath("$.successfullySent").value(1));
    }

    @Test
    void theOfficialAddressIsUsedAndRepeatsNeedConfirmation() throws Exception {
        json(teacher, "/test-report", "{'studentId':'N290001','week':'1','testRecipientEmail':'" + teacher.getEmail() + "'}").andExpect(status().isOk());
        json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isOk()); // a test is not a delivery
        assertThat(sent.get(1).getTo()).isEqualTo(address("N290001"));
        json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isConflict());
        json(teacher, "/send-student-report", report("N290001", "'forceResend':true")).andExpect(status().isOk());

        // The same week one year earlier is a different report.
        evaluation("N290001", course, SESSION - 1);
        json(admin, "/send-student-report", "{'studentId':'N290001','week':'1','semester':" + SEMESTER + ",'sessionYear':" + (SESSION - 1) + "}").andExpect(status().isOk());

        // Nobody's address is made up.
        evaluation("N290009", null, SESSION);
        json(admin, "/send-student-report", report("N290009", "")).andExpect(status().isBadRequest());
    }

    @Test
    void previewShowsRealClassesAndOnlyTheTeachersStudents() throws Exception {
        String all = "{'week':'Week 1','year':'ALL','branch':'ALL','section':'ALL'}";
        json(teacher, "/batch/preview", all).andExpect(jsonPath("$.recipients.length()").value(2))
                .andExpect(jsonPath("$.recipients[0].branch").value("CHEM")).andExpect(jsonPath("$.recipients[0].section").value("1"));
        json(admin, "/batch/preview", "{'week':'1','branch':'CHEM','section':'2'}").andExpect(jsonPath("$.recipients.length()").value(1))
                .andExpect(jsonPath("$.recipients[0].studentId").value("N290003"));
        json(admin, "/batch/preview", "{'week':'1','branch':'CHEM','sessionYear':" + (SESSION - 1) + "}").andExpect(jsonPath("$.recipients.length()").value(0));
    }

    @Test
    void aBatchNeedsASelectionAndOneFailureDoesNotHideTheRest() throws Exception {
        json(teacher, "/send-batch", batch("", false)).andExpect(status().isBadRequest());
        failFor = address("N290001");
        json(teacher, "/send-batch", batch("'N290001','N290002'", false)).andExpect(status().isAccepted());
        until(() -> state("N290001").equals("FAILED") && state("N290002").equals("SENT"));
        long batch = jdbc.queryForObject("SELECT MAX(id) FROM email_batches WHERE created_by=?", Long.class, teacher.getEmail());
        call(teacher, get("/api/email/batches/" + batch)).andExpect(jsonPath("$.status").value("PARTIALLY_FAILED"))
                .andExpect(jsonPath("$.sentCount").value(1)).andExpect(jsonPath("$.failedCount").value(1));
        call(teacher, get("/api/email/history?page=0&failedOnly=true"))
                .andExpect(jsonPath("$.items[0].errorMessage").value("The email address was not accepted."));

        failFor = "";
        json(teacher, "/send-batch", batch("'N290002'", false)).andExpect(status().isConflict());
        call(teacher, post("/api/email/batches/" + batch + "/retry")).andExpect(status().isOk());
        until(() -> state("N290001").equals("SENT"));
        assertThat(sent).extracting(EmailSendRequest::getTo).containsExactly(address("N290002"), address("N290001"));
        call(teacher, get("/api/email/batches/" + batch)).andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void aFailedSingleEmailStaysInTheHistoryAndCanBeRetried() throws Exception {
        failFor = address("N290001");
        json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isBadGateway());
        assertThat(state("N290001")).isEqualTo("FAILED");
        failFor = "";
        long id = jdbc.queryForObject("SELECT id FROM email_batch_recipients WHERE student_id='N290001'", Long.class);
        call(teacher, post("/api/email/retry/" + id)).andExpect(jsonPath("$.status").value("SENT")).andExpect(jsonPath("$.retryCount").value(1));
        call(teacher, post("/api/email/retry/" + id)).andExpect(status().isConflict());
        assertThat(sent).hasSize(1);
    }

    @Test
    void simultaneousClicksSendOnce() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) {
                pool.submit(() -> {
                    go.await();
                    return json(teacher, "/send-student-report", report("N290001", ""));
                });
            }
            go.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(sent).hasSize(1);
    }

    @Test
    void interruptedWorkIsResumedOrReportedButNeverSentTwice() throws Exception {
        failFor = address("N290001");
        json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isBadGateway());
        failFor = "";
        // A waiting report is picked up after a restart.
        jdbc.update("UPDATE email_batch_recipients SET status='PENDING', claim_key='test' WHERE student_id='N290001'");
        jdbc.update("UPDATE email_batches SET created_at=created_at - INTERVAL 1 HOUR WHERE created_by=?", teacher.getEmail());
        worker.resume();
        assertThat(state("N290001")).isEqualTo("SENT");
        worker.resume();
        assertThat(sent).hasSize(1);
        // One that stopped while Gmail was working may have arrived, so it is not sent again automatically.
        jdbc.update("UPDATE email_batch_recipients SET status='SENDING', sent_at=sent_at - INTERVAL 1 HOUR WHERE student_id='N290001'");
        worker.resume();
        assertThat(state("N290001")).isEqualTo("FAILED");
        assertThat(sent).hasSize(1);
        // Waiting records from the previous version are left alone.
        jdbc.update("UPDATE email_batch_recipients SET status='PENDING', claim_key=NULL WHERE student_id='N290001'");
        worker.resume();
        assertThat(sent).hasSize(1);
    }

    @Test
    void theDailyLimitStopsWholeBatches() throws Exception {
        ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 1);
        try {
            json(teacher, "/send-batch", batch("'N290001','N290002'", false)).andExpect(status().isTooManyRequests());
            assertThat(sent).isEmpty();
            json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isOk());
            json(teacher, "/send-student-report", report("N290002", "")).andExpect(status().isTooManyRequests());
        } finally {
            ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 300);
        }
    }

    @Test
    void uploadedArchivesReachOnlyTheRightStudents() throws Exception {
        byte[] zip = zip("reports/N290001_report.html", "<html>one</html>", "N290003.html", "<html>three</html>", "../N290002.html", "<html>x</html>",
                "N290001_data.json", "{}", "nobody.html", "<html></html>", "run.exe", "MZ");
        upload(teacher, "/parse", zip).andExpect(jsonPath("$.totalReports").value(1))
                .andExpect(jsonPath("$.reports[0].studentId").value("N290001"))
                .andExpect(jsonPath("$.reports[0].email").value(address("N290001")))
                .andExpect(jsonPath("$.reports[0].companionFiles.length()").value(1));
        upload(admin, "/parse", zip).andExpect(jsonPath("$.totalReports").value(2));
        upload(teacher, "/parse", "not a zip".getBytes()).andExpect(status().isBadRequest());
        upload(teacher, "/parse", zip("N290001.html", "a", "x/N290001_b.html", "b")).andExpect(status().isBadRequest());

        upload(teacher, "/send", zip).andExpect(status().isBadRequest()); // nobody selected
        upload(teacher, "/send", zip, "selectedStudentIds", "N290003").andExpect(status().isBadRequest());
        upload(teacher, "/send", zip, "selectedStudentIds", "N290001", "targetOverrideEmail", "x@outside.test").andExpect(status().isForbidden());
        assertThat(sent).isEmpty();
        upload(teacher, "/send", zip, "selectedStudentIds", "N290001").andExpect(jsonPath("$.successfulCount").value(1));
        assertThat(sent).singleElement().satisfies(m -> {
            assertThat(m.getTo()).isEqualTo(address("N290001"));
            assertThat(m.getAttachments()).hasSize(2);
        });
        failFor = address("N290003");
        upload(admin, "/send", zip, "selectedStudentIds", "N290001", "selectedStudentIds", "N290003")
                .andExpect(jsonPath("$.successfulCount").value(1)).andExpect(jsonPath("$.failedCount").value(1));
        assertThat(state("N290003")).isEqualTo("FAILED");
    }

    @Test
    void automationFollowsEverySavedFilter() {
        EmailAutomationConfig config = automation.save(EmailAutomationConfig.builder().enabled(true).branch("CHEM").academicYear("E2")
                .section("1").week("Week 1").semester(SEMESTER).sessionYear(SESSION).courseId(course).build());
        saved("N290003", SEMESTER, SESSION, otherCourse);
        saved("N290001", 3 - SEMESTER, SESSION, course);
        saved("N290001", SEMESTER, SESSION - 1, course);
        for (Runnable change : List.<Runnable>of(() -> config.setSection("2"), () -> config.setBranch("CSE"), () -> config.setAcademicYear("E3"),
                () -> config.setWeek("Week 2"), () -> config.setEnabled(false))) {
            change.run();
            automation.save(config);
            saved("N290001", SEMESTER, SESSION, course);
            config.setSection("1");
            config.setBranch("CHEM");
            config.setAcademicYear("E2");
            config.setWeek("Week 1");
            config.setEnabled(true);
        }
        assertThat(sent).isEmpty();
        automation.save(config);
        saved("N290001", SEMESTER, SESSION, course);
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(sent).singleElement().satisfies(m -> assertThat(m.getTo()).isEqualTo(address("N290001")));
    }

    @Test
    void onlyAReviewedReportIsSentAutomatically() throws Exception {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        var feedback = com.selva.authportal.dto.TeacherFeedbackRequest.builder().studentId("N290001").week("Week 1").semester(SEMESTER)
                .sessionYear(SESSION).courseId(course).feedbackText("not finished");
        evaluations.saveFeedback(feedback.reviewed(false).build(), teacher.getEmail());
        Thread.sleep(600);
        assertThat(sent).isEmpty();
        evaluations.saveFeedback(feedback.reviewed(true).feedbackText("final").build(), teacher.getEmail());
        until(() -> sent.size() == 1);
        assertThat(sent.getFirst().getTo()).isEqualTo(address("N290001"));
    }

    @Test
    void anAutomaticEmailThatCannotBeSentLeavesARecord() {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        when(mail.isConfigured()).thenReturn(false);
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(jdbc.queryForList("SELECT details FROM audit_events WHERE action='AUTOMATIC_EMAIL_FAILED' AND target_id='N290001'", String.class))
                .singleElement().asString().contains("Email is not set up").doesNotContain("@");
        jdbc.update("DELETE FROM audit_events WHERE action='AUTOMATIC_EMAIL_FAILED'");
    }

    private java.util.Map<String, Object> queued(String student) {
        return jdbc.queryForMap("SELECT id,state,active,attempts,message,next_ms FROM email_automation_queue WHERE student_id=? ORDER BY id DESC LIMIT 1", student);
    }

    private void due() {
        jdbc.update("UPDATE email_automation_queue SET next_ms=0 WHERE state='WAITING'");
        ReflectionTestUtils.invokeMethod(automatic, "sendDue");
    }

    @Test
    void aTemporaryFailureIsRepeatedAFewTimesAndThenLeftForAPerson() throws Exception {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        when(mail.sendEmail(any(EmailSendRequest.class))).thenThrow(new EmailDeliveryException("Gmail could not send the email. Try again later.", null, true));
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(queued("N290001")).containsEntry("state", "WAITING").containsEntry("attempts", 1);
        assertThat((Long) queued("N290001").get("next_ms")).isGreaterThan(System.currentTimeMillis() + 60_000);
        ReflectionTestUtils.invokeMethod(automatic, "sendDue"); // not due yet
        assertThat(queued("N290001")).containsEntry("attempts", 1);
        due();
        due();
        due();
        assertThat(queued("N290001")).containsEntry("state", "FAILED").containsEntry("attempts", 3).containsEntry("active", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='AUTOMATIC_EMAIL_FAILED'", Integer.class)).isEqualTo(1);
        // The administrator sees it and lets it be repeated, once.
        org.mockito.Mockito.doAnswer(call -> {
            sent.add(call.getArgument(0));
            return EmailSendResult.builder().success(true).messageId("<again>").build();
        }).when(mail).sendEmail(any(EmailSendRequest.class));
        String path = "/automation/queue";
        call(teacher, get("/api/email" + path)).andExpect(status().isForbidden());
        call(admin, get("/api/email" + path)).andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].state").value("FAILED"));
        String retry = "/api/email" + path + "/" + queued("N290001").get("id") + "/retry";
        call(teacher, post(retry)).andExpect(status().isForbidden());
        call(admin, post(retry)).andExpect(status().isAccepted());
        until(() -> "DONE".equals(queued("N290001").get("state")));
        call(admin, post(retry)).andExpect(status().isConflict());
        assertThat(sent).hasSize(1);
    }

    @Test
    void aPermanentFailureAndAMissingAddressAreNotRepeated() {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        failFor = address("N290001");
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(queued("N290001")).containsEntry("state", "FAILED").containsEntry("message", "The email address was not accepted.");
        saved("N290001", 3 - SEMESTER, SESSION, course); // no report in that term
        assertThat(queued("N290001").get("state")).isIn("SKIPPED", "FAILED");
        saved("N290002", SEMESTER, SESSION, course); // one failure does not stop the others
        assertThat(sent).hasSize(1);
        saved("N290002", SEMESTER, SESSION, course);
        assertThat(queued("N290002")).containsEntry("state", "SKIPPED").containsEntry("message", "This report was already sent.");
        assertThat(sent).hasSize(1);
    }

    @Test
    void aFullQueueARestartAndSimultaneousWorkersNeitherLoseNorRepeatAnEmail() throws Exception {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        // Full queue: the feedback is saved, the email waits.
        var release = new CountDownLatch(1);
        int tasks = 0;
        try {
            while (tasks < 500) {
                emailBatchExecutor.execute(() -> { try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
                tasks++;
            }
        } catch (org.springframework.core.task.TaskRejectedException expected) {
            assertThat(tasks).isPositive();
        }
        evaluations.saveFeedback(com.selva.authportal.dto.TeacherFeedbackRequest.builder().studentId("N290001").week("Week 1").semester(SEMESTER)
                .sessionYear(SESSION).courseId(course).feedbackText("final").reviewed(true).build(), teacher.getEmail());
        assertThat(jdbc.queryForObject("SELECT feedback_text FROM teacher_feedbacks WHERE student_id='N290001'", String.class)).isEqualTo("final");
        assertThat(queued("N290001")).containsEntry("state", "WAITING").extractingByKey("message").asString().contains("busy");
        release.countDown();
        until(() -> emailBatchExecutor.getThreadPoolExecutor().getQueue().isEmpty());
        // Several workers at once: one email.
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) pool.submit(() -> ReflectionTestUtils.invokeMethod(automatic, "sendDue"));
        }
        assertThat(sent).hasSize(1);
        assertThat(queued("N290001")).containsEntry("state", "DONE");

        // Restart before anything was sent: it waits again and is sent once.
        reviewed("N290002", SEMESTER, SESSION, course);
        automatic.store(new FeedbackSavedEvent("N290002", "Week 1", SEMESTER, SESSION, course));
        automatic.store(new FeedbackSavedEvent("N290002", "Week 1", SEMESTER, SESSION, course)); // a second save adds nothing
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_automation_queue WHERE student_id='N290002'", Integer.class)).isEqualTo(1);
        jdbc.update("UPDATE email_automation_queue SET state='RUNNING',attempts=1,updated_ms=0 WHERE student_id='N290002'");
        automatic.resume();
        assertThat(queued("N290002")).containsEntry("state", "DONE");
        assertThat(sent).hasSize(2);
        // Restart after it was sent, but before that was noted: it is not sent again.
        jdbc.update("UPDATE email_automation_queue SET state='RUNNING',active=1,updated_ms=0 WHERE student_id='N290002'");
        automatic.resume();
        assertThat(queued("N290002")).containsEntry("state", "DONE");
        // Restart while Gmail was working: a person decides.
        jdbc.update("UPDATE email_automation_queue SET state='RUNNING',active=1,updated_ms=0 WHERE student_id='N290002'");
        jdbc.update("UPDATE email_batch_recipients SET status='SENDING',sent_at='2020-01-01' WHERE student_id='N290002'");
        automatic.resume();
        assertThat(queued("N290002")).containsEntry("state", "FAILED").extractingByKey("message").asString().contains("may have arrived");
        assertThat(sent).hasSize(2);
    }

    @Test
    void waitingForAnotherDayNeverUsesUpTheAttempts() {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 0);
        try {
            saved("N290001", SEMESTER, SESSION, course);
            for (int day = 0; day < 5; day++) due();
        } finally {
            ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 300);
        }
        assertThat(queued("N290001")).containsEntry("state", "WAITING").containsEntry("attempts", 0);
        due();
        assertThat(sent).hasSize(1);
    }

    @Test
    void aWithdrawnReviewStopsTheWaitingEmail() {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        reviewed("N290001", SEMESTER, SESSION, course);
        automatic.store(new FeedbackSavedEvent("N290001", "Week 1", SEMESTER, SESSION, course));
        evaluations.saveFeedback(com.selva.authportal.dto.TeacherFeedbackRequest.builder().studentId("N290001").week("Week 1").semester(SEMESTER)
                .sessionYear(SESSION).courseId(course).feedbackText("needs a correction").reviewed(false).build(), teacher.getEmail());
        due();
        assertThat(sent).isEmpty();
        assertThat(queued("N290001")).containsEntry("state", "SKIPPED").extractingByKey("message").asString().contains("withdrawn");
    }

    @Test
    void anEmailThatIsBeingSentElsewhereIsWaitedForAndNeverRepeatedBlindly() throws Exception {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(sent).hasSize(1);
        jdbc.update("UPDATE email_batch_recipients SET status='SENDING',sent_at=NOW() WHERE student_id='N290001'");
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(queued("N290001")).containsEntry("state", "WAITING").extractingByKey("message").asString().contains("another way");
        // The other email was interrupted and may have arrived: a person decides.
        jdbc.update("UPDATE email_batch_recipients SET sent_at='2020-01-01' WHERE student_id='N290001'");
        deliveries.closeInterrupted();
        due();
        assertThat(sent).hasSize(1);
        assertThat(queued("N290001")).containsEntry("state", "FAILED").extractingByKey("message").asString().contains("may have arrived");
        automatic.retry((Long) queued("N290001").get("id"));
        until(() -> "DONE".equals(queued("N290001").get("state")));
        assertThat(sent).hasSize(2);
    }

    @Test
    void anEmailThatWasSentButNotRecordedIsNotRepeated() {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        // The answer of Gmail is too long for its column, so storing the result fails after sending.
        org.mockito.Mockito.doAnswer(call -> {
            sent.add(call.getArgument(0));
            return EmailSendResult.builder().success(true).messageId("x".repeat(70_000)).build();
        }).when(mail).sendEmail(any(EmailSendRequest.class));
        saved("N290001", SEMESTER, SESSION, course);
        assertThat(queued("N290001")).containsEntry("state", "FAILED").extractingByKey("message").asString().contains("could not be recorded");
        due();
        assertThat(sent).hasSize(1);
    }

    @Test
    void feedbackThatTheDatabaseUndidIsNotReportedAsSaved() {
        var broken = org.mockito.Mockito.mock(NamedParameterJdbcTemplate.class);
        when(broken.update(any(String.class), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
                .thenThrow(new org.springframework.dao.CannotAcquireLockException("deadlock"));
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        var queue = new com.selva.authportal.service.AutomaticEmails(broken, automation, null, null, null, null, null);
        assertThatThrownBy(() -> queue.store(new FeedbackSavedEvent("N290001", "Week 1", SEMESTER, SESSION, course)))
                .isInstanceOf(org.springframework.dao.PessimisticLockingFailureException.class);
    }

    @Test
    void theDailyLimitDelaysAnAutomaticEmail() {
        automation.save(EmailAutomationConfig.builder().enabled(true).build());
        ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 0);
        try {
            saved("N290001", SEMESTER, SESSION, course);
        } finally {
            ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 300);
        }
        assertThat(sent).isEmpty();
        assertThat(queued("N290001")).containsEntry("state", "WAITING").containsEntry("message", "Today's email limit is reached.");
        due();
        assertThat(sent).hasSize(1);
    }

    @Test
    void aRepetitionSkipsReportsThatArrivedMeanwhileAndChecksTheClassAgain() throws Exception {
        failFor = address("N290001");
        json(teacher, "/send-batch", batch("'N290001'", false)).andExpect(status().isAccepted());
        until(() -> state("N290001").equals("FAILED"));
        long id = jdbc.queryForObject("SELECT id FROM email_batch_recipients WHERE student_id='N290001'", Long.class);
        long batch = jdbc.queryForObject("SELECT batch_id FROM email_batch_recipients WHERE id=?", Long.class, id);
        failFor = "";

        jdbc.update("DELETE FROM academic_lab_faculty WHERE faculty_id=?", teacher.getId());
        call(teacher, post("/api/email/batches/" + batch + "/retry")).andExpect(status().isForbidden());
        assertThat(state("N290001")).isEqualTo("FAILED");

        json(admin, "/send-student-report", report("N290001", "")).andExpect(status().isOk());
        jdbc.update("UPDATE email_batches SET session_year=NULL, semester=NULL WHERE id=?", batch); // as made by the old version
        call(admin, post("/api/email/batches/" + batch + "/retry")).andExpect(status().isConflict());
        call(admin, post("/api/email/retry/" + id)).andExpect(status().isConflict());
        assertThat(sent).hasSize(1);
    }

    @Test
    void aLongUploadIsNotCalledInterruptedWhileItIsStillSending() {
        var now = java.sql.Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO email_batches(kind,subject,created_by,week,status,created_at) VALUES ('ZIP','ZIP',?,'Week 1','PROCESSING',?)",
                teacher.getEmail(), java.sql.Timestamp.from(Instant.now().minus(Duration.ofHours(1))));
        long batch = jdbc.queryForObject("SELECT MAX(id) FROM email_batches WHERE kind='ZIP'", Long.class);
        jdbc.update("INSERT INTO email_batch_recipients(batch_id,student_id,email,status,sent_at) VALUES (?,'N290001','a@example.test','SENT',?),(?,'N290002','b@example.test','PENDING',NULL)", batch, now, batch);
        worker.resume();
        assertThat(state("N290002")).isEqualTo("PENDING");
        jdbc.update("UPDATE email_batch_recipients SET sent_at=sent_at - INTERVAL 30 MINUTE WHERE batch_id=? AND status='SENT'", batch);
        worker.resume();
        assertThat(state("N290002")).isEqualTo("FAILED");
        assertThat(state("N290001")).isEqualTo("SENT");
    }

    @Test
    void abandonedRecordsOfTheOldVersionNeitherBlockTheLimitNorCountAsSent() throws Exception {
        failFor = address("N290001");
        json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isBadGateway());
        failFor = "";
        jdbc.update("UPDATE email_batch_recipients SET status='PENDING', claim_key=NULL WHERE student_id='N290001'");
        ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 1);
        try {
            json(teacher, "/send-student-report", report("N290001", "")).andExpect(status().isOk());
        } finally {
            ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 300);
        }
    }

    @Test
    void theLastPlaceOfTheDayIsGivenOnlyOnce() throws Exception {
        ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 1);
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (String student : List.of("N290001", "N290002")) {
                pool.submit(() -> {
                    go.await();
                    return json(teacher, "/send-student-report", report(student, ""));
                });
            }
            go.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            ReflectionTestUtils.setField(deliveries, "dailyLimitPerSender", 300);
        }
        assertThat(sent).hasSize(1);
    }

    @Test
    void anOldBatchWithoutATermKeepsTheTermInWhichItWasSent() {
        var old = com.selva.authportal.model.EmailBatch.builder().week("Week 1").provider("all")
                .createdAt(Instant.parse("2025-02-10T06:00:00Z")).build();
        com.selva.authportal.dto.StudentReportEmailRequest request = ReflectionTestUtils.invokeMethod(EmailWorker.class, "request", old,
                com.selva.authportal.model.EmailBatchRecipient.builder().studentId("N290001").build());
        assertThat(request.getSessionYear()).isEqualTo(2024);
        assertThat(request.getSemester()).isEqualTo(2);
    }

    // --- helpers --------------------------------------------------------------------------------

    private void saved(String student, int semester, int session, Long subject) {
        reviewed(student, semester, session, subject);
        automatic.store(new FeedbackSavedEvent(student, "Week 1", semester, session, subject));
        ReflectionTestUtils.invokeMethod(automatic, "sendDue");
    }

    /** The finished feedback that every automatic email belongs to. */
    private void reviewed(String student, int semester, int session, Long subject) {
        jdbc.update("DELETE FROM teacher_feedbacks WHERE student_id=? AND semester=? AND session_year=? AND course_id<=>?", student, semester, session, subject);
        jdbc.update("INSERT INTO teacher_feedbacks(student_id,week,semester,session_year,course_id,reviewed,feedback_text,created_at,updated_at) VALUES (?,'Week 1',?,?,?,1,'final',NOW(),NOW())",
                student, semester, session, subject);
    }

    private String address(String student) {
        return jdbc.queryForObject("SELECT email FROM student_roster WHERE student_id=?", String.class, student);
    }

    private String state(String student) {
        return jdbc.queryForObject("SELECT status FROM email_batch_recipients WHERE student_id=? ORDER BY id DESC LIMIT 1", String.class, student);
    }

    private static String report(String student, String more) {
        return "{'studentId':'" + student + "','week':'Week 1'" + (more.isEmpty() ? "" : "," + more) + "}";
    }

    private static String batch(String students, boolean again) {
        return "{'week':'Week 1','selectedStudentIds':[" + students + "],'forceResend':" + again + "}";
    }

    private <B extends AbstractMockHttpServletRequestBuilder<B>> ResultActions call(User user, AbstractMockHttpServletRequestBuilder<B> request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateToken(user)));
    }

    private ResultActions json(User user, String path, String body) throws Exception {
        return call(user, post("/api/email" + path).contentType(MediaType.APPLICATION_JSON).content(body.replace('\'', '"')));
    }

    private ResultActions upload(User user, String path, byte[] zip, String... params) throws Exception {
        var request = multipart("/api/email/reports-zip" + path).file(new MockMultipartFile("file", "r.zip", "application/zip", zip));
        request.param("week", "Week 1");
        for (int i = 0; i < params.length; i += 2) request.param(params[i], params[i + 1]);
        return call(user, request);
    }

    private static byte[] zip(String... files) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < files.length; i += 2) {
                zip.putNextEntry(new ZipEntry(files[i]));
                zip.write(files[i + 1].getBytes());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static void until(BooleanSupplier done) throws InterruptedException {
        Instant end = Instant.now().plus(Duration.ofSeconds(20));
        while (!done.getAsBoolean()) {
            assertThat(Instant.now()).as("finished in time").isBefore(end);
            Thread.sleep(50);
        }
    }
}
