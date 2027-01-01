package com.example.platform.ai.api.video;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class VideoPortContractTest {
    @Test
    void transcribeReturnsObservedResult() {
        var request = new SpeechToTextPort.TranscribeRequest(
                "tenant/t1/project/p1/assets/a1/audio.wav", "en", true, 10000);
        SpeechToTextPort port = r -> new SpeechToTextPort.SpeechToTextResult(r.language(), 5,
                List.of(new SpeechToTextPort.SubtitleSegment(0, 0, 5000, "observed", "en", 1, List.of())));
        var result = port.transcribe(request);

        assertNotNull(result);
        assertEquals("en", result.language());
        assertEquals(1, result.segments().size());
        assertEquals("observed", result.segments().getFirst().text());
    }

    @Test
    void translateSubtitlesReturnsObservedResult() {
        var segments = List.of(
                new SubtitleTranslationPort.SubtitleInput(0, 0, 5000, "Hello world"),
                new SubtitleTranslationPort.SubtitleInput(1, 5000, 10000, "How are you?"));
        var request = new SubtitleTranslationPort.TranslationRequest(segments, "en", "zh");
        SubtitleTranslationPort port = r -> new SubtitleTranslationPort.TranslationResult(r.targetLanguage(),
                r.segments().stream().map(x -> new SubtitleTranslationPort.TranslatedSegment(
                        x.index(), x.startTimeMs(), x.endTimeMs(), x.text(), "观察 " + x.index(), 1)).toList());
        var result = port.translate(request);

        assertNotNull(result);
        assertEquals("zh", result.targetLanguage());
        assertEquals(2, result.segments().size());
        assertEquals("观察 1", result.segments().get(1).translatedText());
        assertEquals(5000, result.segments().get(1).startTimeMs());
    }

    @Test
    void detectSilenceReturnsEmptyObservation() {
        var request = new SilenceDetectionPort.SilenceDetectionRequest(
                "tenant/t1/project/p1/assets/a1/audio.wav", -40.0, 500);
        SilenceDetectionPort port = r -> new SilenceDetectionPort.SilenceDetectionResult(10, 0, 0, List.of());
        var result = port.detectSilence(request);

        assertNotNull(result);
        assertTrue(result.regions().isEmpty());
    }

    @Test
    void detectHighlightsReturnsEmptyObservation() {
        var request = new HighlightDetectionPort.HighlightDetectionRequest(
                "video-uri", "audio-uri", List.of(), 5, 3000, 30000);
        HighlightDetectionPort port = r -> new HighlightDetectionPort.HighlightDetectionResult(List.of(), "No highlights");
        var result = port.detectHighlights(request);

        assertNotNull(result);
        assertTrue(result.highlights().isEmpty());
    }

    @Test
    void analyzeVideoReturnsObservedResult() {
        var request = new VideoUnderstandingPort.VideoUnderstandingRequest(
                "video-uri", "audio-uri", List.of(), 10, "full");
        VideoUnderstandingPort port = r -> new VideoUnderstandingPort.VideoUnderstandingResult("Observation", List.of(), List.of(), List.of());
        var result = port.analyze(request);

        assertNotNull(result);
        assertEquals("Observation", result.summary());
    }
}
