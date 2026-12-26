package com.selva.authportal.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvaluationUploadResponse {
    private boolean success;
    private String message;
    private int processedCount;
    private Integer semester;
    private Integer sessionYear;
    /** Students left out because their lab submission of that week and subject already has marks. */
    @Builder.Default
    private List<String> conflictingStudents = new ArrayList<>();
    /** Students whose marks were kept because a teacher already reviewed or changed them. */
    @Builder.Default
    private List<String> keptStudents = new ArrayList<>();
    @Builder.Default
    private List<String> weeks = new ArrayList<>();
}
