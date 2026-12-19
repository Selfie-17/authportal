package com.selva.authportal.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Grid response containing dynamic week column headers and dynamic student rows.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TeacherEvaluationGridResponse {
    @Builder.Default
    private List<String> weeks = new ArrayList<>();
    @Builder.Default
    private List<TeacherEvaluationRowDTO> rows = new ArrayList<>();
    private int totalStudents;
    private Integer selectedSemester;
    private Integer currentSemester;
    private Integer selectedSessionYear;
    private Integer currentSessionYear;
    private boolean teacherScoped;
    private Long selectedCourseId;
    private int assignedClassCount;
    private int assignedStudentCount;
    @Builder.Default
    private List<SubjectOption> subjects = new ArrayList<>();
    @Builder.Default
    private List<Integer> semesters = new ArrayList<>();
    @Builder.Default
    private List<Integer> sessionYears = new ArrayList<>();
    @Builder.Default
    private List<String> branches = new ArrayList<>();
    @Builder.Default
    private List<String> years = new ArrayList<>();
    @Builder.Default
    private List<String> sections = new ArrayList<>();
    @Builder.Default
    private List<CohortOption> cohorts = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubjectOption {
        private Long courseId;
        private String labName;
        private String branch;
        private Integer semester;
        private Integer sessionYear;
        @Builder.Default
        private List<CohortOption> cohorts = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CohortOption {
        private String branch;
        private String year;
        private String section;
    }
}
