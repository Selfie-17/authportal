package com.selva.authportal.service;

import com.selva.authportal.exception.TooManyRequestsException;
import java.util.concurrent.Semaphore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Backend AI Tutor service for Self Learning.
 * Reads optional server-side LLM configuration (Gemini API key or Ollama URL)
 * from environment properties and never exposes credentials to the frontend.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SelfLearningTutorService {

    private static final int MAX_TEXT = 2000;
    private static final int MAX_HISTORY = 6;
    private static final int MAX_ANSWER_TOKENS = 2048;

    private final ObjectMapper objectMapper;
    private final TutorUsage usage;
    /** Each answer holds a server thread, so only a few run together. */
    private final Semaphore running = new Semaphore(10);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Value("${app.tutor.gemini-api-key:}")
    private String geminiApiKey = "";

    @Value("${app.tutor.gemini-url:https://generativelanguage.googleapis.com}")
    private String geminiUrl;

    @Value("${app.tutor.gemini-model:gemini-2.0-flash}")
    private String geminiModel;

    @Value("${app.tutor.ollama-url:}")
    private String ollamaUrl = "";

    @Value("${app.tutor.ollama-model:llama3.2}")
    private String ollamaModel;

    public record ChatMessage(String role, String content) {}

    public record TutorRequest(
            String courseName,
            String courseLang,
            String topicTitle,
            String language,
            String currentPart,
            String question,
            List<ChatMessage> history
    ) {}

    public record TutorResponse(boolean configured, String provider, String reply) {}

    public TutorResponse ask(Long userId, TutorRequest req) {
        String lang = "te".equalsIgnoreCase(req.language()) ? "te" : "en";
        String question = req.question() == null ? "" : req.question().strip();
        if (question.isEmpty()) {
            throw new IllegalArgumentException("Question cannot be empty.");
        }
        if (question.length() > MAX_TEXT) {
            throw new IllegalArgumentException("Please shorten your question to " + MAX_TEXT + " characters.");
        }
        boolean configured = !geminiApiKey.isBlank() || !ollamaUrl.isBlank();
        if (!configured) {
            return new TutorResponse(false, "none", "te".equals(lang)
                    ? "AI Tutor ప్రస్తుతం ఆఫ్‌లైన్‌లో ఉంది. మీ ప్రశ్నను నోట్‌బుక్‌లో రాసుకుని క్లాస్‌లో అడగండి."
                    : "The AI Tutor is not configured on the server yet. Note your question in your notebook and bring it to class.");
        }
        usage.take(userId);
        if (!running.tryAcquire()) {
            throw new TooManyRequestsException("The AI Tutor is helping many students right now. Please try again in a moment.", 15);
        }
        try {
            return answer(req, lang, question);
        } finally {
            running.release();
        }
    }

    private TutorResponse answer(TutorRequest req, String lang, String question) {
        List<ChatMessage> history = recent(req.history());

        String systemPrompt = buildSystemPrompt(req, lang);

        if (!geminiApiKey.isBlank()) {
            String reply = callGemini(systemPrompt, history, question);
            if (reply != null) {
                return new TutorResponse(true, "gemini", reply);
            }
        }

        if (!ollamaUrl.isBlank()) {
            String reply = callOllama(systemPrompt, history, question);
            if (reply != null) {
                return new TutorResponse(true, "ollama", reply);
            }
        }

        return new TutorResponse(true, "none", "te".equals(lang)
                ? "ప్రస్తుతం సమాధానం రాలేదు. కాసేపటి తర్వాత మళ్ళీ ప్రయత్నించండి."
                : "The AI Tutor could not answer right now. Please try again in a little while.");
    }

    /** Only the last few messages are sent, each shortened. */
    private static List<ChatMessage> recent(List<ChatMessage> history) {
        if (history == null) return List.of();
        List<ChatMessage> usable = history.stream()
                .filter(m -> m != null && m.content() != null && !m.content().isBlank()).toList();
        return usable.subList(Math.max(0, usable.size() - MAX_HISTORY), usable.size()).stream()
                .map(m -> new ChatMessage(m.role(), shorten(m.content().strip(), MAX_TEXT))).toList();
    }

    private static String shorten(String text, int max) {
        return text == null ? "" : text.length() > max ? text.substring(0, max) : text;
    }

    private String buildSystemPrompt(TutorRequest req, String lang) {
        String course = req.courseName() != null ? shorten(req.courseName(), 200) : "Programming";
        String progLang = req.courseLang() != null ? shorten(req.courseLang(), 50) : "C";
        String topic = shorten(req.topicTitle(), 200);
        String part = req.currentPart() != null ? req.currentPart() : "";
        if (part.length() > 6000) {
            part = part.substring(0, 6000);
        }
        String languageInstruction = "te".equals(lang)
                ? "Respond clearly in Telugu (using English technical terms like variable, loop, function, class where natural)."
                : "Respond clearly in simple, beginner-friendly English.";

        return "You are a patient programming tutor for the course \"" + course + "\" (" + progLang + "). "
                + (topic.isBlank() ? "" : "The student is currently studying topic \"" + topic + "\". ")
                + languageInstruction + " "
                + "Keep answers concise, accurate, and aligned with the current lesson part. "
                + "Never ask for phone numbers, email addresses, passwords, or tokens. "
                + (part.isBlank() ? "" : "\n\nCurrent lesson excerpt:\n\"\"\"\n" + part + "\n\"\"\"");
    }

    private String callGemini(String systemPrompt, List<ChatMessage> history, String question) {
        try {
            StringBuilder prompt = new StringBuilder(systemPrompt).append("\n\n");
            if (history != null) {
                for (ChatMessage m : history) {
                    if (m != null && m.content() != null && !m.content().isBlank()) {
                        String role = "assistant".equalsIgnoreCase(m.role()) ? "Tutor" : "Student";
                        prompt.append(role).append(": ").append(m.content().strip()).append("\n");
                    }
                }
            }
            prompt.append("Student: ").append(question).append("\nTutor:");

            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt.toString())))),
                    "generationConfig", Map.of("maxOutputTokens", MAX_ANSWER_TOKENS)
            );
            String endpoint = geminiUrl + "/v1beta/models/" + geminiModel + ":generateContent";

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(25))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", geminiApiKey.trim())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonNode root = objectMapper.readTree(response.body());
                JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
                if (!textNode.isMissingNode() && !textNode.asText().isBlank()) {
                    return textNode.asText().trim();
                }
            } else {
                log.warn("Gemini tutor returned status {}", response.statusCode());
            }
        } catch (Exception e) {
            log.warn("Gemini tutor call failed: {}", e.getClass().getSimpleName());
        }
        return null;
    }

    private String callOllama(String systemPrompt, List<ChatMessage> history, String question) {
        try {
            List<Map<String, String>> messages = new java.util.ArrayList<>();
            messages.add(Map.of("role", "system", "content", systemPrompt));
            if (history != null) {
                for (ChatMessage m : history) {
                    if (m != null && m.content() != null && !m.content().isBlank()) {
                        String role = "assistant".equalsIgnoreCase(m.role()) ? "assistant" : "user";
                        messages.add(Map.of("role", role, "content", m.content().strip()));
                    }
                }
            }
            messages.add(Map.of("role", "user", "content", question));

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", ollamaModel);
            body.put("stream", false);
            body.put("options", Map.of("num_predict", MAX_ANSWER_TOKENS));
            body.put("messages", messages);

            String base = ollamaUrl.trim().replaceAll("/+$", "");
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/api/chat"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonNode root = objectMapper.readTree(response.body());
                String reply = root.path("message").path("content").asText("");
                if (!reply.isBlank()) {
                    return reply.trim();
                }
            } else {
                log.warn("Ollama tutor returned status {}", response.statusCode());
            }
        } catch (Exception e) {
            log.warn("Ollama tutor call failed: {}", e.getClass().getSimpleName());
        }
        return null;
    }
}
