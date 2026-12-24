package com.selva.authportal.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class AnalysisWorkerAccess {
    private final byte[] token;

    public AnalysisWorkerAccess(@Value("${RGUKT_WORKER_TOKEN:}") String key) {
        token = key.strip().getBytes(StandardCharsets.UTF_8);
    }

    public boolean configured() { return token.length >= 32; }

    public AuthorizationDecision authorize(RequestAuthorizationContext context) {
        String header = context.getRequest().getHeader("X-Worker-Token");
        return new AuthorizationDecision(configured() && header != null &&
                MessageDigest.isEqual(token, header.getBytes(StandardCharsets.UTF_8)));
    }
}
