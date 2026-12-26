package com.selva.authportal.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Gives each request a reference that appears in every log line, in error responses and in the
 * X-Request-Id header, so a user's report can be matched to the log.
 */
@Component("portalRequestContextFilter")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestContextFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID = "requestId";
    public static final String ACTOR = "actor";
    private static final String ATTRIBUTE = RequestContextFilter.class.getName() + ".id";
    private static final String ACTOR_ATTRIBUTE = RequestContextFilter.class.getName() + ".actor";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getAttribute(ATTRIBUTE) == null) {
            String id = UUID.randomUUID().toString().substring(0, 13);
            request.setAttribute(ATTRIBUTE, id);
            response.setHeader("X-Request-Id", id);
        }
        restore(request);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(REQUEST_ID);
            MDC.remove(ACTOR);
        }
    }

    /** Restores the log context on another thread that is finishing this request. */
    public static void restore(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof String id) MDC.put(REQUEST_ID, id);
        if (request.getAttribute(ACTOR_ATTRIBUTE) instanceof String actor) MDC.put(ACTOR, actor);
    }

    /** Records who is calling, as a role and internal number only. */
    public static void actor(HttpServletRequest request, String role, Long userId) {
        String actor = role + ":" + userId;
        request.setAttribute(ACTOR_ATTRIBUTE, actor);
        MDC.put(ACTOR, actor);
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }
}
