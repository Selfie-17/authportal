package com.selva.authportal.email;

import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.model.EmailAutomationConfig;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.EmailAutomationConfigRepository;
import com.selva.authportal.security.SecretCipher;
import com.selva.authportal.service.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Connecting the sending account, with Google replaced by canned replies. */
class GmailRestApiServiceTest {

    private static final String CALLBACK = "https://portal.example.test/oauth/gmail-callback";
    private static final String TOKEN = "https://oauth2.googleapis.com/token";
    private static final String USERINFO = "https://openidconnect.googleapis.com/v1/userinfo";

    private final EmailAutomationConfigRepository configs = mock(EmailAutomationConfigRepository.class);
    private final SecretCipher cipher = new SecretCipher("", "test-secret");
    private final User admin = User.builder().id(1L).email("admin@example.test").build();
    private final User other = User.builder().id(2L).email("other@example.test").build();
    private final EmailAutomationConfig config = EmailAutomationConfig.builder().id(1L).build();
    private MockRestServiceServer google;
    private GmailRestApiService service;
    private RestClient.Builder http;

    @BeforeEach
    void setUp() {
        http = RestClient.builder();
        google = MockRestServiceServer.bindTo(http).build();
        when(configs.findFirstByOrderByIdAsc()).thenReturn(Optional.of(config));
        service = new GmailRestApiService("client", "secret", "", "https://portal.example.test", configs, cipher,
                mock(AuditService.class), http);
    }

    private String state(User user) {
        return UriComponentsBuilder.fromUriString(service.buildAuthorizationUrl(CALLBACK, user)).build().getQueryParams().getFirst("state");
    }

    @Test
    void aFaultAtGoogleMayBeRepeatedButARefusedConnectionMayNot() {
        var connected = new GmailRestApiService("client", "secret", "refresh", "https://portal.example.test", configs, cipher, mock(AuditService.class), http);
        google.expect(requestTo(TOKEN)).andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());
        google.expect(requestTo(TOKEN)).andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withException(new java.net.SocketTimeoutException()));
        google.expect(requestTo(TOKEN)).andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest());
        for (boolean temporary : new boolean[]{true, true, false}) {
            assertThatThrownBy(connected::getValidAccessToken).isInstanceOfSatisfying(com.selva.authportal.exception.EmailDeliveryException.class,
                    e -> assertThat(e.isTemporary()).isEqualTo(temporary));
        }
    }

    @Test
    void onlyThePortalsOwnReturnAddressIsAllowed() {
        for (String bad : new String[]{"https://evil.test/oauth/gmail-callback", CALLBACK + "/x", "http://portal.example.test/oauth/gmail-callback"}) {
            assertThatThrownBy(() -> service.buildAuthorizationUrl(bad, admin)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theStateWorksOnceForTheSameAdministratorOnly() {
        String state = state(admin);
        assertThat(state).hasSizeGreaterThan(40).isNotEqualTo(state(admin));
        for (String bad : new String[]{null, "", "guess", state}) { // the first state was replaced by the second
            assertThatThrownBy(() -> service.exchangeAuthorizationCode("code", CALLBACK, bad, admin)).isInstanceOf(IllegalArgumentException.class);
        }
        String stolen = state(admin);
        assertThatThrownBy(() -> service.exchangeAuthorizationCode("code", CALLBACK, stolen, other)).isInstanceOf(IllegalArgumentException.class);
        verify(configs, never()).save(any());
        google.verify(); // Google was never contacted
    }

    @Test
    void theTokenIsStoredEncryptedAndCannotBeReplayed() {
        google.expect(requestTo(TOKEN)).andRespond(withSuccess("{\"access_token\":\"a\",\"refresh_token\":\"refresh-1\"}", MediaType.APPLICATION_JSON));
        google.expect(requestTo(USERINFO)).andRespond(withSuccess("{\"email\":\"sender@example.test\"}", MediaType.APPLICATION_JSON));
        String state = state(admin);
        assertThat(service.exchangeAuthorizationCode("code", CALLBACK, state, admin)).containsEntry("connectedEmail", "sender@example.test");
        assertThat(config.getGmailRefreshToken()).startsWith("enc:v1:").doesNotContain("refresh-1");
        assertThat(service.getEffectiveRefreshToken()).isEqualTo("refresh-1");
        assertThatThrownBy(() -> service.exchangeAuthorizationCode("code", CALLBACK, state, admin)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFailedConnectionKeepsTheOldAccountAndHidesGooglesReply() {
        config.setGmailRefreshToken("old-plain");
        config.setGmailConnectedEmail("old@example.test");
        google.expect(requestTo(TOKEN)).andRespond(withBadRequest().body("{\"secret\":\"detail\"}"));
        assertThatThrownBy(() -> service.exchangeAuthorizationCode("code", CALLBACK, state(admin), admin))
                .isInstanceOf(EmailDeliveryException.class).hasMessageNotContaining("detail");
        assertThat(config.getGmailConnectedEmail()).isEqualTo("old@example.test");
        assertThat(service.getEffectiveRefreshToken()).isEqualTo("old-plain");

        service.protectStoredToken();
        assertThat(config.getGmailRefreshToken()).startsWith("enc:v1:");
        assertThat(service.getEffectiveRefreshToken()).isEqualTo("old-plain");
    }
}
