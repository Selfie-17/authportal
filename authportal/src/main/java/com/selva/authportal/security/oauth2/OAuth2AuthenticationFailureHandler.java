package com.selva.authportal.security.oauth2;

import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import java.util.Set;
import com.selva.authportal.util.LogSafe;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.util.List;

/**
 * OAuth2 failure handler that redirects the browser to the frontend login page with a safe error code.
 */
@Slf4j
@Component
public class OAuth2AuthenticationFailureHandler extends SimpleUrlAuthenticationFailureHandler {

    /** Errors raised by this portal, whose messages are written for the user. */
    private static final Set<String> OWN_CODES = Set.of("invalid_email", "email_not_verified", "invalid_identity",
            "unauthorized_account", "identity_mismatch", "unauthorized_registration", "not_on_roster",
            "oauth_processing_error");

    private final List<String> configuredOrigins;
    private final String publicBaseUrl;

    public OAuth2AuthenticationFailureHandler(String frontendUrl) {
        this(frontendUrl, "");
    }

    @Autowired
    public OAuth2AuthenticationFailureHandler(
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String frontendUrl,
            @Value("${app.public-base-url:}") String publicBaseUrl
    ) {
        this.configuredOrigins = OAuth2FrontendUrlResolver.parseOrigins(frontendUrl);
        this.publicBaseUrl = publicBaseUrl;
    }

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException exception
    ) throws IOException {
        String code = exception instanceof OAuth2AuthenticationException oauth ? oauth.getError().getErrorCode()
                : exception.getClass().getSimpleName();
        log.warn("google_sign_in result=refused code={}", LogSafe.clean(code), OWN_CODES.contains(code) ? null : exception);

        String frontendUrl = OAuth2FrontendUrlResolver.resolveFrontendUrl(request, configuredOrigins, publicBaseUrl);
        String targetUrl = UriComponentsBuilder.fromUriString(frontendUrl + "/login")
                .queryParam("error", "oauth_failed")
                .queryParam("message", message(exception))
                .encode().build()
                .toUriString();

        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }

    private static String message(AuthenticationException exception) {
        return exception instanceof OAuth2AuthenticationException oauth && OWN_CODES.contains(oauth.getError().getErrorCode())
                ? exception.getMessage() : "Google sign-in could not be completed. Please try again.";
    }
}
