package com.example.platform.ai.infrastructure;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.api.video.*;
import com.example.platform.ai.app.AiGatewayService;
import com.example.platform.ai.app.video.AiVideoCapabilitiesService;
import com.example.platform.ai.domain.*;
import com.example.platform.ai.infrastructure.video.*;
import com.example.platform.usage.api.ObservedRuntimeUsageEmissionPort;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CapabilityAvailabilityTest {
    @Test
    void unavailableDoesNotProduceAnyObservationOrTranslation() {
        var service = new AiVideoCapabilitiesService(new NoopSpeechToTextProvider(),
                new NoopSubtitleTranslationProvider(), new NoopSilenceDetectionProvider(),
                new NoopHighlightDetectionProvider(), new NoopVideoUnderstandingProvider());
        var input = new SubtitleTranslationPort.SubtitleInput(1, 0, 1000, "original text");
        assertAll(
                () -> assertThrows(AiCapabilityUnavailable.class, () -> service.transcribe(
                        new SpeechToTextPort.TranscribeRequest("local", "en", false, 1000))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> service.translateSubtitles(
                        new SubtitleTranslationPort.TranslationRequest(List.of(input), "en", "es"))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> service.detectSilence(
                        new SilenceDetectionPort.SilenceDetectionRequest("local", -30, 100))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> service.detectHighlights(
                        new HighlightDetectionPort.HighlightDetectionRequest("local", null, List.of(), 2, 1, 3))),
                () -> assertThrows(AiCapabilityUnavailable.class, () -> service.analyzeVideo(
                        new VideoUnderstandingPort.VideoUnderstandingRequest("local", null, List.of(), 5, "summary"))));
    }

    @Test
    void observedEmptyIsNotUnavailable() {
        var service = new AiVideoCapabilitiesService(
                r -> new SpeechToTextPort.SpeechToTextResult("en", 10, List.of()),
                r -> new SubtitleTranslationPort.TranslationResult("es", List.of()),
                r -> new SilenceDetectionPort.SilenceDetectionResult(10, 0, 0, List.of()),
                r -> new HighlightDetectionPort.HighlightDetectionResult(List.of(), ""),
                r -> new VideoUnderstandingPort.VideoUnderstandingResult("", List.of(), List.of(), List.of()));
        assertEquals(10, service.transcribe(new SpeechToTextPort.TranscribeRequest("local", "en", false, 1000)).durationSeconds());
        assertTrue(service.translateSubtitles(new SubtitleTranslationPort.TranslationRequest(List.of(), "en", "es")).segments().isEmpty());
        assertTrue(service.detectSilence(new SilenceDetectionPort.SilenceDetectionRequest("local", -30, 100)).regions().isEmpty());
        assertTrue(service.detectHighlights(new HighlightDetectionPort.HighlightDetectionRequest("local", null, List.of(), 2, 1, 3)).highlights().isEmpty());
        assertTrue(service.analyzeVideo(new VideoUnderstandingPort.VideoUnderstandingRequest("local", null, List.of(), 5, "summary")).scenes().isEmpty());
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
