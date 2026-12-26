package com.selva.authportal.email;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.model.EmailAutomationConfig;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.EmailAutomationConfigRepository;
import com.selva.authportal.security.SecretCipher;
import com.selva.authportal.security.oauth2.OAuth2FrontendUrlResolver;
import com.selva.authportal.service.AuditService;
import com.selva.authportal.util.LogSafe;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service that integrates directly with Google's Gmail REST API (v1) over HTTPS (Port 443).
 *
 * Why this is crucial:
 * Cloud platforms like Render explicitly block outbound traffic on SMTP ports 25, 465, and 587
 * on their Free Tier. Communicating over standard HTTPS (Port 443) completely bypasses Render's
 * firewall blocks and allows reliable, instantaneous email delivery directly from the user's
 * institutional/admin Gmail account.
 */
@Slf4j
@Service
public class GmailRestApiService {

    private static final String GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String GMAIL_SEND_URL = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send";
    // The "email" permission allows this address; the Gmail profile would need a wider one.
    private static final String GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo";
    private static final String GMAIL_AUTH_SCOPE = "https://www.googleapis.com/auth/gmail.send";

    private final String clientId;
    private final String clientSecret;
    private final String envRefreshToken;
    private final EmailAutomationConfigRepository automationConfigRepository;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    private final List<String> callbacks;
    private final SecretCipher cipher;
    private final AuditService audit;

    /** One connection attempt of one administrator. */
    private record Attempt(Long adminId, String redirectUri, Instant expires) {}
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    // In-memory token cache
    private volatile String cachedAccessToken;
    private volatile Instant tokenExpiresAt = Instant.EPOCH;

    private static RestClient.Builder http() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(30_000);
        return RestClient.builder().requestFactory(factory);
    }

    @Autowired
    public GmailRestApiService(
            @Value("${spring.security.oauth2.client.registration.google.client-id:${GOOGLE_CLIENT_ID:}}") String clientId,
            @Value("${spring.security.oauth2.client.registration.google.client-secret:${GOOGLE_CLIENT_SECRET:}}") String clientSecret,
            @Value("${app.mail.gmail.refresh-token:${GMAIL_REFRESH_TOKEN:}}") String envRefreshToken,
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String frontendOrigins,
            EmailAutomationConfigRepository automationConfigRepository,
            SecretCipher cipher,
            AuditService audit
    ) {
        this(clientId, clientSecret, envRefreshToken, frontendOrigins, automationConfigRepository, cipher, audit, http());
    }

    GmailRestApiService(String clientId, String clientSecret, String envRefreshToken, String frontendOrigins,
                        EmailAutomationConfigRepository automationConfigRepository, SecretCipher cipher, AuditService audit,
                        RestClient.Builder http) {
        this.clientId = (clientId != null) ? clientId.trim() : "";
        this.clientSecret = (clientSecret != null) ? clientSecret.trim() : "";
        this.envRefreshToken = (envRefreshToken != null) ? envRefreshToken.trim() : "";
        this.automationConfigRepository = automationConfigRepository;
        this.callbacks = OAuth2FrontendUrlResolver.parseOrigins(frontendOrigins).stream()
                .map(origin -> origin + "/oauth/gmail-callback").toList();
        this.cipher = cipher;
        this.audit = audit;
        this.restClient = http.build();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Checks if Gmail REST API is ready to dispatch emails over HTTPS (Port 443).
     */
    public boolean isConfigured() {
        if (clientId.isBlank() || clientSecret.isBlank()) {
            return false;
        }
        String refreshToken = getEffectiveRefreshToken();
        return refreshToken != null && !refreshToken.isBlank();
    }

    /**
     * Retrieves the active refresh token either from environment variables (Render/Docker)
     * or persisted in the database via the OAuth connection flow.
     */
    public String getEffectiveRefreshToken() {
        if (!envRefreshToken.isBlank() && !envRefreshToken.contains("your_refresh_token")) {
            return envRefreshToken;
        }
        try {
            return automationConfigRepository.findFirstByOrderByIdAsc()
                    .map(config -> cipher.decrypt(config.getGmailRefreshToken()))
                    .filter(t -> t != null && !t.isBlank())
                    .orElse(null);
        } catch (Exception e) {
            log.warn("gmail_connection result=unreadable error_type={}", e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Returns the connected Gmail address if known.
     */
    public String getConnectedEmail() {
        try {
            return automationConfigRepository.findFirstByOrderByIdAsc()
                    .map(EmailAutomationConfig::getGmailConnectedEmail)
                    .filter(e -> e != null && !e.isBlank())
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Dispatches a Jakarta Mail MimeMessage via Gmail REST API over HTTPS (Port 443).
     *
     * @param mimeMessage The fully constructed MIME message including all attachments and HTML body.
     * @return Google Gmail API message ID.
     */
    public String sendMimeMessage(MimeMessage mimeMessage) throws Exception {
        String accessToken = getValidAccessToken();

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        mimeMessage.writeTo(buffer);
        byte[] rawBytes = buffer.toByteArray();

        // Encode as URL-safe Base64 without padding as required by Gmail API
        String encodedRaw = Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes);

        String jsonPayload = objectMapper.writeValueAsString(Map.of("raw", encodedRaw));

        log.debug("Sending message via Gmail REST API (POST {})", GMAIL_SEND_URL);

        String responseBody = restClient.post()
                .uri(GMAIL_SEND_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonPayload)
                .retrieve()
                .body(String.class);

        JsonNode responseNode = objectMapper.readTree(responseBody);
        String messageId = responseNode.path("id").asText();
        log.info("Gmail REST API dispatch succeeded. Google Message-ID: {}", messageId);
        return messageId;
    }

    /**
     * Returns a valid Google OAuth2 access token, automatically refreshing it if expired.
     */
    public synchronized String getValidAccessToken() {
        if (cachedAccessToken != null && Instant.now().isBefore(tokenExpiresAt)) {
            return cachedAccessToken;
        }

        String refreshToken = getEffectiveRefreshToken();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalStateException("Gmail REST API cannot send email: No refresh token configured. " +
                    "Set GMAIL_REFRESH_TOKEN environment variable or connect via Google OAuth.");
        }

        log.info("Refreshing Google OAuth2 access token for Gmail API over HTTPS...");

        MultiValueMap<String, String> formData = new LinkedMultiValueMap<>();
        formData.add("client_id", clientId);
        formData.add("client_secret", clientSecret);
        formData.add("refresh_token", refreshToken);
        formData.add("grant_type", "refresh_token");

        try {
            String response = restClient.post()
                    .uri(GOOGLE_TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(formData)
                    .retrieve()
                    .body(String.class);

            JsonNode node = objectMapper.readTree(response);
            if (!node.has("access_token")) {
                throw new IllegalStateException("no access token in the reply");
            }

            this.cachedAccessToken = node.get("access_token").asText();
            long expiresIn = node.has("expires_in") ? node.get("expires_in").asLong() : 3600L;
            this.tokenExpiresAt = Instant.now().plusSeconds(Math.max(60L, expiresIn - 120L));
            log.info("Google OAuth2 access token refreshed successfully (expires in {}s).", expiresIn);
            return this.cachedAccessToken;

        } catch (Exception e) {
            // Google's reply can contain account details, so only its type is logged.
            log.error("gmail_token_refresh_failed type={}", e.getClass().getSimpleName());
            // Nothing was sent yet. Without an answer, or with a fault at Google, a later attempt may work.
            boolean temporary = e instanceof org.springframework.web.client.ResourceAccessException
                    || e instanceof org.springframework.web.client.RestClientResponseException reply
                    && (reply.getStatusCode().is5xxServerError() || reply.getStatusCode().value() == 429);
            throw new EmailDeliveryException(temporary ? "Google could not be reached, so the email was not sent. Try again later."
                    : "The Gmail connection was refused. An administrator must connect the account again.", null, temporary);
        }
    }

    /** The Google consent page, with a random state that works once, for ten minutes, for this administrator. */
    public String buildAuthorizationUrl(String redirectUri, User admin) {
        if (clientId.isBlank()) {
            throw new ConflictException("Google sign-in is not set up on the server.");
        }
        if (!callbacks.contains(redirectUri)) {
            throw new IllegalArgumentException("This return address is not allowed.");
        }
        attempts.values().removeIf(attempt -> attempt.expires().isBefore(Instant.now()) || attempt.adminId().equals(admin.getId()));
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        attempts.put(state, new Attempt(admin.getId(), redirectUri, Instant.now().plusSeconds(600)));
        return "https://accounts.google.com/o/oauth2/v2/auth?" +
                "client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8) +
                "&redirect_uri=" + URLEncoder.encode(redirectUri, StandardCharsets.UTF_8) +
                "&response_type=code" +
                "&scope=" + URLEncoder.encode(GMAIL_AUTH_SCOPE + " email profile", StandardCharsets.UTF_8) +
                "&access_type=offline" +
                "&prompt=consent" +
                "&state=" + state;
    }

    /** Stores the new sending account. Nothing changes unless Google confirms every step. */
    public synchronized Map<String, Object> exchangeAuthorizationCode(String code, String redirectUri, String state, User admin) {
        Attempt attempt = state == null ? null : attempts.remove(state);
        if (attempt == null || attempt.expires().isBefore(Instant.now()) || !attempt.adminId().equals(admin.getId())
                || !attempt.redirectUri().equals(redirectUri)) {
            audit.failed("GMAIL_CONNECT", "EMAIL_AUTOMATION", null, "invalid or expired state");
            throw new IllegalArgumentException("This connection attempt has expired or was not started by you. Start again from Email settings.");
        }
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Google returned no authorization code.");

        MultiValueMap<String, String> formData = new LinkedMultiValueMap<>();
        formData.add("client_id", clientId);
        formData.add("client_secret", clientSecret);
        formData.add("code", code);
        formData.add("grant_type", "authorization_code");
        formData.add("redirect_uri", redirectUri);
        String accessToken;
        String refreshToken;
        String address;
        long expiresIn;
        try {
            JsonNode node = objectMapper.readTree(restClient.post().uri(GOOGLE_TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(formData).retrieve().body(String.class));
            accessToken = node.path("access_token").asText("");
            refreshToken = node.path("refresh_token").asText("");
            expiresIn = node.path("expires_in").asLong(3600);
            address = objectMapper.readTree(restClient.get().uri(GOOGLE_USERINFO_URL)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).retrieve().body(String.class))
                    .path("email").asText("");
        } catch (Exception e) {
            log.error("gmail_connect_failed type={}", e.getClass().getSimpleName());
            audit.failed("GMAIL_CONNECT", "EMAIL_AUTOMATION", null, "Google refused the request");
            throw new EmailDeliveryException("Google did not complete the connection. Please try again.", null);
        }
        if (accessToken.isBlank() || refreshToken.isBlank() || address.isBlank()) {
            audit.failed("GMAIL_CONNECT", "EMAIL_AUTOMATION", null, "incomplete reply");
            throw new EmailDeliveryException("Google did not give permission to send email. Please try again.", null);
        }

        EmailAutomationConfig config = automationConfigRepository.findFirstByOrderByIdAsc()
                .orElseGet(() -> EmailAutomationConfig.builder().build());
        config.setGmailRefreshToken(cipher.encrypt(refreshToken));
        config.setGmailConnectedEmail(address);
        config.setUpdatedBy(admin.getEmail());
        automationConfigRepository.save(config);
        cachedAccessToken = accessToken;
        tokenExpiresAt = Instant.now().plusSeconds(Math.max(60L, expiresIn - 120L));
        audit.done("GMAIL_CONNECT", "EMAIL_AUTOMATION", config.getId(), LogSafe.email(address));
        return Map.of("success", true, "connectedEmail", address, "message", "The Gmail account is connected.");
    }

    /** Protects a token that an older version stored as plain text. */
    @EventListener(ApplicationReadyEvent.class)
    public void protectStoredToken() {
        automationConfigRepository.findFirstByOrderByIdAsc().ifPresent(config -> {
            String stored = config.getGmailRefreshToken();
            if (stored != null && !stored.isBlank() && !SecretCipher.isEncrypted(stored)) {
                config.setGmailRefreshToken(cipher.encrypt(stored));
                automationConfigRepository.save(config);
                log.info("The stored Gmail token is now encrypted.");
            }
        });
    }
}
