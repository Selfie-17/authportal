package com.selva.authportal.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.Map;

/**
 * Represents a single student row in the Teacher Evaluation Table.
 * Exactly one row per Student ID.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TeacherEvaluationRowDTO {
    private int rNo;
    private String studentId;
    private String studentName;
    private String profilePicture;
    private String branch;
    private String year;
    private String section;
    private String sectionId;
    @Builder.Default
    private Map<String, EvaluationCellDTO> evaluations = new HashMap<>();

    /** Further subjects of the same week. */
    @Builder.Default
    private Map<String, java.util.List<EvaluationCellDTO>> moreEvaluations = new HashMap<>();

    /** Marks of lab submissions, on their own scale. */
    @Builder.Default
    private Map<String, java.util.List<com.selva.authportal.service.OfficialMarks.LabMark>> labMarks = new HashMap<>();

    /** AI evaluations that no teacher has decided about. They are not marks. */
    @Builder.Default
    private Map<String, java.util.List<com.selva.authportal.service.AiReportList.AiReport>> aiReports = new HashMap<>();
}
