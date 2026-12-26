package com.selva.authportal.security;

import tools.jackson.databind.ObjectMapper;
import com.selva.authportal.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Writes the portal's standard error body from filters, where controller advice does not apply. */
@Component
@RequiredArgsConstructor
public class SecurityErrorWriter {

    private final ObjectMapper mapper;

    public void write(HttpServletResponse response, HttpStatus status, String code, String message) throws IOException {
        if (response.isCommitted()) return;
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(mapper.writeValueAsString(ErrorResponse.builder()
                .status(status.value()).code(code).message(message).build()));
    }
}
