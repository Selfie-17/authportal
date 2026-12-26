package com.selva.authportal.security.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.Arrays;
import java.util.List;

/**
 * Resolves the target frontend origin for OAuth2 redirects from the configured
 * allowed-origins list, matching the incoming request origin when possible.
 */
public final class OAuth2FrontendUrlResolver {

    private static final String DEFAULT_ORIGIN = "http://localhost:5173";

    private OAuth2FrontendUrlResolver() {
    }

    public static List<String> parseOrigins(String configuredOrigins) {
        if (configuredOrigins == null || configuredOrigins.isBlank()) {
            return List.of(DEFAULT_ORIGIN);
        }
        List<String> origins = Arrays.stream(configuredOrigins.split(","))
                .map(String::trim)
                .map(s -> s.endsWith("/") ? s.substring(0, s.length() - 1) : s)
                .filter(s -> !s.isEmpty())
                .toList();
        return origins.isEmpty() ? List.of(DEFAULT_ORIGIN) : origins;
    }

    static String resolveFrontendUrl(HttpServletRequest request, List<String> configuredOrigins) {
        if (configuredOrigins.size() == 1 || request == null) {
            return configuredOrigins.get(0);
        }

        String requestOrigin = extractRequestOrigin(request);
        if (requestOrigin != null) {
            for (String origin : configuredOrigins) {
                if (origin.equalsIgnoreCase(requestOrigin)) {
                    return origin;
                }
            }
            if (isLocalHost(requestOrigin)) {
                for (String origin : configuredOrigins) {
                    if (isLocalHost(origin)) {
                        return origin;
                    }
                }
            }
        }

        return configuredOrigins.get(0);
    }

    private static String extractRequestOrigin(HttpServletRequest request) {
        try {
            String origin = ServletUriComponentsBuilder.fromContextPath(request)
                    .replacePath(null)
                    .replaceQuery(null)
                    .build()
                    .toUriString();
            return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean isLocalHost(String origin) {
        try {
            String host = URI.create(origin).getHost();
            return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
        } catch (Exception ex) {
            return false;
        }
    }
}
