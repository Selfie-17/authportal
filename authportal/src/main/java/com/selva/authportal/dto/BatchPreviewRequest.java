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
public class BatchPreviewRequest {
    private String year;
    private String branch;
    private String section;

    /** Current term when not given. */
    private Integer semester;
    private Integer sessionYear;
    private Long courseId;

    @NotBlank(message = "Week is required")
    private String week;

    @Builder.Default
    private String provider = "all";

    @Builder.Default
    private String reportFormat = "html";
}
