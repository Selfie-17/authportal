package com.selva.authportal.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TeacherFeedbackRequest {

    @NotBlank(message = "Student ID is required")
    private String studentId;

    @NotBlank(message = "Week is required")
    private String week;

    private Integer semester;

    private Integer sessionYear;

    private Long courseId;

    private Boolean reviewed;

    private String feedbackText;

    private String finalScore;

    private Double numericScore;

    // Optional section score updates
    private String objectiveScore;
    private String problemUnderstandingScore;
    private String logicScore;
    private String variablesScore;
    private String observationScore;
    private String totalScore;

    /** The feedback this change is based on, from the opened report. */
    private String version;
}
