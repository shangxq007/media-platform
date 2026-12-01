package com.example.platform.config.render;

import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Label;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Owner-scoped local trial. The provider never receives project or source metadata. */
@Service
public final class ShotLabelModelTrial {
    private static final String MODEL = "qwen2.5vl:3b";
    private static final URI LOOPBACK = URI.create("http://127.0.0.1:11439");
    private static final String SOURCE = "8e1f941f8df760045166756b96cca9a0b5d0bbf4e3177c4bd8c1981193cf65b7";
    private static final Map<String, String> FIXTURE_PNG = Map.of(
            "18432", "09eb9f91ad1a75e1976e8fb4c176d2402969616ce50d319c896cd34a0fcaab27",
            "55296", "fc0438fbea22b01843da2114c7fc548698e67a64d4f1cd04777e67ec8bc01d26",
            "92160", "0a11ed13e6f5748c3cfd46bf99dacb6b1dca35bff8d90aa262da77daecc9f195");
    private static final String PROMPT = """
            Classify a single editorial frame, based only on visible pixels.
            INTERVIEW needs visible interview cues, such as a person holding a microphone or recorder toward another.
            GARDEN_WIDE needs a wide view of a garden setting.
            CHAPTER_OPENING needs visible chapter-title evidence, not a guess about timeline placement.
            OTHER requires positively visible evidence of a different kind of shot.
            Choose INSUFFICIENT_EVIDENCE if the image is blank, ambiguous, or has no visible cues.
            Return one JSON object with classification first and then reason. State the visible cue
            or why there is none in at most 12 words. Do not identify any person or infer attributes.
            """;
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(90);
    private final String approvedTenant;
    private final String digest;
    private final ShotRepresentativeFrames frames;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null)).build();
    private final Semaphore inference = new Semaphore(1);

    public ShotLabelModelTrial(ShotRepresentativeFrames frames,
            @Value("${app.ai.shot-label-trial.tenant:}") String approvedTenant,
            @Value("${app.ai.shot-label-trial.model-digest:}") String digest) {
        this.frames = frames;
        this.approvedTenant = approvedTenant;
        this.digest = digest;
    }

    public enum Failure { NOT_PERMITTED, FRAME_MISMATCH, MODEL_UNAVAILABLE, INVALID_MODEL_OUTPUT, BUSY }
    public static final class Rejected extends RuntimeException {
        public final Failure failure;
        private Rejected(Failure failure) { this.failure = failure; }
    }

    public enum Outcome { SUGGESTED, INSUFFICIENT_EVIDENCE }
    record Prediction(Outcome outcome, Label label, String reason) {}
    public record Observation(UUID requestId, ShotRepresentativeFrames.Evidence evidence,
                              String model, String modelDigest, Outcome outcome, Label label, String reason) {}

    public Observation suggest(String tenant, String project, String revision, String hash, String track, String clip,
                               UUID requestId, String visiblePngSha256) {
        if (approvedTenant.isBlank() || !approvedTenant.equals(tenant)) throw new Rejected(Failure.NOT_PERMITTED);
        if (!digest.matches("sha256:[0-9a-f]{64}")) throw new Rejected(Failure.MODEL_UNAVAILABLE);
        var frame = frames.read(tenant, project, revision, hash, track, clip);
        verifyDispatch(frame, visiblePngSha256);
        if (!inference.tryAcquire()) throw new Rejected(Failure.BUSY);
        try {
            verifyModel(getTags(), digest);
            byte[] payload = JSON.writeValueAsBytes(request(frame.png()));
            String body = call(HttpRequest.newBuilder(LOOPBACK.resolve("/api/generate"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload)));
            JsonNode response;
            try {
                response = JSON.readTree(body);
            } catch (IOException malformed) {
                throw new Rejected(Failure.INVALID_MODEL_OUTPUT);
            }
            if (!MODEL.equals(response.path("model").asText()) || !response.path("done").asBoolean()
                    || !response.path("response").isTextual()) {
                throw new Rejected(Failure.INVALID_MODEL_OUTPUT);
            }
            var prediction = prediction(response.path("response").textValue());
            return new Observation(requestId, frame.evidence(), MODEL, digest,
                    prediction.outcome(), prediction.label(), prediction.reason());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Rejected(Failure.MODEL_UNAVAILABLE);
        } catch (IOException missing) {
            throw new Rejected(Failure.MODEL_UNAVAILABLE);
        } finally {
            inference.release();
        }
    }

    static void verifyDispatch(ShotRepresentativeFrames.Frame frame, String visiblePngSha256) {
        var evidence = frame.evidence();
        String actual = HexFormat.of().formatHex(ShotRepresentativeFrames.sha256(frame.png()));
        String approved = FIXTURE_PNG.get(evidence.nativePts());
        if (!SOURCE.equals(evidence.sourceDigest()) || !"1/12288".equals(evidence.timeBase())
                || !actual.equals(approved) || !actual.equals(evidence.pngSha256())) {
            throw new Rejected(Failure.NOT_PERMITTED);
        }
        if (!actual.equals(visiblePngSha256)) throw new Rejected(Failure.FRAME_MISMATCH);
    }

    private JsonNode getTags() throws IOException, InterruptedException {
        return JSON.readTree(call(HttpRequest.newBuilder(LOOPBACK.resolve("/api/tags")).GET()));
    }

    static void verifyModel(JsonNode tags, String expected) {
        for (var model : tags.path("models")) {
            String offered = model.path("digest").asText();
            String normalized = offered.startsWith("sha256:") ? offered : "sha256:" + offered;
            if (MODEL.equals(model.path("name").asText()) && expected.equals(normalized)) return;
        }
        throw new Rejected(Failure.MODEL_UNAVAILABLE);
    }

    private String call(HttpRequest.Builder request) throws IOException, InterruptedException {
        var response = http.send(request.timeout(REQUEST_TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 || response.body().length() > 100_000) throw new IOException("Local model request failed");
        return response.body();
    }

    static Map<String, Object> request(byte[] png) {
        var vocabulary = new java.util.ArrayList<>(Arrays.stream(Label.values()).map(Enum::name).toList());
        vocabulary.add(Outcome.INSUFFICIENT_EVIDENCE.name());
        // Ollama builds an ordered grammar from these properties. Map.of does not preserve
        // serialization order across JVMs, which can change what the model completes first.
        var properties = new LinkedHashMap<String, Object>();
        properties.put("classification", Map.of("type", "string", "enum", vocabulary));
        properties.put("reason", Map.of("type", "string", "minLength", 1, "maxLength", 160));
        var schema = Map.of("type", "object", "properties", properties,
                "required", List.of("classification", "reason"), "additionalProperties", false);
        return Map.of("model", MODEL, "prompt", PROMPT, "images", List.of(Base64.getEncoder().encodeToString(png)),
                "stream", false, "format", schema,
                "options", Map.of("temperature", 0, "seed", 63, "num_predict", 128, "num_ctx", 2048));
    }

    static Prediction prediction(String raw) {
        try {
            var node = JSON.readTree(raw);
            if (node == null || !node.isObject() || node.size() != 2 || !node.path("classification").isTextual()
                    || !node.path("reason").isTextual()) throw new Rejected(Failure.INVALID_MODEL_OUTPUT);
            String reason = node.path("reason").textValue().strip();
            if (reason.isEmpty() || reason.length() > 240 || reason.codePoints().anyMatch(Character::isISOControl)) {
                throw new Rejected(Failure.INVALID_MODEL_OUTPUT);
            }
            String label = node.path("classification").textValue();
            return Outcome.INSUFFICIENT_EVIDENCE.name().equals(label)
                    ? new Prediction(Outcome.INSUFFICIENT_EVIDENCE, null, reason)
                    : new Prediction(Outcome.SUGGESTED, Label.valueOf(label), reason);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new Rejected(Failure.INVALID_MODEL_OUTPUT);
        }
    }
}
