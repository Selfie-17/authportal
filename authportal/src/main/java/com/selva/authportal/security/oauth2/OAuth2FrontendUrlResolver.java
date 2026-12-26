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

    public static String normalizeOrigin(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) {
                return null;
            }
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                return null;
            }
            return trimmed;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String resolveFrontendUrl(HttpServletRequest request, List<String> configuredOrigins, String publicBaseUrl) {
        String normalizedPublic = normalizeOrigin(publicBaseUrl);
        if (normalizedPublic != null) {
            return normalizedPublic;
        }
        return resolveFrontendUrl(request, configuredOrigins);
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
