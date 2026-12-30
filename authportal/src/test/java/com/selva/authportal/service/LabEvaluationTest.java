package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.model.*;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import java.time.Instant;
import java.util.*;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="RGUKT_WORKER_TOKEN="+LabEvaluationTest.KEY)
@Transactional
class LabEvaluationTest {
    static final String KEY="test-workstation-no-real-token-only-0001";
    @Autowired LabEvaluationService service;
    @Autowired UserRepository users;
    @Autowired WebApplicationContext app;
    @Autowired ObjectMapper json;
    @MockitoBean EmailService email;
    @MockitoBean AiExportService exports;

    private User account(String name,Role role){
        return users.saveAndFlush(User.builder().name(name).role(role).email(name+"@example.invalid")
                .authProvider(AuthProvider.LOCAL).enabled(true).build());
    }

    @Test void adminFlow() throws Exception {
        var mvc=MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        var admin=account("lab-queue-owner",Role.ADMIN);
        var principal=new CustomUserDetails(admin);
        var other=account("lab-queue-other",Role.ADMIN);
        String url="/api/academics/ai-evaluations",worker="/api/analysis-worker";
        mvc.perform(get(url).with(user("student").roles("STUDENT"))).andExpect(status().isForbidden());
        mvc.perform(get(url).with(user("faculty").roles("TEACHER"))).andExpect(status().isForbidden());
        mvc.perform(post(worker+"/claim").with(user(principal))).andExpect(status().isForbidden());
        var work=new AiExportService.WorkRow(42,1,1,"Arrays","",true,true,true,null,1L,
                null,null,1,2,"DS",null,3,"1","CSE","E1",2098,2,null);
        var entry=new AiExportService.StudentExportItem("DEMO",502L,1,1L,false,"submitted",
                false,false,List.of(),List.of(),List.of());
        var snapshot=new AiExportService.ExportSnapshot("test",Instant.now(),"snapshot",null,
                List.of(work),Map.of(),Map.of(42L,List.of(entry)));
        when(exports.prepareDownload(any(),any())).thenReturn(new AiExportService.ExportDescriptor("test.zip",snapshot));
        String config="""
            {"filters":{},"selectedWorkIds":[42],"expectedSnapshotHash":"snapshot",
             "evaluator":"V1","assignments":[{"workId":42,"profile":"data_structures_lab","manual":"Arrays","experimentIds":["E1"]}]}
            """;
        var response=mvc.perform(post(url).with(user(principal)).contentType("application/json").content(config))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String id=json.readTree(response.getContentAsString()).get("id").asText();
        mvc.perform(get(url+"/"+id).with(user(new CustomUserDetails(other)))).andExpect(status().isNotFound());
        var claim=mvc.perform(post(worker+"/claim").header("X-Worker-Token",KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andReturn().getResponse();
        String lease=json.readTree(claim.getContentAsString()).path("lease").asText();
        service.heartbeat(id,lease);
        mvc.perform(post(worker+"/"+id+"/heartbeat").header("X-Worker-Token",KEY)
                .header("X-Job-Lease",lease).contentType("application/json")
                .content("{\"stage\":\"verification\",\"current\":3,\"total\":15}"))
                .andExpect(status().isOk());
        assertThat(service.detail(admin,id).get("message")).isEqualTo("Verifying question 3 of 15");
        assertThatThrownBy(() -> service.heartbeat(id,"other",null))
                .isInstanceOf(LabEvaluationService.LeaseExpired.class);
        assertThatThrownBy(()->service.download(id,"wrong")).isInstanceOf(LabEvaluationService.LeaseExpired.class);
        service.download(id,lease);
        var dims=IntStream.rangeClosed(1,5).mapToObj(i->Map.of("id","D"+i,"score",18)).toList();
        Map<String,Object> draft=Map.of("status","provisional","student",Map.of("id","DEMO"),
                "inputs_summary",Map.of("lab_profile","data_structures_lab","execution_verified",false),
                "faculty_view",Map.of("experiments",List.of(Map.of("experiment_id","E1","marks",Map.of("total",90,"dimensions",dims)))));
        var bad=new LabEvaluationService.Result(42L,"DEMO",502L,2,"DRAFT","",draft);
        assertThatThrownBy(()->service.complete(id,lease,new LabEvaluationService.ResultBatch(List.of(bad))))
                .isInstanceOf(IllegalArgumentException.class);
        var result=new LabEvaluationService.Result(42L,"DEMO",502L,1,"DRAFT","",draft);
        var body=json.writeValueAsString(new LabEvaluationService.ResultBatch(List.of(result)));
        when(email.isConfigured()).thenReturn(true);
        when(email.sendEmail(anyString(),anyString(),anyString())).thenReturn(EmailSendResult.builder().success(true).build());
        for (int code : List.of(200,409)){
            mvc.perform(post(worker+"/"+id+"/complete").header("X-Worker-Token",KEY)
                    .header("X-Job-Lease",lease).contentType("application/json").content(body)).andExpect(status().is(code));
        }
        mvc.perform(get(url+"/"+id).with(user(principal))).andExpect(status().isOk())
                .andExpect(jsonPath("$.canRetry").value(false)).andExpect(jsonPath("$.totalStudents").value(1))
                .andExpect(jsonPath("$.results[0].studentId").value("DEMO")).andExpect(jsonPath("$.notification").value("SENT"));
        mvc.perform(get(url+"/student-statuses?workId=42").with(user(principal)))
                .andExpect(jsonPath("$.statuses.DEMO.status").value("EVALUATED")).andExpect(jsonPath("$.statuses.DEMO.marks[0]").value(90));
        mvc.perform(get(url+"/student-statuses?workId=42").with(user(new CustomUserDetails(other))))
                .andExpect(jsonPath("$.statuses.DEMO").doesNotExist());
        mvc.perform(get(url).with(user(principal))).andExpect(jsonPath("$[0].results").doesNotExist())
                .andExpect(jsonPath("$[0].reportCount").value(1));
        // Finished work may be evaluated again on purpose.
        mvc.perform(post(url).with(user(principal)).contentType("application/json").content(config)).andExpect(status().isAccepted());
        verify(email,times(1)).sendEmail(eq(admin.getEmail()),anyString(),argThat(text->!text.contains("DEMO")));
        verify(email).isConfigured();
        verifyNoMoreInteractions(email);
    }

    @Test void demotedOrDisabledOwnersNeverReceiveMail() {
        User person=account("lab-queue-demoted",Role.TEACHER);
        assertThat(service.notifyOwner(person.getId(),1)).isEqualTo("NOT_SENT");
        person.setRole(Role.ADMIN);
        person.setEnabled(false);
        users.saveAndFlush(person);
        assertThat(service.notifyOwner(person.getId(),1)).isEqualTo("NOT_SENT");
        verifyNoInteractions(email);
        assertThatThrownBy(()->service.list(person)).isInstanceOf(AccessDeniedException.class);
    }

    @Test void studentLevelSelectionFiltersArchiveRejectsEmptyAndPreventsDuplicates() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        var admin = account("lab-sel-owner", Role.ADMIN);
        var principal = new CustomUserDetails(admin);
        var work = new AiExportService.WorkRow(42, 1, 1, "Arrays", "", true, true, true, null, 1L,
                null, null, 1, 2, "DS", null, 3, "1", "CSE", "E1", 2098, 2,null);
        var s1 = new AiExportService.StudentExportItem("S001", 601L, 1, 1L, false, "submitted",
                false, false, List.of(), List.of(), List.of());
        var s2 = new AiExportService.StudentExportItem("S002", 602L, 1, 1L, false, "submitted",
                false, false, List.of(), List.of(), List.of());
        var snapshot = new AiExportService.ExportSnapshot("test-sel", Instant.now(), "snap-sel", null,
                List.of(work), Map.of(), Map.of(42L, List.of(s1, s2)));
        when(exports.prepareDownload(any(), any())).thenReturn(new AiExportService.ExportDescriptor("sel.zip", snapshot));

        // Empty selectedStudents must be rejected (never interpreted as all students)
        String emptyReq = """
            {"filters":{},"selectedWorkIds":[42],"selectedStudents":[],
             "evaluator":"V1","assignments":[{"workId":42,"profile":"data_structures_lab","manual":"Arrays","experimentIds":["E1"]}]}
            """;
        mvc.perform(post("/api/academics/ai-evaluations").with(user(principal))
                .contentType("application/json").content(emptyReq))
                .andExpect(status().isBadRequest());

        // Select ONLY S001 (S002 must NOT be sent to worker archive)
        String oneReq = """
            {"filters":{},"selectedWorkIds":[42],"selectedStudents":[{"workId":42,"studentId":"S001"}],
             "evaluator":"V1","assignments":[{"workId":42,"profile":"data_structures_lab","manual":"Arrays","experimentIds":["E1"]}]}
            """;
        var resp = mvc.perform(post("/api/academics/ai-evaluations").with(user(principal))
                .contentType("application/json").content(oneReq))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.studentCount").value(1))
                .andReturn().getResponse();
        String jobId = json.readTree(resp.getContentAsString()).get("id").asText();

        // Re-queuing S001 while active must return 409 duplicate conflict
        mvc.perform(post("/api/academics/ai-evaluations").with(user(principal))
                .contentType("application/json").content(oneReq))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_ACTIVE_EVALUATION"));

        // Another administrator cannot queue the same work, and sees that it is busy without seeing the report
        var second = new CustomUserDetails(account("lab-sel-second", Role.ADMIN));
        mvc.perform(post("/api/academics/ai-evaluations").with(user(second))
                .contentType("application/json").content(oneReq))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("S001")));
        mvc.perform(get("/api/academics/ai-evaluations/student-statuses?workId=42").with(user(second)))
                .andExpect(jsonPath("$.statuses.S001.status").value("QUEUED")).andExpect(jsonPath("$.statuses.S001.jobId").doesNotExist());

        // Student statuses endpoint shows S001 = QUEUED and does not include S002
        mvc.perform(get("/api/academics/ai-evaluations/student-statuses?workId=42").with(user(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statuses.S001.status").value("QUEUED"))
                .andExpect(jsonPath("$.statuses.S002").doesNotExist());

        // Claim and download verifies streamZip receives ONLY S001 in ExportSnapshot
        var claim = mvc.perform(post("/api/analysis-worker/claim").header("X-Worker-Token", KEY))
                .andExpect(status().isOk()).andReturn().getResponse();
        String lease = json.readTree(claim.getContentAsString()).get("lease").asText();
        var body = service.download(jobId, lease);
        body.writeTo(new java.io.ByteArrayOutputStream());
        var cap = org.mockito.ArgumentCaptor.forClass(AiExportService.ExportSnapshot.class);
        verify(exports).streamZip(cap.capture(), any());
        assertThat(cap.getValue().studentsByWork().get(42L))
                .extracting(AiExportService.StudentExportItem::studentId)
                .containsExactly("S001");

        // A failed job frees the student and can be retried
        service.fail(jobId, lease, "Workstation stopped.");
        mvc.perform(get("/api/academics/ai-evaluations/student-statuses?workId=42").with(user(principal)))
                .andExpect(jsonPath("$.statuses.S001.status").value("FAILED"));
        mvc.perform(get("/api/academics/ai-evaluations").with(user(principal)))
                .andExpect(jsonPath("$[?(@.id=='" + jobId + "')].canRetry").value(true));
        mvc.perform(post("/api/academics/ai-evaluations/" + jobId + "/retry-failed").with(user(principal)))
                .andExpect(status().isAccepted());
    }

    @Test void skippedOnlyJobIsNeedsReviewWhileTechnicalFailureRemainsFailed() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        var admin = account("lab-review-owner", Role.ADMIN);
        var principal = new CustomUserDetails(admin);
        var work = new AiExportService.WorkRow(42, 1, 1, "Python", "", true, true, true, null, 1L,
                null, null, 1, 2, "DSP", null, 3, "1", "CSE", "Week 1", 2098, 2,null);
        var s1 = new AiExportService.StudentExportItem("R001", 701L, 1, 1L, false, "submitted",
                false, false, List.of(), List.of(), List.of());
        var s2 = new AiExportService.StudentExportItem("R002", 702L, 1, 1L, false, "submitted",
                false, false, List.of(), List.of(), List.of());
        var snapshot = new AiExportService.ExportSnapshot("test-rev", Instant.now(), "snap-rev", null,
                List.of(work), Map.of(), Map.of(42L, List.of(s1, s2)));
        when(exports.prepareDownload(any(), any())).thenReturn(new AiExportService.ExportDescriptor("rev.zip", snapshot));
        String req = """
            {"filters":{},"selectedWorkIds":[42],"expectedSnapshotHash":"snap-rev",
             "evaluator":"V1","assignments":[{"workId":42,"profile":"data_science_python_lab","manual":"Manual","experimentIds":["Week 1"]}]}
            """;

        // Case 1: drafts=0, skipped=2, failed=0 -> NEEDS_REVIEW (not FAILED)
        var r1 = mvc.perform(post("/api/academics/ai-evaluations").with(user(principal))
                .contentType("application/json").content(req))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String job1 = json.readTree(r1.getContentAsString()).get("id").asText();
        var c1 = mvc.perform(post("/api/analysis-worker/claim").header("X-Worker-Token", KEY))
                .andExpect(status().isOk()).andReturn().getResponse();
        String lease1 = json.readTree(c1.getContentAsString()).get("lease").asText();
        var skippedOnly = new LabEvaluationService.ResultBatch(List.of(
                new LabEvaluationService.Result(42L, "R001", 701L, 1, "SKIPPED", "Check mapping.", null),
                new LabEvaluationService.Result(42L, "R002", 702L, 1, "SKIPPED", "Unreadable scan.", null)
        ));
        mvc.perform(post("/api/analysis-worker/" + job1 + "/complete").header("X-Worker-Token", KEY)
                .header("X-Job-Lease", lease1).contentType("application/json")
                .content(json.writeValueAsString(skippedOnly)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/academics/ai-evaluations/" + job1).with(user(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
                .andExpect(jsonPath("$.reportCount").value(0))
                .andExpect(jsonPath("$.skipped").value(2))
                .andExpect(jsonPath("$.canRetry").value(false))
                .andExpect(jsonPath("$.notification").value("NOT_SENT"));

        // Case 2: drafts=0, skipped=1, failed=1 -> FAILED with retry enabled
        var r2 = mvc.perform(post("/api/academics/ai-evaluations").with(user(principal))
                .contentType("application/json").content(req))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String job2 = json.readTree(r2.getContentAsString()).get("id").asText();
        var c2 = mvc.perform(post("/api/analysis-worker/claim").header("X-Worker-Token", KEY))
                .andExpect(status().isOk()).andReturn().getResponse();
        String lease2 = json.readTree(c2.getContentAsString()).get("lease").asText();
        var mixedFail = new LabEvaluationService.ResultBatch(List.of(
                new LabEvaluationService.Result(42L, "R001", 701L, 1, "SKIPPED", "Check mapping.", null),
                new LabEvaluationService.Result(42L, "R002", 702L, 1, "FAILED", "Model unavailable.", null)
        ));
        mvc.perform(post("/api/analysis-worker/" + job2 + "/complete").header("X-Worker-Token", KEY)
                .header("X-Job-Lease", lease2).contentType("application/json")
                .content(json.writeValueAsString(mixedFail)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/academics/ai-evaluations/" + job2).with(user(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.canRetry").value(true));
        verifyNoInteractions(email);
    }
}
