package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.dto.*;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.StudentEvaluation;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.StudentEvaluationRepository;
import com.selva.authportal.repository.TeacherFeedbackRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EvaluationServiceTest {

    @Autowired
    private EvaluationService evaluationService;

    @Autowired
    private StudentEvaluationRepository evaluationRepository;

    @Autowired
    private TeacherFeedbackRepository feedbackRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private com.selva.authportal.repository.SubmissionRepository submissionRepository;

    @Autowired
    private com.selva.authportal.repository.UserRepository userRepository;

    @Autowired
    private StorageService storageService;

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @BeforeEach
    void cleanUp() {
        evaluationRepository.deleteAllInBatch();
        feedbackRepository.deleteAllInBatch();
        submissionRepository.deleteAllInBatch();
    }

    private static final String SAMPLE_WEEK_1_JSON = """
            {
              "section_id": "SEC1",
              "week_id": "week-01",
              "students": [
                {
                  "student_id": "N210921",
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 0 / 2 |\\n| Problem Understanding | 0 / 26 |\\n| Logic / Approach Used | 0 / 26 |\\n| Important Variables and Their Purpose | 0 / 26 |\\n| What I Observed | 0 / 26 |\\n| **Total** | **0 / 106** |\\n| **Final Score** | **0.00 / 10** |\\n\\n### Overall Assessment\\n\\nLimited evidence of understanding."
                },
                {
                  "student_id": "N240046",
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 2 / 2 |\\n| Problem Understanding | 16 / 26 |\\n| Logic / Approach Used | 18 / 26 |\\n| Important Variables and Their Purpose | 0 / 26 |\\n| What I Observed | 12 / 26 |\\n| **Total** | **48 / 106** |\\n| **Final Score** | **4.53 / 10** |\\n\\n### Overall Assessment\\n\\nBasic understanding demonstrated."
                },
                {
                  "student_id": "N240081",
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 0 / 2 |\\n| Problem Understanding | 3 / 26 |\\n| Logic / Approach Used | 3 / 26 |\\n| Important Variables and Their Purpose | 0 / 26 |\\n| What I Observed | 3 / 26 |\\n| **Total** | **9 / 106** |\\n| **Final Score** | **0.85 / 10** |\\n\\n### Overall Assessment\\n\\nInsufficient evidence."
                }
              ]
            }
            """;

    private static final String SAMPLE_WEEK_2_JSON = """
            {
              "section_id": "SEC1",
              "week_id": "week-02",
              "students": [
                {
                  "student_id": "N210921",
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 2 / 2 |\\n| Problem Understanding | 20 / 26 |\\n| Logic / Approach Used | 22 / 26 |\\n| Important Variables and Their Purpose | 10 / 26 |\\n| What I Observed | 15 / 26 |\\n| **Total** | **69 / 106** |\\n| **Final Score** | **6.51 / 10** |\\n\\n### Overall Assessment\\n\\nGood progress shown."
                },
                {
                  "student_id": "N240046",
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 2 / 2 |\\n| Problem Understanding | 22 / 26 |\\n| Logic / Approach Used | 24 / 26 |\\n| Important Variables and Their Purpose | 15 / 26 |\\n| What I Observed | 18 / 26 |\\n| **Total** | **81 / 106** |\\n| **Final Score** | **7.64 / 10** |\\n\\n### Overall Assessment\\n\\nSolid report."
                },
                {
                  "student_id": "N240149",
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 1 / 2 |\\n| Problem Understanding | 14 / 26 |\\n| Logic / Approach Used | 16 / 26 |\\n| Important Variables and Their Purpose | 5 / 26 |\\n| What I Observed | 10 / 26 |\\n| **Total** | **46 / 106** |\\n| **Final Score** | **4.34 / 10** |\\n\\n### Overall Assessment\\n\\nSatisfactory work."
                }
              ]
            }
            """;

    @Test
    @DisplayName("Initial JSON upload creates dynamic student rows and week column")
    void testInitialJsonUpload() throws IOException {
        EvaluationUploadResponse uploadResp = evaluationService.processJsonString(SAMPLE_WEEK_1_JSON);
        assertThat(uploadResp.isSuccess()).isTrue();
        assertThat(uploadResp.getProcessedCount()).isEqualTo(3);
        assertThat(uploadResp.getWeeks()).contains("Week 1");

        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();
        assertThat(grid.getWeeks()).containsExactly("Week 1");
        assertThat(grid.getTotalStudents()).isEqualTo(3);
        assertThat(grid.getRows()).hasSize(3);

        // Verify student row contents
        TeacherEvaluationRowDTO row1 = grid.getRows().get(0);
        assertThat(row1.getRNo()).isEqualTo(1);
        assertThat(row1.getStudentId()).isEqualTo("N210921");
        assertThat(row1.getEvaluations()).containsKey("Week 1");

        EvaluationCellDTO cell1 = row1.getEvaluations().get("Week 1");
        assertThat(cell1.getFinalScore()).isEqualTo("0.00 / 10");
        assertThat(cell1.getObjectiveScore()).isEqualTo("0 / 2");
        assertThat(cell1.isReviewed()).isFalse();

        TeacherEvaluationRowDTO row2 = grid.getRows().get(1);
        assertThat(row2.getRNo()).isEqualTo(2);
        assertThat(row2.getStudentId()).isEqualTo("N240046");
        EvaluationCellDTO cell2 = row2.getEvaluations().get("Week 1");
        assertThat(cell2.getFinalScore()).isEqualTo("4.53 / 10");
        assertThat(cell2.getObjectiveScore()).isEqualTo("2 / 2");
        assertThat(cell2.getProblemUnderstandingScore()).isEqualTo("16 / 26");
        assertThat(cell2.getLogicScore()).isEqualTo("18 / 26");
    }

    @Test
    @DisplayName("Multi-week upload dynamically appends columns, populates existing students, and appends new students without row duplicates")
    void testMultiWeekUploadAppendAndPopulate() throws IOException {
        // Upload Week 1 (3 students: N210921, N240046, N240081)
        evaluationService.processJsonString(SAMPLE_WEEK_1_JSON);

        // Upload Week 2 (N210921, N240046, N240149)
        evaluationService.processJsonString(SAMPLE_WEEK_2_JSON);

        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();

        // 1. Dynamic week columns
        assertThat(grid.getWeeks()).containsExactly("Week 1", "Week 2");

        // 2. Exactly 4 unique students (N210921, N240046, N240081, N240149) - NO DUPLICATE ROWS
        assertThat(grid.getTotalStudents()).isEqualTo(4);
        assertThat(grid.getRows()).hasSize(4);

        // Student 1: has both Week 1 and Week 2
        TeacherEvaluationRowDTO row1 = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N210921"))
                .findFirst().orElseThrow();
        assertThat(row1.getEvaluations()).containsKey("Week 1");
        assertThat(row1.getEvaluations()).containsKey("Week 2");
        assertThat(row1.getEvaluations().get("Week 1").getFinalScore()).isEqualTo("0.00 / 10");
        assertThat(row1.getEvaluations().get("Week 2").getFinalScore()).isEqualTo("6.51 / 10");

        // Student 3 (N240081): has Week 1 only
        TeacherEvaluationRowDTO row3 = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N240081"))
                .findFirst().orElseThrow();
        assertThat(row3.getEvaluations()).containsKey("Week 1");
        assertThat(row3.getEvaluations()).doesNotContainKey("Week 2");

        // Student 4 (N240149 - newly appended): has Week 2 only
        TeacherEvaluationRowDTO row4 = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N240149"))
                .findFirst().orElseThrow();
        assertThat(row4.getEvaluations()).doesNotContainKey("Week 1");
        assertThat(row4.getEvaluations()).containsKey("Week 2");
        assertThat(row4.getEvaluations().get("Week 2").getFinalScore()).isEqualTo("4.34 / 10");
    }

    @Test
    @DisplayName("CASE 3: Re-uploading existing (Student ID + Week) replaces evaluation without duplicating row or column")
    void testExistingStudentAndWeekReplacesEvaluation() throws IOException {
        // Upload initial Week 1
        evaluationService.processJsonString(SAMPLE_WEEK_1_JSON);

        // Upload updated Week 1 for N210921 with improved score
        String updatedWeek1Json = """
                {
                  "week_id": "week-01",
                  "students": [
                    {
                      "student_id": "N210921",
                      "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 2 / 2 |\\n| Problem Understanding | 24 / 26 |\\n| Logic / Approach Used | 26 / 26 |\\n| Important Variables and Their Purpose | 20 / 26 |\\n| What I Observed | 20 / 26 |\\n| **Total** | **92 / 106** |\\n| **Final Score** | **9.20 / 10** |\\n\\n### Overall Assessment\\n\\nResubmission verified with excellent improvement."
                    }
                  ]
                }
                """;

        evaluationService.processJsonString(updatedWeek1Json);

        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();

        // Still only 3 students and 1 week column
        assertThat(grid.getTotalStudents()).isEqualTo(3);
        assertThat(grid.getWeeks()).containsExactly("Week 1");

        TeacherEvaluationRowDTO row1 = grid.getRows().get(0);
        assertThat(row1.getStudentId()).isEqualTo("N210921");
        EvaluationCellDTO cell = row1.getEvaluations().get("Week 1");
        assertThat(cell.getFinalScore()).isEqualTo("9.20 / 10");
        assertThat(cell.getObjectiveScore()).isEqualTo("2 / 2");
        assertThat(cell.getTotalScore()).isEqualTo("92 / 106");
    }

    @Test
    @DisplayName("Teacher Feedback is saved per (Student ID + Week) and does NOT modify AI evaluations")
    void testTeacherFeedbackIndependenceAndPersistence() throws IOException {
        evaluationService.processJsonString(SAMPLE_WEEK_1_JSON);
        evaluationService.processJsonString(SAMPLE_WEEK_2_JSON);

        // 1. Save feedback for N210921 + Week 1: Reviewed=Yes, text="Good explanation."
        TeacherFeedbackResponse fb1 = evaluationService.saveFeedback(
                TeacherFeedbackRequest.builder()
                        .studentId("N210921")
                        .week("Week 1")
                        .reviewed(true)
                        .feedbackText("Good explanation.")
                        .build(),
                "teacher@rguktn.ac.in"
        );
        assertThat(fb1.isReviewed()).isTrue();
        assertThat(fb1.getFeedbackText()).isEqualTo("Good explanation.");

        // 2. Save feedback for N210921 + Week 2: Reviewed=No, text="Improve observations."
        TeacherFeedbackResponse fb2 = evaluationService.saveFeedback(
                TeacherFeedbackRequest.builder()
                        .studentId("N210921")
                        .week("Week 2")
                        .reviewed(false)
                        .feedbackText("Improve observations.")
                        .build(),
                "teacher@rguktn.ac.in"
        );
        assertThat(fb2.isReviewed()).isFalse();
        assertThat(fb2.getFeedbackText()).isEqualTo("Improve observations.");

        // 3. Verify single student report retrieves correct separate feedback
        SingleStudentReportResponse reportWeek1 = evaluationService.getStudentReport("N210921", "Week 1");
        assertThat(reportWeek1.isReviewed()).isTrue();
        assertThat(reportWeek1.getFeedbackText()).isEqualTo("Good explanation.");
        assertThat(reportWeek1.getFinalScore()).isEqualTo("0.00 / 10"); // AI evaluation intact

        SingleStudentReportResponse reportWeek2 = evaluationService.getStudentReport("N210921", "Week 2");
        assertThat(reportWeek2.isReviewed()).isFalse();
        assertThat(reportWeek2.getFeedbackText()).isEqualTo("Improve observations.");
        assertThat(reportWeek2.getFinalScore()).isEqualTo("6.51 / 10"); // AI evaluation intact

        // 4. Verify Grid reflects review status
        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();
        TeacherEvaluationRowDTO row = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N210921"))
                .findFirst().orElseThrow();

        assertThat(row.getEvaluations().get("Week 1").isReviewed()).isTrue();
        assertThat(row.getEvaluations().get("Week 2").isReviewed()).isFalse();

        // 5. Update feedback for Week 1
        evaluationService.saveFeedback(
                TeacherFeedbackRequest.builder()
                        .studentId("N210921")
                        .week("Week 1")
                        .reviewed(true)
                        .feedbackText("Updated note after discussion.")
                        .build(),
                "teacher@rguktn.ac.in"
        );

        SingleStudentReportResponse reloaded = evaluationService.getStudentReport("N210921", "Week 1");
        assertThat(reloaded.getFeedbackText()).isEqualTo("Updated note after discussion.");
        // Verify AI score was NEVER altered
        assertThat(reloaded.getFinalScore()).isEqualTo("0.00 / 10");
    }

    @Test
    @DisplayName("Process real sample week-01 JSON with 5 students and verify all scores and section breakdown")
    void testRealSampleWeek01Json() throws Exception {
        var resource = new org.springframework.core.io.ClassPathResource("sample-week-01.json");
        String json = new String(resource.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);

        EvaluationUploadResponse resp = evaluationService.processJsonString(json);
        assertThat(resp.isSuccess()).isTrue();
        assertThat(resp.getProcessedCount()).isEqualTo(5);
        assertThat(resp.getWeeks()).containsExactly("Week 1");

        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();
        assertThat(grid.getTotalStudents()).isEqualTo(5);
        assertThat(grid.getWeeks()).containsExactly("Week 1");

        // Verify N240046
        TeacherEvaluationRowDTO rowN240046 = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N240046"))
                .findFirst().orElseThrow();
        EvaluationCellDTO cell = rowN240046.getEvaluations().get("Week 1");
        assertThat(cell.getFinalScore()).isEqualTo("4.53 / 10");
        assertThat(cell.getObjectiveScore()).isEqualTo("2 / 2");
        assertThat(cell.getProblemUnderstandingScore()).isEqualTo("16 / 26");
        assertThat(cell.getLogicScore()).isEqualTo("18 / 26");
        assertThat(cell.getVariablesScore()).isEqualTo("0 / 26");
        assertThat(cell.getObservationScore()).isEqualTo("12 / 26");
        assertThat(cell.getTotalScore()).isEqualTo("48 / 106");

        // Verify single student report for N240046
        SingleStudentReportResponse report = evaluationService.getStudentReport("N240046", "Week 1");
        assertThat(report.getAssessment()).contains("Basic understanding demonstrated");
        assertThat(report.getSectionId()).isEqualTo("SEC1");
    }

    @Test
    @DisplayName("Delete student report for specific week and all reports for student")
    void testDeleteStudentReportAndAllReports() throws IOException {
        evaluationService.processJsonString(SAMPLE_WEEK_1_JSON);
        evaluationService.processJsonString(SAMPLE_WEEK_2_JSON);

        // Add feedback for N210921 Week 1
        evaluationService.saveFeedback(
                TeacherFeedbackRequest.builder()
                        .studentId("N210921")
                        .week("Week 1")
                        .reviewed(true)
                        .feedbackText("Initial feedback.")
                        .build(),
                "teacher@rguktn.ac.in"
        );

        // Both weeks should exist
        assertThat(evaluationService.getStudentReport("N210921", "Week 1")).isNotNull();
        assertThat(evaluationService.getStudentReport("N210921", "Week 2")).isNotNull();

        // 1. Delete Week 1 report
        evaluationService.deleteStudentReport("N210921", "Week 1");

        // Week 1 should now throw ResourceNotFoundException
        org.junit.jupiter.api.Assertions.assertThrows(
                com.selva.authportal.exception.ResourceNotFoundException.class,
                () -> evaluationService.getStudentReport("N210921", "Week 1")
        );

        // Week 2 remains intact
        SingleStudentReportResponse week2Report = evaluationService.getStudentReport("N210921", "Week 2");
        assertThat(week2Report).isNotNull();
        assertThat(week2Report.getFinalScore()).isEqualTo("6.51 / 10");

        // Grid should show null for Week 1, but Week 2 remains
        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();
        TeacherEvaluationRowDTO row = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N210921"))
                .findFirst().orElseThrow();
        assertThat(row.getEvaluations().get("Week 1")).isNull();
        assertThat(row.getEvaluations().get("Week 2")).isNotNull();

        // 2. Delete all reports for student N210921
        evaluationService.deleteAllReportsForStudent("N210921");

        // Grid should no longer have N210921
        TeacherEvaluationGridResponse updatedGrid = evaluationService.getEvaluationGrid();
        boolean studentPresent = updatedGrid.getRows().stream()
                .anyMatch(r -> r.getStudentId().equals("N210921"));
        assertThat(studentPresent).isFalse();
    }

    private static final String SAMPLE_WEEK_4_OCR_JSON = """
            {
              "section_id": "SEC2",
              "week_id": "week-04",
              "total_students": 1,
              "students": [
                {
                  "student_id": "N241003",
                  "section_id": "SEC2",
                  "week_id": "week-04",
                  "source": {
                    "filename": "observation_report.pdf",
                    "num_pages": 4
                  },
                  "ocr": {
                    "status": "success",
                    "text": "<!-- Page 1 -->\\n\\nObjective 1\\n\\nThe objective is to practice functions.\\n\\n<!-- Page 2 -->\\n\\nFactorial using recursion.",
                    "num_pages": 4,
                    "page_breakdown": [
                      { "page": 1, "text": "Objective 1\\n\\nThe objective is to practice functions." },
                      { "page": 2, "text": "Factorial using recursion." },
                      { "page": 3, "text": "Armstrong number." },
                      { "page": 4, "text": "Character frequency." }
                    ]
                  },
                  "evaluation": "## 📊 Final Score\\n\\n### Overall Evaluation\\n\\n| Criterion | Score |\\n|---|---:|\\n| Objective of the Lab | 2 / 2 |\\n| Problem Understanding | 8 / 8 |\\n| Logic / Approach Used | 8 / 8 |\\n| Important Variables and Their Purpose | 1 / 8 |\\n| What I Observed | 8 / 8 |\\n| **Total** | **27 / 34** |\\n| **Final Score** | **7.94 / 10** |\\n\\n### Overall Assessment\\n\\nGood understanding with some incomplete explanations."
                }
              ]
            }
            """;

    @Test
    @DisplayName("OCR and Source metadata are correctly parsed from evaluation JSON")
    void testOcrAndSourceParsedFromEvaluationJson() throws IOException {
        evaluationService.processJsonString(SAMPLE_WEEK_4_OCR_JSON);

        SingleStudentReportResponse report = evaluationService.getStudentReport("N241003", "Week 4");
        assertThat(report).isNotNull();
        assertThat(report.getStudentId()).isEqualTo("N241003");
        assertThat(report.getWeek()).isEqualTo("Week 4");
        assertThat(report.getFinalScore()).isEqualTo("7.94 / 10");

        // Verify OCR metadata
        assertThat(report.getOcr()).isNotNull();
        assertThat(report.getOcr().get("status")).isEqualTo("success");
        assertThat(report.getOcr().get("num_pages")).isEqualTo(4);
        assertThat(report.getOcr().get("text")).asString().contains("Objective 1");
        List<?> pageBreakdown = (List<?>) report.getOcr().get("page_breakdown");
        assertThat(pageBreakdown).hasSize(4);

        // Verify Source metadata
        assertThat(report.getSource()).isNotNull();
        assertThat(report.getSource().get("filename")).isEqualTo("observation_report.pdf");
        assertThat(report.getSource().get("num_pages")).isEqualTo(4);

        // No submission created yet -> pdfAvailable is false
        assertThat(report.isPdfAvailable()).isFalse();
        assertThat(report.getPdfFilename()).isNull();
    }

    @Test
    @DisplayName("Exact PDF Mapping: Student + Week + Section maps to Submission -> SubmissionFile -> StorageKey")
    void testExactPdfMapping_StudentWeekSection() throws Exception {
        // 1. Create student User
        com.selva.authportal.model.User user = userRepository.findByEmail("n241003@rguktn.ac.in")
                .orElseGet(() -> userRepository.save(com.selva.authportal.model.User.builder()
                        .name("Student N241003")
                        .email("n241003@rguktn.ac.in")
                        .role(com.selva.authportal.model.Role.STUDENT)
                        .authProvider(com.selva.authportal.model.AuthProvider.LOCAL)
                        .enabled(true)
                        .build()));

        // 2. Store dummy PDF file in storageService
        String storageKey = "submissions/week-4/sec-2/N241003/observation_report.pdf";
        byte[] dummyPdfContent = "%PDF-1.4 test observation report binary content".getBytes();
        storageService.storeFile(
                new java.io.ByteArrayInputStream(dummyPdfContent),
                storageKey,
                "application/pdf",
                dummyPdfContent.length
        );

        // 3. Create Submission entity with SubmissionFile
        com.selva.authportal.model.Submission submission = com.selva.authportal.model.Submission.builder()
                .user(user)
                .studentId("N241003")
                .week(4)
                .section(2)
                .year(com.selva.authportal.model.YearLevel.E2)
                .storagePath("submissions/week-4/sec-2/N241003")
                .status(com.selva.authportal.model.SubmissionStatus.SUBMITTED)
                .version(1)
                .files(new java.util.ArrayList<>())
                .build();

        com.selva.authportal.model.SubmissionFile file = com.selva.authportal.model.SubmissionFile.builder()
                .originalFilename("observation_report.pdf")
                .storedFilename("observation_report.pdf")
                .storageKey(storageKey)
                .fileExtension(".pdf")
                .fileType(com.selva.authportal.model.FileType.PDF_REPORT)
                .fileSizeBytes((long) dummyPdfContent.length)
                .build();
        submission.addFile(file);
        submissionRepository.save(submission);

        // 4. Process evaluation JSON for N241003 + Week 4 + SEC2
        evaluationService.processJsonString(SAMPLE_WEEK_4_OCR_JSON);

        // 5. Verify getStudentReport returns exact PDF mapping
        SingleStudentReportResponse report = evaluationService.getStudentReport("N241003", "Week 4");
        assertThat(report.isPdfAvailable()).isTrue();
        assertThat(report.getPdfFilename()).isEqualTo("observation_report.pdf");
        assertThat(report.getSubmissionId()).isEqualTo(submission.getId());
        assertThat(report.getSubmissionFileId()).isEqualTo(file.getId());

        // 6. Verify loadStudentPdf streams the exact PDF
        SubmissionService.DownloadableFile downloadable = evaluationService.loadStudentPdf("N241003", "Week 4");
        assertThat(downloadable.filename()).isEqualTo("observation_report.pdf");
        assertThat(downloadable.contentType()).isEqualTo("application/pdf");
        byte[] readBytes = downloadable.resource().getInputStream().readAllBytes();
        assertThat(readBytes).isEqualTo(dummyPdfContent);
    }

    @Test
    @DisplayName("PDF Mapping: Different week does NOT map to Week 4 PDF")
    void testPdfMapping_DifferentWeek_DoesNotMatch() throws Exception {
        com.selva.authportal.model.User user = userRepository.findByEmail("n241003@rguktn.ac.in")
                .orElseGet(() -> userRepository.save(com.selva.authportal.model.User.builder()
                        .name("Student N241003")
                        .email("n241003@rguktn.ac.in")
                        .role(com.selva.authportal.model.Role.STUDENT)
                        .authProvider(com.selva.authportal.model.AuthProvider.LOCAL)
                        .enabled(true)
                        .build()));

        // Submission for Week 5
        String storageKey = "submissions/week-5/sec-2/N241003/observation_report.pdf";
        byte[] dummyPdfContent = "%PDF-1.4 week 5".getBytes();
        storageService.storeFile(
                new java.io.ByteArrayInputStream(dummyPdfContent),
                storageKey,
                "application/pdf",
                dummyPdfContent.length
        );

        com.selva.authportal.model.Submission submissionWeek5 = com.selva.authportal.model.Submission.builder()
                .user(user)
                .studentId("N241003")
                .week(5) // Week 5!
                .section(2)
                .year(com.selva.authportal.model.YearLevel.E2)
                .storagePath("submissions/week-5/sec-2/N241003")
                .status(com.selva.authportal.model.SubmissionStatus.SUBMITTED)
                .version(1)
                .files(new java.util.ArrayList<>())
                .build();
        com.selva.authportal.model.SubmissionFile file = com.selva.authportal.model.SubmissionFile.builder()
                .originalFilename("observation_report.pdf")
                .storedFilename("observation_report.pdf")
                .storageKey(storageKey)
                .fileExtension(".pdf")
                .fileType(com.selva.authportal.model.FileType.PDF_REPORT)
                .fileSizeBytes((long) dummyPdfContent.length)
                .build();
        submissionWeek5.addFile(file);
        submissionRepository.save(submissionWeek5);

        // Evaluation is for Week 4
        evaluationService.processJsonString(SAMPLE_WEEK_4_OCR_JSON);

        SingleStudentReportResponse report = evaluationService.getStudentReport("N241003", "Week 4");
        assertThat(report.isPdfAvailable()).isFalse();

        org.junit.jupiter.api.Assertions.assertThrows(
                com.selva.authportal.exception.ResourceNotFoundException.class,
                () -> evaluationService.loadStudentPdf("N241003", "Week 4")
        );
    }

    @Test
    @DisplayName("PDF Mapping: Different student does NOT map to N241003 PDF")
    void testPdfMapping_DifferentStudent_DoesNotMatch() throws Exception {
        com.selva.authportal.model.User user = userRepository.findByEmail("n241999@rguktn.ac.in")
                .orElseGet(() -> userRepository.save(com.selva.authportal.model.User.builder()
                        .name("Other Student")
                        .email("n241999@rguktn.ac.in")
                        .role(com.selva.authportal.model.Role.STUDENT)
                        .authProvider(com.selva.authportal.model.AuthProvider.LOCAL)
                        .enabled(true)
                        .build()));

        // Submission for N241999 on Week 4
        String storageKey = "submissions/week-4/sec-2/N241999/observation_report.pdf";
        byte[] dummyPdfContent = "%PDF-1.4 other student".getBytes();
        storageService.storeFile(
                new java.io.ByteArrayInputStream(dummyPdfContent),
                storageKey,
                "application/pdf",
                dummyPdfContent.length
        );

        com.selva.authportal.model.Submission submissionOther = com.selva.authportal.model.Submission.builder()
                .user(user)
                .studentId("N241999") // Different student!
                .week(4)
                .section(2)
                .year(com.selva.authportal.model.YearLevel.E2)
                .storagePath("submissions/week-4/sec-2/N241999")
                .status(com.selva.authportal.model.SubmissionStatus.SUBMITTED)
                .version(1)
                .files(new java.util.ArrayList<>())
                .build();
        com.selva.authportal.model.SubmissionFile file = com.selva.authportal.model.SubmissionFile.builder()
                .originalFilename("observation_report.pdf")
                .storedFilename("observation_report.pdf")
                .storageKey(storageKey)
                .fileExtension(".pdf")
                .fileType(com.selva.authportal.model.FileType.PDF_REPORT)
                .fileSizeBytes((long) dummyPdfContent.length)
                .build();
        submissionOther.addFile(file);
        submissionRepository.save(submissionOther);

        // Evaluation is for N241003
        evaluationService.processJsonString(SAMPLE_WEEK_4_OCR_JSON);

        SingleStudentReportResponse report = evaluationService.getStudentReport("N241003", "Week 4");
        assertThat(report.isPdfAvailable()).isFalse();

        org.junit.jupiter.api.Assertions.assertThrows(
                com.selva.authportal.exception.ResourceNotFoundException.class,
                () -> evaluationService.loadStudentPdf("N241003", "Week 4")
        );
    }

    @Test
    @DisplayName("Teacher updateScore persists validated marks and rejects out-of-range values")
    void testUpdateScoreAndValidation() throws IOException {
        evaluationService.processJsonString(SAMPLE_WEEK_1_JSON);

        // 1. Initial score for N210921 is "0.00 / 10"
        SingleStudentReportResponse initialReport = evaluationService.getStudentReport("N210921", "Week 1");
        assertThat(initialReport.getFinalScore()).isEqualTo("0.00 / 10");

        // 2. Update to 8.5 / 10
        ScoreUpdateRequest updateReq = ScoreUpdateRequest.builder()
                .studentId("N210921")
                .week("Week 1")
                .finalScore("8.5 / 10")
                .numericScore(8.5)
                .build();

        SingleStudentReportResponse updatedReport = evaluationService.updateScore(updateReq, "teacher@rguktn.ac.in");
        assertThat(updatedReport.getFinalScore()).isEqualTo("8.5 / 10");

        // Verify in Grid
        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();
        TeacherEvaluationRowDTO row = grid.getRows().stream()
                .filter(r -> r.getStudentId().equals("N210921"))
                .findFirst().orElseThrow();
        assertThat(row.getEvaluations().get("Week 1").getFinalScore()).isEqualTo("8.5 / 10");

        // 3. Update preserving precise decimal e.g. 7.94
        ScoreUpdateRequest preciseReq = ScoreUpdateRequest.builder()
                .studentId("N210921")
                .week("Week 1")
                .finalScore("7.94 / 10")
                .numericScore(7.94)
                .build();
        SingleStudentReportResponse preciseReport = evaluationService.updateScore(preciseReq, "teacher@rguktn.ac.in");
        assertThat(preciseReport.getFinalScore()).isEqualTo("7.94 / 10");

        // 4. Validate rejection for < 0
        ScoreUpdateRequest negativeReq = ScoreUpdateRequest.builder()
                .studentId("N210921")
                .week("Week 1")
                .finalScore("-1 / 10")
                .numericScore(-1.0)
                .build();
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> evaluationService.updateScore(negativeReq, "teacher@rguktn.ac.in")
        );

        // 5. Validate rejection for > 10
        ScoreUpdateRequest tooHighReq = ScoreUpdateRequest.builder()
                .studentId("N210921")
                .week("Week 1")
                .finalScore("11 / 10")
                .numericScore(11.0)
                .build();
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> evaluationService.updateScore(tooHighReq, "teacher@rguktn.ac.in")
        );
    }

    @Test
    @DisplayName("Schema 2.0: Upload both Gemini and Ollama JSONs, verify coexistence and dual report viewing")
    void testGeminiAndOllamaSchema2Coexistence() throws IOException {
        String geminiJson = """
                {
                  "schema_version": "2.0",
                  "section_id": "SEC2",
                  "week_id": "week-04",
                  "provider": "gemini",
                  "total_students": 1,
                  "students": {
                    "N240035": {
                      "provider": "gemini",
                      "model_name": "gemini-2.5-flash",
                      "recommended_score": 7.5,
                      "max_score": 10.0,
                      "score_display": "7.5 / 10.0",
                      "grade": "B+",
                      "status": "Approved",
                      "criteria_scores": {
                        "D1": { "name": "Syntax & Code Validity", "score": 1.0, "max_score": 2.0, "justification": "Clean declarations." },
                        "D2": { "name": "Algorithmic Logic", "score": 1.8, "max_score": 2.0, "justification": "Good loops." },
                        "D3": { "name": "Observation Report Quality", "score": 1.4, "max_score": 2.0, "justification": "Clear problem." },
                        "D4": { "name": "Conceptual Understanding", "score": 1.8, "max_score": 2.0, "justification": "Solid grasp." },
                        "D5": { "name": "Novelty & Readiness", "score": 1.5, "max_score": 2.0, "justification": "Modular." }
                      },
                      "strengths": ["Modular code."],
                      "recommendations": ["Add return statements."],
                      "full_report_markdown": "# Gemini Evaluation Report\\n\\nStudent N240035 details."
                    }
                  }
                }
                """;

        String ollamaJson = """
                {
                  "schema_version": "2.0",
                  "section_id": "SEC2",
                  "week_id": "week-04",
                  "provider": "ollama",
                  "total_students": 1,
                  "students": {
                    "N240035": {
                      "provider": "ollama",
                      "model_name": "qwen2.5-coder:3b",
                      "recommended_score": 0.0,
                      "max_score": 10.0,
                      "score_display": "0.0 / 10.0",
                      "grade": "F",
                      "status": "Needs Revision",
                      "criteria_scores": {
                        "D1": { "name": "Syntax & Code Validity", "score": 0.0, "max_score": 2.0, "justification": "Syntax errors." },
                        "D2": { "name": "Algorithmic Logic", "score": 0.0, "max_score": 2.0, "justification": "Logical errors." },
                        "D3": { "name": "Observation Report Quality", "score": 0.0, "max_score": 2.0, "justification": "Incomplete report." },
                        "D4": { "name": "Conceptual Understanding", "score": 0.0, "max_score": 2.0, "justification": "Mismatch." },
                        "D5": { "name": "Novelty & Readiness", "score": 0.0, "max_score": 2.0, "justification": "None." }
                      },
                      "strengths": ["Attempts made."],
                      "recommendations": ["Fix syntax."],
                      "full_report_markdown": "# Ollama Evaluation Report\\n\\nStudent N240035 needs revision."
                    }
                  }
                }
                """;

        // 1. Upload Gemini
        EvaluationUploadResponse resp1 = evaluationService.processJsonString(geminiJson, "gemini");
        assertThat(resp1.isSuccess()).isTrue();
        assertThat(resp1.getProcessedCount()).isEqualTo(1);

        // 2. Upload Ollama (same student, same week)
        EvaluationUploadResponse resp2 = evaluationService.processJsonString(ollamaJson, "ollama");
        assertThat(resp2.isSuccess()).isTrue();
        assertThat(resp2.getProcessedCount()).isEqualTo(1);

        // 3. Verify Grid has both providers
        TeacherEvaluationGridResponse grid = evaluationService.getEvaluationGrid();
        assertThat(grid.getRows()).hasSize(1);
        TeacherEvaluationRowDTO row = grid.getRows().get(0);
        assertThat(row.getStudentId()).isEqualTo("N240035");

        EvaluationCellDTO cell = row.getEvaluations().get("Week 4");
        assertThat(cell).isNotNull();
        assertThat(cell.getGeminiScore()).isEqualTo("7.5 / 10.0");
        assertThat(cell.getOllamaScore()).isEqualTo("0.0 / 10.0");
        assertThat(cell.getAvailableProviders()).containsExactlyInAnyOrder("gemini", "ollama");

        // 4. Fetch Gemini Report specifically
        SingleStudentReportResponse geminiReport = evaluationService.getStudentReport("N240035", "Week 4", "gemini");
        assertThat(geminiReport.getProvider()).isEqualTo("gemini");
        assertThat(geminiReport.getModelName()).isEqualTo("gemini-2.5-flash");
        assertThat(geminiReport.getFinalScore()).isEqualTo("7.5 / 10.0");
        assertThat(geminiReport.getGrade()).isEqualTo("B+");
        assertThat(geminiReport.getStatus()).isEqualTo("Approved");
        assertThat(geminiReport.getAvailableProviders()).containsExactlyInAnyOrder("gemini", "ollama");

        // 5. Fetch Ollama Report specifically
        SingleStudentReportResponse ollamaReport = evaluationService.getStudentReport("N240035", "Week 4", "ollama");
        assertThat(ollamaReport.getProvider()).isEqualTo("ollama");
        assertThat(ollamaReport.getModelName()).isEqualTo("qwen2.5-coder:3b");
        assertThat(ollamaReport.getFinalScore()).isEqualTo("0.0 / 10.0");
        assertThat(ollamaReport.getGrade()).isEqualTo("F");
        assertThat(ollamaReport.getStatus()).isEqualTo("Needs Revision");
        assertThat(ollamaReport.getAvailableProviders()).containsExactlyInAnyOrder("gemini", "ollama");
    }

    @Test
    @DisplayName("Semester 1 and Semester 2 evaluations, feedback, scores, and deletions remain isolated")
    void testSemesterIsolationAndDynamicOptions() throws IOException {
        evaluationService.processJsonString(SAMPLE_WEEK_1_JSON, "gemini", 1);

        String sem2Week1 = SAMPLE_WEEK_1_JSON.replace("0.00 / 10", "9.50 / 10");
        evaluationService.processJsonString(sem2Week1, "gemini", 2);

        evaluationService.saveFeedback(
                TeacherFeedbackRequest.builder()
                        .studentId("N210921")
                        .week("Week 1")
                        .semester(1)
                        .reviewed(true)
                        .feedbackText("Sem 1 reviewed feedback")
                        .build(),
                "teacher@rguktn.ac.in"
        );

        evaluationService.saveFeedback(
                TeacherFeedbackRequest.builder()
                        .studentId("N210921")
                        .week("Week 1")
                        .semester(2)
                        .reviewed(false)
                        .feedbackText("Sem 2 draft feedback")
                        .build(),
                "teacher@rguktn.ac.in"
        );

        TeacherEvaluationGridResponse gridSem1 = evaluationService.getEvaluationGrid(1);
        TeacherEvaluationGridResponse gridSem2 = evaluationService.getEvaluationGrid(2);

        assertThat(gridSem1.getSelectedSemester()).isEqualTo(1);
        assertThat(gridSem1.getSemesters()).contains(1, 2);
        EvaluationCellDTO sem1Cell = gridSem1.getRows().stream()
                .filter(r -> "N210921".equals(r.getStudentId()))
                .findFirst()
                .orElseThrow()
                .getEvaluations().get("Week 1");
        assertThat(sem1Cell.getFinalScore()).isEqualTo("0.00 / 10");
        assertThat(sem1Cell.isReviewed()).isTrue();
        assertThat(sem1Cell.getFeedbackText()).isEqualTo("Sem 1 reviewed feedback");

        assertThat(gridSem2.getSelectedSemester()).isEqualTo(2);
        EvaluationCellDTO sem2Cell = gridSem2.getRows().stream()
                .filter(r -> "N210921".equals(r.getStudentId()))
                .findFirst()
                .orElseThrow()
                .getEvaluations().get("Week 1");
        assertThat(sem2Cell.getFinalScore()).isEqualTo("9.50 / 10");
        assertThat(sem2Cell.isReviewed()).isFalse();
        assertThat(sem2Cell.getFeedbackText()).isEqualTo("Sem 2 draft feedback");

        // Delete Semester 2 evaluation only — Semester 1 must stay intact
        evaluationService.deleteStudentReport("N210921", "Week 1", "gemini", 2);

        SingleStudentReportResponse sem1ReportAfter = evaluationService.getStudentReport("N210921", "Week 1", "gemini", 1);
        assertThat(sem1ReportAfter.getFinalScore()).isEqualTo("0.00 / 10");
        assertThat(sem1ReportAfter.getFeedbackText()).isEqualTo("Sem 1 reviewed feedback");
    }

    @Test
    @DisplayName("Semester 2+ scopes teacher dashboard to assigned enrollments while preserving Semester 1 and Admin")
    void semester2ScopesTeacherGridAndEnforcesAuthorization() throws IOException {
        User teacher = userRepository.save(User.builder()
                .name("Assigned Teacher")
                .email("assigned.teacher.test@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());
        User admin = userRepository.save(User.builder()
                .name("Admin User")
                .email("admin.test@rguktn.ac.in")
                .role(Role.ADMIN)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        jdbc.update("""
                INSERT INTO student_roster(student_id, name, email, branch, academic_year, section)
                VALUES ('T990101', 'Alice Assigned', 't990101@rguktn.ac.in', 'CSE', 'E2', '1'),
                       ('T990102', 'Bob Assigned', 't990102@rguktn.ac.in', 'CSE', 'E2', '2'),
                       ('T990999', 'Eve Unassigned', 't990999@rguktn.ac.in', 'CSE', 'E2', '3')
                """, Map.of());

        jdbc.update("""
                INSERT INTO academic_sections(id, session_year, semester, branch, year_level, section_name)
                VALUES (9101, 2099, 2, 'CSE', 'E2', '1'),
                       (9102, 2099, 2, 'CSE', 'E2', '2'),
                       (9103, 2099, 2, 'CSE', 'E2', '3')
                """, Map.of());

        jdbc.update("""
                INSERT INTO academic_lab_courses(id, session_year, semester, branch, lab_name)
                VALUES (9201, 2099, 2, 'CSE', 'DSP Lab Test'),
                       (9202, 2099, 2, 'CSE', 'WT Lab Test')
                """, Map.of());

        jdbc.update("""
                INSERT INTO academic_labs(id, section_id, course_id)
                VALUES (9301, 9101, 9201),
                       (9302, 9101, 9202),
                       (9303, 9102, 9201)
                """, Map.of());

        jdbc.update("""
                INSERT INTO academic_lab_faculty(lab_id, faculty_id)
                VALUES (9301, :tid), (9302, :tid), (9303, :tid)
                """, Map.of("tid", teacher.getId()));

        jdbc.update("""
                INSERT INTO academic_enrollments(session_year, semester, student_id, section_id)
                VALUES (2099, 2, 'T990101', 9101),
                       (2099, 2, 'T990102', 9102),
                       (2099, 2, 'T990999', 9103)
                """, Map.of());

        String sem1Json = """
                {
                  "week": "Week 1",
                  "students": {
                    "T990999": { "final_score": "8.00 / 10" }
                  }
                }
                """;
        String sem2Json = """
                {
                  "week": "Week 1",
                  "students": {
                    "T990102": { "final_score": "9.00 / 10" },
                    "T990999": { "final_score": "7.50 / 10" }
                  }
                }
                """;
        evaluationService.processJsonString(sem1Json, "gemini", 1);
        evaluationService.processJsonString(sem2Json, "gemini", 2);

        // 1. Semester 1 of 2099-2100 remains institution-wide for teacher
        TeacherEvaluationGridResponse sem1Grid = evaluationService.getEvaluationGrid(1, 2099, teacher);
        assertThat(sem1Grid.isTeacherScoped()).isFalse();
        assertThat(sem1Grid.getRows()).extracting(TeacherEvaluationRowDTO::getStudentId).contains("T990999");

        // 2. Semester 2 of 2099-2100 for teacher shows ONLY assigned students (including T990101 with no JSON report), deduplicated
        TeacherEvaluationGridResponse sem2Grid = evaluationService.getEvaluationGrid(2, 2099, teacher);
        assertThat(sem2Grid.isTeacherScoped()).isTrue();
        assertThat(sem2Grid.getSelectedSessionYear()).isEqualTo(2099);
        assertThat(sem2Grid.getAssignedClassCount()).isEqualTo(2);
        assertThat(sem2Grid.getAssignedStudentCount()).isEqualTo(2);
        assertThat(sem2Grid.getRows())
                .extracting(TeacherEvaluationRowDTO::getStudentId)
                .containsExactly("T990101", "T990102");
        assertThat(sem2Grid.getRows().get(0).getEvaluations()).isEmpty();
        assertThat(sem2Grid.getRows().get(1).getEvaluations().get("Week 1").getFinalScore()).isEqualTo("9.00 / 10");

        // 2b. Semester 2 of another academic session (2100-2101) has no assigned classes for this teacher
        TeacherEvaluationGridResponse nextSessionSem2Grid = evaluationService.getEvaluationGrid(2, 2100, teacher);
        assertThat(nextSessionSem2Grid.isTeacherScoped()).isTrue();
        assertThat(nextSessionSem2Grid.getSelectedSessionYear()).isEqualTo(2100);
        assertThat(nextSessionSem2Grid.getAssignedClassCount()).isEqualTo(0);
        assertThat(nextSessionSem2Grid.getRows()).isEmpty();

        // 3. Semester 2 of 2099-2100 for ADMIN shows ALL enrolled students (including T990101 without a report)
        TeacherEvaluationGridResponse adminSem2Grid = evaluationService.getEvaluationGrid(2, 2099, admin);
        assertThat(adminSem2Grid.isTeacherScoped()).isFalse();
        assertThat(adminSem2Grid.getRows())
                .extracting(TeacherEvaluationRowDTO::getStudentId)
                .contains("T990101", "T990102", "T990999");

        // 4. Direct access to unassigned student in Semester 2 of 2099-2100 throws AccessDeniedException
        assertThatThrownBy(() -> evaluationService.getStudentReport("T990999", "Week 1", "gemini", 2, 2099, teacher))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> evaluationService.deleteStudentReport("T990999", "Week 1", "gemini", 2, 2099, teacher))
                .isInstanceOf(AccessDeniedException.class);

        TeacherFeedbackRequest fbReq = new TeacherFeedbackRequest();
        fbReq.setStudentId("T990999");
        fbReq.setWeek("Week 1");
        fbReq.setSemester(2);
        fbReq.setSessionYear(2099);
        fbReq.setReviewed(true);
        fbReq.setFeedbackText("Unauthorized");
        assertThatThrownBy(() -> evaluationService.saveFeedback(fbReq, teacher.getEmail(), teacher))
                .isInstanceOf(AccessDeniedException.class);

        ScoreUpdateRequest scoreReq = new ScoreUpdateRequest();
        scoreReq.setStudentId("T990999");
        scoreReq.setWeek("Week 1");
        scoreReq.setSemester(2);
        scoreReq.setSessionYear(2099);
        scoreReq.setFinalScore("10.00 / 10");
        assertThatThrownBy(() -> evaluationService.updateScore(scoreReq, teacher.getEmail(), teacher))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("Semester 2 course isolation: report, score, feedback, and unauthorized course access")
    void testCourseIsolation_ReportFeedbackScoreAndAuthorization() {
        User teacherA = userRepository.save(User.builder()
                .name("Course A Teacher").email("course.a.teacher@rguktn.ac.in")
                .role(Role.TEACHER).authProvider(AuthProvider.LOCAL).enabled(true).build());
        User teacherB = userRepository.save(User.builder()
                .name("Course B Teacher").email("course.b.teacher@rguktn.ac.in")
                .role(Role.TEACHER).authProvider(AuthProvider.LOCAL).enabled(true).build());
        User admin = userRepository.save(User.builder()
                .name("Course Admin").email("course.admin@rguktn.ac.in")
                .role(Role.ADMIN).authProvider(AuthProvider.LOCAL).enabled(true).build());

        var jt = jdbc.getJdbcTemplate();
        jt.update("INSERT INTO academic_sections (session_year, semester, branch, year_level, section_name) VALUES (2098, 2, 'CSE', 'E2', 'CSE-01')");
        Long secId = jt.queryForObject(
                "SELECT id FROM academic_sections WHERE session_year = 2098 AND semester = 2 AND branch = 'CSE' AND year_level = 'E2' AND section_name = 'CSE-01'", Long.class);

        jt.update("INSERT INTO academic_lab_courses (session_year, semester, branch, lab_name) VALUES (2098, 2, 'CSE', 'DSP')");
        jt.update("INSERT INTO academic_lab_courses (session_year, semester, branch, lab_name) VALUES (2098, 2, 'CSE', 'WT')");
        Long courseAId = jt.queryForObject(
                "SELECT id FROM academic_lab_courses WHERE session_year = 2098 AND semester = 2 AND branch = 'CSE' AND lab_name = 'DSP'", Long.class);
        Long courseBId = jt.queryForObject(
                "SELECT id FROM academic_lab_courses WHERE session_year = 2098 AND semester = 2 AND branch = 'CSE' AND lab_name = 'WT'", Long.class);

        jt.update("INSERT INTO academic_labs (section_id, course_id) VALUES (?, ?), (?, ?)", secId, courseAId, secId, courseBId);
        Long labAId = jt.queryForObject("SELECT id FROM academic_labs WHERE section_id = ? AND course_id = ?", Long.class, secId, courseAId);
        Long labBId = jt.queryForObject("SELECT id FROM academic_labs WHERE section_id = ? AND course_id = ?", Long.class, secId, courseBId);

        jt.update("INSERT INTO academic_lab_faculty (lab_id, faculty_id) VALUES (?, ?), (?, ?)", labAId, teacherA.getId(), labBId, teacherB.getId());
        jt.update("INSERT INTO student_roster(student_id, name, email, branch, academic_year, section) VALUES ('T991101', 'Multi Course Student', 't991101@rguktn.ac.in', 'CSE', 'E2', 'CSE-01')");
        jt.update("INSERT INTO academic_enrollments (session_year, semester, student_id, section_id) VALUES (2098, 2, 'T991101', ?)", secId);

        evaluationRepository.save(StudentEvaluation.builder()
                .studentId("T991101").week("Week 1").weekNumber(1).semester(2).courseId(courseAId)
                .provider("gemini").finalScore("7.00 / 10").totalScore("7 / 10").build());
        evaluationRepository.save(StudentEvaluation.builder()
                .studentId("T991101").week("Week 1").weekNumber(1).semester(2).courseId(courseBId)
                .provider("gemini").finalScore("9.00 / 10").totalScore("9 / 10").build());

        // Teacher A sees only Course A in subjects dropdown and gets 403 on Course B
        TeacherEvaluationGridResponse gridA = evaluationService.getEvaluationGrid(2, 2098, courseAId, teacherA);
        assertThat(gridA.getSubjects()).extracting(TeacherEvaluationGridResponse.SubjectOption::getCourseId).containsExactly(courseAId);
        assertThat(gridA.getRows()).hasSize(1);
        assertThat(gridA.getRows().get(0).getEvaluations().get("Week 1").getFinalScore()).isEqualTo("7.00 / 10");

        assertThatThrownBy(() -> evaluationService.getEvaluationGrid(2, 2098, courseBId, teacherA))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> evaluationService.getStudentReport("T991101", "Week 1", "gemini", 2, 2098, courseBId, teacherA))
                .isInstanceOf(AccessDeniedException.class);

        // Save feedback and update score ONLY on Course A — Course B must remain completely isolated
        TeacherFeedbackRequest fbA = TeacherFeedbackRequest.builder()
                .studentId("T991101").week("Week 1").semester(2).sessionYear(2098).courseId(courseAId)
                .reviewed(true).feedbackText("DSP feedback only").build();
        evaluationService.saveFeedback(fbA, teacherA.getEmail(), teacherA);

        ScoreUpdateRequest scoreA = ScoreUpdateRequest.builder()
                .studentId("T991101").week("Week 1").semester(2).sessionYear(2098).courseId(courseAId)
                .finalScore("8.5 / 10").build();
        evaluationService.updateScore(scoreA, teacherA.getEmail(), teacherA);

        SingleStudentReportResponse reportA = evaluationService.getStudentReport("T991101", "Week 1", "gemini", 2, 2098, courseAId, teacherA);
        SingleStudentReportResponse reportB = evaluationService.getStudentReport("T991101", "Week 1", "gemini", 2, 2098, courseBId, teacherB);

        assertThat(reportA.getFinalScore()).isEqualTo("8.5 / 10");
        assertThat(reportA.getFeedbackText()).isEqualTo("DSP feedback only");
        assertThat(reportA.isReviewed()).isTrue();

        assertThat(reportB.getFinalScore()).isEqualTo("9.00 / 10");
        assertThat(reportB.getFeedbackText()).isBlank();
        assertThat(reportB.isReviewed()).isFalse();

        // Admin sees both courses
        TeacherEvaluationGridResponse adminGrid = evaluationService.getEvaluationGrid(2, 2098, null, admin);
        assertThat(adminGrid.getSubjects()).extracting(TeacherEvaluationGridResponse.SubjectOption::getCourseId)
                .contains(courseAId, courseBId);
    }
}
