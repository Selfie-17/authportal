package com.selva.authportal.security.oauth2;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OAuth2AuthenticationSuccessHandlerTest {

    @Test
    void shouldRedirectAnAlreadyProcessedOidcUserWithoutProcessingAgain() throws Exception {
        var userService = mock(CustomOAuth2UserService.class);
        var codeStore = new OAuth2ExchangeCodeStore();
        var handler = new OAuth2AuthenticationSuccessHandler("https://portal.example", codeStore, userService);
        var oidcUser = mock(OidcUser.class);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(oidcUser);
        when(oidcUser.getEmail()).thenReturn("Faculty@rguktn.ac.in");
        when(oidcUser.getAttribute("email_verified")).thenReturn(true);

        var response = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(new MockHttpServletRequest(), response, authentication);

        String redirect = response.getRedirectedUrl();
        String prefix = "https://portal.example/oauth2/callback?code=";
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(redirect).startsWith(prefix);
        String code = redirect.substring(prefix.length());
        assertThat(codeStore.consumePayload(code)).hasValueSatisfying(payload -> {
            assertThat(payload.email()).isEqualTo("faculty@rguktn.ac.in");
            assertThat(payload.verifiedEmail()).isTrue();
        });
        assertThat(codeStore.consumeCode(code)).isEmpty();
        verifyNoInteractions(userService);
    }

    @Test
    void shouldResolveMatchingOriginFromMultipleConfiguredFrontendUrls() throws Exception {
        var userService = mock(CustomOAuth2UserService.class);
        var codeStore = new OAuth2ExchangeCodeStore();
        var handler = new OAuth2AuthenticationSuccessHandler(
                "https://arrive-zen-ethanol.ngrok-free.dev,http://localhost:5173,http://localhost",
                codeStore,
                userService
        );
        var oidcUser = mock(OidcUser.class);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(oidcUser);
        when(oidcUser.getEmail()).thenReturn("n210001@rguktn.ac.in");
        when(oidcUser.getAttribute("email_verified")).thenReturn(true);

        var request = new MockHttpServletRequest();
        request.setScheme("https");
        request.setServerName("arrive-zen-ethanol.ngrok-free.dev");
        request.setServerPort(443);

        var response = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(request, response, authentication);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl())
                .startsWith("https://arrive-zen-ethanol.ngrok-free.dev/oauth2/callback?code=");
    }

    @Test
    void shouldRedirectSuccessToPublicBaseUrlEvenWhenUpstreamHostIsLocalhost() throws Exception {
        var userService = mock(CustomOAuth2UserService.class);
        var codeStore = new OAuth2ExchangeCodeStore();
        var handler = new OAuth2AuthenticationSuccessHandler(
                "https://tunnel.example.ms,http://localhost:5173,http://localhost",
                "https://tunnel.example.ms/",
                codeStore,
                userService
        );
        var oidcUser = mock(OidcUser.class);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(oidcUser);
        when(oidcUser.getEmail()).thenReturn("n210001@rguktn.ac.in");
        when(oidcUser.getAttribute("email_verified")).thenReturn(true);

        var request = new MockHttpServletRequest();
        request.setScheme("https");
        request.setServerName("localhost");
        request.setServerPort(80);
        request.addHeader("X-Forwarded-Host", "localhost:80");
        request.addHeader("X-Forwarded-Proto", "https");

        var response = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(request, response, authentication);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl())
                .startsWith("https://tunnel.example.ms/oauth2/callback?code=");
    }

    @Test
    void shouldRedirectFailureToPublicBaseUrlEvenWhenUpstreamHostIsLocalhostOrUntrusted() throws Exception {
        var handler = new OAuth2AuthenticationFailureHandler(
                "https://tunnel.example.ms,http://localhost:5173,http://localhost",
                "https://tunnel.example.ms"
        );
        var request = new MockHttpServletRequest();
        request.setScheme("https");
        request.setServerName("evil.example.com");
        request.setServerPort(443);

        var response = new MockHttpServletResponse();
        handler.onAuthenticationFailure(
                request,
                response,
                new org.springframework.security.oauth2.core.OAuth2AuthenticationException("invalid_email")
        );

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl())
                .startsWith("https://tunnel.example.ms/login?error=oauth_failed");
    }

    @Test
    void shouldRejectUntrustedHostAndIgnoreInvalidPublicBaseUrl() {
        var origins = OAuth2FrontendUrlResolver.parseOrigins(
                "https://tunnel.example.ms,http://localhost:5173"
        );
        var untrusted = new MockHttpServletRequest();
        untrusted.setScheme("https");
        untrusted.setServerName("evil.example.com");
        untrusted.setServerPort(443);

        assertThat(OAuth2FrontendUrlResolver.resolveFrontendUrl(untrusted, origins, "javascript:alert(1)"))
                .isEqualTo("https://tunnel.example.ms");
        assertThat(OAuth2FrontendUrlResolver.resolveFrontendUrl(untrusted, origins, ""))
                .isEqualTo("https://tunnel.example.ms");
    }

    @Test
    void shouldSupportLocalDevCallbackWhenPublicBaseUrlIsEmpty() {
        var origins = OAuth2FrontendUrlResolver.parseOrigins(
                "https://tunnel.example.ms,http://localhost:5173"
        );
        var local = new MockHttpServletRequest();
        local.setScheme("http");
        local.setServerName("localhost");
        local.setServerPort(5173);

        assertThat(OAuth2FrontendUrlResolver.resolveFrontendUrl(local, origins, ""))
                .isEqualTo("http://localhost:5173");
    }
}
