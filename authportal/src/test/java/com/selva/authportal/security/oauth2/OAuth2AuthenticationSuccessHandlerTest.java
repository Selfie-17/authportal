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
}
