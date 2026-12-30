package com.selva.authportal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;

/**
 * Reads one page of a handwritten record with the Gemini API, for evaluator V3 only. One call is one request:
 * repeating it is up to RecordReader. The model never changes by itself, and the key is never logged or returned.
 */
@Component
public class GeminiReader {
    public static final String PROVIDER="Gemini API";
    /** Raise it when the prompt, the schema or the request changes, so that older readings are not used again. */
    static final int FORMAT=1;
    private static final int MAX_OUTPUT=8192;
    static final String FREE_TIER="The Gemini key is on Google's free tier. Switch on billing for its project in Google AI Studio.";

    /** AGAIN: worth another try. UNREADABLE: this page gives no text. STOP: the settings are wrong, so no page can work. */
    enum Kind { AGAIN, UNREADABLE, STOP }

    /** result: one fixed word for the log. The message never holds Google's words or student text. */
    static class Failure extends RuntimeException {
        final Kind kind;
        final String result;
        final Integer status;
        final long waitMs;

        Failure(Kind kind,String result,String message,Integer status,long waitMs) {
            super(message);
            this.kind=kind;
            this.result=result;
            this.status=status;
            this.waitMs=waitMs;
        }
    }

    /** blocks: [{kind, text}] in reading order. raw: Google's whole answer. */
    record Page(JsonNode blocks,List<String> unclear,String raw,Long input,Long output) {
        String text() {
            var parts=new StringJoiner("\n");
            for (JsonNode block:blocks) if (!block.path("text").asText().isBlank()) parts.add(block.path("text").asText().replace("\r","").replace("\0","").stripTrailing());
            return parts.toString();
        }
    }

    private final ObjectMapper mapper;
    private final String key,model,url,prompt,evaluationModel;
    private final Duration timeout;
    private final boolean billing;
    final int concurrency,retries;
    final long backoffMs;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build();

    public GeminiReader(ObjectMapper mapper,
                        @Value("${app.v3.gemini.api-key:}") String key,
                        @Value("${app.v3.gemini.model:gemini-3.5-flash-lite}") String model,
                        @Value("${app.v3.gemini.url:https://generativelanguage.googleapis.com}") String url,
                        @Value("${app.v3.gemini.billing-confirmed:false}") boolean billing,
                        @Value("${app.v3.gemini.timeout-seconds:120}") int timeout,
                        @Value("${app.v3.gemini.concurrency:3}") int concurrency,
                        @Value("${app.v3.gemini.retries:4}") int retries,
                        @Value("${app.v3.gemini.backoff-ms:2000}") long backoffMs,
                        @Value("${app.v3.evaluation-model:qwen3.5:9b}") String evaluationModel) throws IOException {
        this.mapper=mapper;
        this.key=key.trim();
        this.model=model.trim();
        this.url=url;
        this.billing=billing;
        this.timeout=Duration.ofSeconds(Math.clamp(timeout,1,600));
        this.concurrency=Math.clamp(concurrency,1,16);
        this.retries=Math.clamp(retries,0,10);
        this.backoffMs=Math.max(1,backoffMs);
        this.evaluationModel=evaluationModel;
        try (var in=GeminiReader.class.getResourceAsStream("/evaluator/gemini_page_prompt.txt")) {
            this.prompt=new String(Objects.requireNonNull(in).readAllBytes(),StandardCharsets.UTF_8).strip();
        }
    }

    /** Why V3 cannot be used now, or null. Student records are never sent before somebody has confirmed that the key is a paid one. */
    public String unavailable() {
        if (key.isEmpty()) return "V3 needs GEMINI_API_KEY in the settings of the portal.";
        if (!model.matches("[a-z0-9][a-z0-9.-]{2,80}")) return "V3 needs a valid GEMINI_OCR_MODEL in the settings of the portal.";
        if (!billing) return "V3 is waiting for billing. Google may read and use what is sent with a free key, so student records are not sent. "
                +"Switch on billing in Google AI Studio, then set GEMINI_BILLING_CONFIRMED=true in the settings of the portal.";
        return null;
    }

    /** The settings that a job is queued with. Nothing secret. */
    public Map<String,Object> config() {
        var config=new LinkedHashMap<String,Object>();
        config.put("ocrProvider",PROVIDER);
        config.put("ocrModel",model);
        config.put("ocrFormat",FORMAT);
        config.put("pagesPerRequest",1);
        config.put("requestsAtOnce",concurrency);
        config.put("retries",retries);
        config.put("timeoutSeconds",timeout.toSeconds());
        config.put("evaluationModel",evaluationModel);
        return config;
    }

    String model() { return model; }

    /** Changes with everything that can change the text. */
    String configSha() {
        return sha((FORMAT+"\n"+model+"\n"+encode(request("",prompt))).getBytes(StandardCharsets.UTF_8));
    }

    static String sha(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private String encode(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot encode request",ex); }
    }

    private static Map<String,Object> request(String pdf,String prompt) {
        var text=Map.of("type","string");
        var kinds=List.of("question","text","code","output","table","diagram");
        var block=new TreeMap<String,Object>(Map.of("type","object","required",List.of("kind","text"),
                "properties",new TreeMap<>(Map.of("kind",new TreeMap<>(Map.of("type","string","enum",kinds)),"text",text))));
        var schema=new TreeMap<String,Object>(Map.of("type","object","required",List.of("blocks","unclear"),"properties",new TreeMap<>(Map.of(
                "blocks",new TreeMap<>(Map.of("type","array","items",block)),"unclear",new TreeMap<>(Map.of("type","array","items",text))))));
        return new TreeMap<>(Map.of(
                "contents",List.of(new TreeMap<>(Map.of("role","user","parts",List.of(
                        Map.of("inlineData",new TreeMap<>(Map.of("mimeType","application/pdf","data",pdf))),Map.of("text",prompt))))),
                "generationConfig",new TreeMap<>(Map.of("temperature",0,"maxOutputTokens",MAX_OUTPUT,"responseMimeType","application/json",
                        "responseJsonSchema",schema,"mediaResolution","MEDIA_RESOLUTION_HIGH","thinkingConfig",Map.of("thinkingLevel","low")))));
    }

    /** Only the page itself goes out: no student ID, file name or portal address. */
    Page read(byte[] pdf) {
        HttpResponse<String> response;
        try {
            response=http.send(HttpRequest.newBuilder(URI.create(url+"/v1beta/models/"+model+":generateContent")).timeout(timeout)
                    .header("Content-Type","application/json").header("x-goog-api-key",key)
                    .POST(HttpRequest.BodyPublishers.ofString(encode(request(Base64.getEncoder().encodeToString(pdf),prompt)))).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException ex) {
            throw new Failure(Kind.AGAIN,"timeout","Gemini did not answer in time.",null,0);
        } catch (IOException ex) {
            throw new Failure(Kind.AGAIN,"no_connection","Gemini could not be reached.",null,0);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Failure(Kind.AGAIN,"interrupted","The portal was stopped.",null,0);
        }
        JsonNode body;
        try { body=mapper.readTree(response.body()); } catch (JsonProcessingException ex) { body=mapper.createObjectNode(); }
        if (response.statusCode()!=200) throw refused(response,body);
        return page(body,response.body());
    }

    private static Failure refused(HttpResponse<String> response,JsonNode body) {
        int status=response.statusCode();
        if (status==429) {
            long wait=response.headers().firstValue("Retry-After").map(GeminiReader::seconds).orElse(0L);
            for (JsonNode detail:body.path("error").path("details")) {
                wait=Math.max(wait,seconds(detail.path("retryDelay").asText("")));
                for (JsonNode quota:detail.path("violations")) {
                    if (quota.path("quotaId").asText().contains("FreeTier")) return new Failure(Kind.STOP,"free_tier",FREE_TIER,429,wait);
                }
            }
            return new Failure(Kind.AGAIN,"rate_limited","The rate limit of the Gemini key was reached.",429,wait);
        }
        if (status>=500 || status==408) {
            return new Failure(Kind.AGAIN,"unavailable","Gemini was overloaded or not available.",status,
                    response.headers().firstValue("Retry-After").map(GeminiReader::seconds).orElse(0L));
        }
        String why=switch (status) {
            case 401,403 -> "Gemini refused the key. Check GEMINI_API_KEY.";
            case 404 -> "Gemini does not know this model. Check GEMINI_OCR_MODEL.";
            default -> body.toString().contains("API_KEY_INVALID") ? "Gemini refused the key. Check GEMINI_API_KEY."
                    : "Gemini refused the request (HTTP "+status+").";
        };
        return new Failure(Kind.STOP,"refused",why,status,0);
    }

    /** "18310s", "1.5s" or "30" as milliseconds. A date or anything else is 0. */
    static long seconds(String text) {
        return text.matches("\\d{1,7}(\\.\\d{1,9})?s?") ? (long) (Double.parseDouble(text.replace("s",""))*1000) : 0;
    }

    private Page page(JsonNode body,String raw) {
        var candidate=body.path("candidates").path(0);
        String finish=candidate.path("finishReason").asText("");
        // A well-known program can look like a quotation to Google. Another try often works, unlike with the safety filter.
        if ("RECITATION".equals(finish)) throw new Failure(Kind.AGAIN,"recitation","Gemini did not copy this page.",200,0);
        if ("MAX_TOKENS".equals(finish)) throw new Failure(Kind.UNREADABLE,"stopped_early","The text of this page was too long for one answer.",200,0);
        if (body.path("promptFeedback").has("blockReason") || !finish.isEmpty() && !"STOP".equals(finish))
            throw new Failure(Kind.UNREADABLE,"blocked","Gemini did not read this page.",200,0);
        var text=new StringBuilder();
        for (JsonNode part:candidate.path("content").path("parts")) if (!part.path("thought").asBoolean()) text.append(part.path("text").asText());
        JsonNode answer;
        try { answer=mapper.readTree(text.toString()); } catch (JsonProcessingException ex) { answer=null; }
        if (answer==null || !answer.path("blocks").isArray() || !answer.path("unclear").isArray())
            throw new Failure(Kind.AGAIN,"not_json","Gemini answered in the wrong form.",200,0);
        for (JsonNode block:answer.path("blocks")) {
            if (!block.path("kind").isTextual() || !block.path("text").isTextual())
                throw new Failure(Kind.AGAIN,"not_json","Gemini answered in the wrong form.",200,0);
        }
        var unclear=new ArrayList<String>();
        answer.path("unclear").forEach(note -> { if (!note.asText().isBlank()) unclear.add(note.asText().substring(0,Math.min(300,note.asText().length()))); });
        var usage=body.path("usageMetadata");
        return new Page(answer.path("blocks"),unclear.subList(0,Math.min(50,unclear.size())),raw,tokens(usage,"promptTokenCount"),
                usage.has("candidatesTokenCount") ? Long.valueOf(usage.path("candidatesTokenCount").asLong()+usage.path("thoughtsTokenCount").asLong()) : null);
    }

    private static Long tokens(JsonNode usage,String name) {
        return usage.path(name).isNumber() ? usage.path(name).asLong() : null;
    }
}
