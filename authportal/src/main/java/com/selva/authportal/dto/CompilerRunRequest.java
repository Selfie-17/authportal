package com.selva.authportal.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Request payload for compiling and executing a multi-file C or Java workspace.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CompilerRunRequest {

    @NotBlank(message = "Language is required (c, java, or python).")
    private String language;

    @NotBlank(message = "Entry file path is required.")
    @Size(max = 180, message = "Entry file path is too long.")
    private String entryFile;

    @NotEmpty(message = "At least one source file is required.")
    @Size(max = 32, message = "Too many files in workspace (max 32).")
    @Valid
    private List<SourceFile> files;

    @Size(max = 65536, message = "Standard input exceeds 64 KB limit.")
    private String stdin;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SourceFile {
        @NotBlank(message = "File path is required.")
        @Size(max = 180, message = "File path is too long.")
        private String path;

        private String content;
    }
}
