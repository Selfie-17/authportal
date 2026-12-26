package com.selva.authportal.security;

import lombok.extern.slf4j.Slf4j;
import lombok.RequiredArgsConstructor;
import com.selva.authportal.util.LogSafe;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Custom entry point returning standard JSON error responses for unauthenticated requests.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final SecurityErrorWriter errors;

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException
    ) throws IOException {
        log.info("access result=not_signed_in method={} path={}", request.getMethod(), LogSafe.clean(request.getRequestURI()));
        errors.write(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                "Full authentication is required to access this resource.");
    }
}
