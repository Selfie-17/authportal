package com.selva.authportal.security.oauth2;

import org.springframework.security.core.AuthenticationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.util.List;

/**
 * OAuth2 success handler that initiates a secure one-time code exchange.
 * Ensures the authenticated user is persisted in the database and generates
 * a short-lived, single-use exchange code for the frontend callback.
 * Note: Does NOT pass JWT in the redirect URL.
 */
@Slf4j
@Component
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final List<String> configuredOrigins;
    private final String publicBaseUrl;
    private final OAuth2ExchangeCodeStore exchangeCodeStore;
    private final CustomOAuth2UserService customOAuth2UserService;

    public OAuth2AuthenticationSuccessHandler(
            String frontendUrl,
            OAuth2ExchangeCodeStore exchangeCodeStore,
            CustomOAuth2UserService customOAuth2UserService
    ) {
        this(frontendUrl, "", exchangeCodeStore, customOAuth2UserService);
    }

    @Autowired
    public OAuth2AuthenticationSuccessHandler(
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String frontendUrl,
            @Value("${app.public-base-url:}") String publicBaseUrl,
            OAuth2ExchangeCodeStore exchangeCodeStore,
            CustomOAuth2UserService customOAuth2UserService
    ) {
        this.configuredOrigins = OAuth2FrontendUrlResolver.parseOrigins(frontendUrl);
        this.publicBaseUrl = publicBaseUrl;
        this.exchangeCodeStore = exchangeCodeStore;
        this.customOAuth2UserService = customOAuth2UserService;
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication
    ) throws IOException {
        String frontendUrl = OAuth2FrontendUrlResolver.resolveFrontendUrl(request, configuredOrigins, publicBaseUrl);
        String email;
        Object principal = authentication.getPrincipal();

        try {
            if (principal instanceof OAuth2UserPrincipal customPrincipal) {
                email = customPrincipal.getUser().getEmail();
            } else if (principal instanceof OidcUser oidcUser) {
                // CustomOidcUserService validated and processed this account before authentication succeeded.
                email = oidcUser.getEmail().trim().toLowerCase();
            } else if (principal instanceof OAuth2User oAuth2User) {
                // Ensure user is provisioned or linked in database
                OAuth2User processed = customOAuth2UserService.processOAuth2User(oAuth2User);
                email = processed.getName();
            } else {
                email = authentication.getName();
            }
        } catch (Exception ex) {
            log.error("google_sign_in result=processing_failed", ex);
            String targetUrl = UriComponentsBuilder.fromUriString(frontendUrl + "/login")
                    .queryParam("error", "oauth_failed")
                    .queryParam("message", ex instanceof AuthenticationException
                            ? ex.getMessage() : "Google sign-in could not be completed. Please try again.")
                    .encode().build()
                    .toUriString();
            clearAuthenticationAttributes(request);
            getRedirectStrategy().sendRedirect(request, response, targetUrl);
            return;
        }

        // Generate short-lived, single-use exchange code
        boolean verifiedEmail = principal instanceof OAuth2User providerUser
                && Boolean.TRUE.equals(providerUser.getAttribute("email_verified"));
        String exchangeCode = exchangeCodeStore.createCode(email, verifiedEmail);

        // Redirect to React frontend callback without exposing JWT
        String targetUrl = UriComponentsBuilder.fromUriString(frontendUrl + "/oauth2/callback")
                .queryParam("code", exchangeCode)
                .build()
                .toUriString();

        clearAuthenticationAttributes(request);
        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }
}
