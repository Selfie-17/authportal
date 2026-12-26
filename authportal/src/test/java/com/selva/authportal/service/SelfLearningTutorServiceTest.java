package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.TooManyRequestsException;
import com.selva.authportal.service.SelfLearningTutorService.ChatMessage;
import com.selva.authportal.service.SelfLearningTutorService.TutorRequest;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses a pretend AI provider on this computer; no real provider is contacted. */
class SelfLearningTutorServiceTest {

    private HttpServer provider;
    private volatile int status = 200;
    private volatile String body;
    private volatile String key;
    private volatile String address;
    private int calls;

    @BeforeEach
    void start() throws Exception {
        provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        provider.createContext("/", x -> {
            calls++;
            address = x.getRequestURI().toString();
            key = x.getRequestHeaders().getFirst("x-goog-api-key");
            body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] reply = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"A loop repeats.\"}]}}]}".getBytes();
            x.sendResponseHeaders(status, reply.length);
            x.getResponseBody().write(reply);
            x.close();
        });
        provider.start();
    }

    @AfterEach
    void stop() {
        provider.stop(0);
    }

    private SelfLearningTutorService service(TutorUsage usage) {
        SelfLearningTutorService s = new SelfLearningTutorService(new ObjectMapper(), usage);
        ReflectionTestUtils.setField(s, "geminiApiKey", "fake-key");
        ReflectionTestUtils.setField(s, "geminiModel", "test-model");
        ReflectionTestUtils.setField(s, "geminiUrl", "http://127.0.0.1:" + provider.getAddress().getPort());
        ReflectionTestUtils.setField(s, "ollamaUrl", "");
        return s;
    }

    private static TutorRequest question(String text, List<ChatMessage> history) {
        return new TutorRequest("C", "C", "Loops", "en", "", text, history);
    }

    @Test
    void longChatsAreShortenedAndTheKeyIsNotInTheAddress() {
        List<ChatMessage> history = IntStream.range(0, 40)
                .mapToObj(i -> new ChatMessage("user", "old" + i + "-" + "x".repeat(5000))).toList();
        var reply = service(new TutorUsage(5, 50, 100)).ask(1L, question("What is a loop?", history));

        assertThat(reply.reply()).isEqualTo("A loop repeats.");
        assertThat(address).doesNotContain("fake-key");
        assertThat(key).isEqualTo("fake-key");
        assertThat(body).contains("old34-", "old39-").doesNotContain("old33-").hasSizeLessThan(15_000);
    }

    @Test
    void aVeryLongQuestionIsRefusedBeforeTheProviderIsCalled() {
        assertThatThrownBy(() -> service(new TutorUsage(5, 50, 100)).ask(1L, question("x".repeat(2001), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(calls).isZero();
    }

    @Test
    void aProviderFailureGivesAFriendlyAnswer() {
        status = 429;
        var reply = service(new TutorUsage(5, 50, 100)).ask(1L, question("Why?", null));
        assertThat(reply.configured()).isTrue();
        assertThat(reply.reply()).contains("could not answer right now");
    }

    @Test
    void limitsApplyPerPersonAndForEveryone() {
        SelfLearningTutorService s = service(new TutorUsage(2, 50, 3));
        s.ask(1L, question("a", null));
        s.ask(1L, question("b", null));
        assertThatThrownBy(() -> s.ask(1L, question("c", null))).isInstanceOf(TooManyRequestsException.class)
                .hasMessageContaining("wait a moment");
        s.ask(2L, question("d", null));
        assertThatThrownBy(() -> s.ask(3L, question("e", null))).isInstanceOf(TooManyRequestsException.class)
                .hasMessageContaining("college");
        assertThat(calls).isEqualTo(3);
    }

    @Test
    void theDailyCountStartsAgainAtMidnightInIndia() {
        Instant[] now = {Instant.parse("2026-12-26T18:29:00Z")};
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneId.of("Asia/Kolkata"); }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now[0]; }
        };
        TutorUsage usage = new TutorUsage(5, 1, 100, clock);
        usage.take(1L);
        assertThatThrownBy(() -> usage.take(1L)).isInstanceOf(TooManyRequestsException.class);
        now[0] = Instant.parse("2026-12-26T18:30:00Z");
        usage.take(1L);
    }
}
