package com.example.platform.ai.infrastructure;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.api.video.*;
import com.example.platform.ai.app.AiGatewayService;
import com.example.platform.ai.domain.*;
import com.example.platform.ai.infrastructure.video.*;
import com.example.platform.usage.api.ObservedRuntimeUsageEmissionPort;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CapabilityAvailabilityTest {
    @Test
    void unavailableDoesNotProduceAnyObservationOrTranslation() {
        var input = new SubtitleTranslationPort.SubtitleInput(1, 0, 1000, "original text");
        assertAll(
                () -> assertThrows(AiCapabilityUnavailable.class, () -> new NoopSpeechToTextProvider().transcribe(
                        new SpeechToTextPort.TranscribeRequest("local", "en", false, 1000))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> new NoopSubtitleTranslationProvider().translate(
                        new SubtitleTranslationPort.TranslationRequest(List.of(input), "en", "es"))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> new NoopSilenceDetectionProvider().detectSilence(
                        new SilenceDetectionPort.SilenceDetectionRequest("local", -30, 100))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> new NoopHighlightDetectionProvider().detectHighlights(
                        new HighlightDetectionPort.HighlightDetectionRequest("local", null, List.of(), 2, 1, 3))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> new NoopVideoUnderstandingProvider().analyze(
                        new VideoUnderstandingPort.VideoUnderstandingRequest("local", null, List.of(), 5, "summary"))));
    }

    @Test
    void observedEmptyIsNotUnavailable() {
        SpeechToTextPort speechToText = r -> new SpeechToTextPort.SpeechToTextResult("en", 10, List.of());
        SubtitleTranslationPort subtitleTranslation = r -> new SubtitleTranslationPort.TranslationResult("es", List.of());
        SilenceDetectionPort silenceDetection = r -> new SilenceDetectionPort.SilenceDetectionResult(10, 0, 0, List.of());
        HighlightDetectionPort highlightDetection = r -> new HighlightDetectionPort.HighlightDetectionResult(List.of(), "");
        VideoUnderstandingPort videoUnderstanding = r -> new VideoUnderstandingPort.VideoUnderstandingResult("", List.of(), List.of(), List.of());
        assertEquals(10, speechToText.transcribe(new SpeechToTextPort.TranscribeRequest("local", "en", false, 1000)).durationSeconds());
        assertTrue(subtitleTranslation.translate(new SubtitleTranslationPort.TranslationRequest(List.of(), "en", "es")).segments().isEmpty());
        assertTrue(silenceDetection.detectSilence(new SilenceDetectionPort.SilenceDetectionRequest("local", -30, 100)).regions().isEmpty());
        assertTrue(highlightDetection.detectHighlights(new HighlightDetectionPort.HighlightDetectionRequest("local", null, List.of(), 2, 1, 3)).highlights().isEmpty());
        assertTrue(videoUnderstanding.analyze(new VideoUnderstandingPort.VideoUnderstandingRequest("local", null, List.of(), 5, "summary")).scenes().isEmpty());
    }

    @Test
    void neitherDefaultNorFallbackCanInvokeSimulationOrEmitSuccess() {
        var usage = mock(ObservedRuntimeUsageEmissionPort.class);
        var placeholder = mock(ChatProvider.class);
        var stub = new RouteTarget("stubChatProvider");
        for (var plan : List.of(new RoutePlan(List.of(stub)),
                new RoutePlan(List.of(new RouteTarget("missing"), stub)),
                new RoutePlan(List.of(new RouteTarget("failing"), stub)))) {
            var gateway = new AiGatewayService(capability -> plan,
                    Map.of("stubChatProvider", placeholder, "failing", request -> {
                        throw new IllegalStateException("not for public clients");
                    }), usage);
            assertThrows(AiCapabilityUnavailable.class, () -> gateway.chat("chat", "fixture"));
            assertThrows(AiCapabilityUnavailable.class, () -> gateway.generateScript("fixture", "local", "tenant"));
        }
        verifyNoInteractions(placeholder, usage);
    }
}
