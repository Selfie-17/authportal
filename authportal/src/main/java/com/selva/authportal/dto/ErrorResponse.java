package com.selva.authportal.dto;

import org.slf4j.MDC;
import com.selva.authportal.web.RequestContextFilter;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;

/**
 * Standard error response envelope returned by global exception handling.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ErrorResponse {

    @Builder.Default
    private Instant timestamp = Instant.now();

    private int status;
    private String code;
    private String message;
    private Map<String, String> errors;

    /** Reference that matches the server log. */
    @Builder.Default
    private String requestId = MDC.get(RequestContextFilter.REQUEST_ID);
}
