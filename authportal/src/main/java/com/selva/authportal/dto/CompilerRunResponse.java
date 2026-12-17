package com.selva.authportal.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Structured response from sandboxed C/Java compilation and execution.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CompilerRunResponse {

    private String executionId;
    private String status;
    private String errorCategory;
    private String compilerOutput;
    private String stdout;
    private String stderr;
    private Integer exitCode;
    private Long executionTimeMs;
    private Long memoryKb;
    private boolean timedOut;
    private boolean outputTruncated;
    private List<DiagnosticProblem> problems;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DiagnosticProblem {
        private String file;
        private int line;
        private int column;
        private String severity;
        private String message;
    }
}
