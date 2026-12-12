package com.example.platform.ai.app.video;

import com.example.platform.ai.api.video.HighlightDetectionPort;
import com.example.platform.ai.api.video.SilenceDetectionPort;
import com.example.platform.ai.api.video.SpeechToTextPort;
import com.example.platform.ai.api.video.SubtitleTranslationPort;
import com.example.platform.ai.api.video.VideoUnderstandingPort;
import org.springframework.stereotype.Service;

@Service
public class AiVideoCapabilitiesService {

    private final SpeechToTextPort speechToText;
    private final SubtitleTranslationPort subtitleTranslation;
    private final SilenceDetectionPort silenceDetection;
    private final HighlightDetectionPort highlightDetection;
    private final VideoUnderstandingPort videoUnderstanding;

    public AiVideoCapabilitiesService(
            SpeechToTextPort speechToText,
            SubtitleTranslationPort subtitleTranslation,
            SilenceDetectionPort silenceDetection,
            HighlightDetectionPort highlightDetection,
            VideoUnderstandingPort videoUnderstanding) {
        this.speechToText = speechToText;
        this.subtitleTranslation = subtitleTranslation;
        this.silenceDetection = silenceDetection;
        this.highlightDetection = highlightDetection;
        this.videoUnderstanding = videoUnderstanding;
    }

    public SpeechToTextPort.SpeechToTextResult transcribe(SpeechToTextPort.TranscribeRequest request) {
        return speechToText.transcribe(request);
    }

    public SubtitleTranslationPort.TranslationResult translateSubtitles(
            SubtitleTranslationPort.TranslationRequest request) {
        return subtitleTranslation.translate(request);
    }

    public SilenceDetectionPort.SilenceDetectionResult detectSilence(
            SilenceDetectionPort.SilenceDetectionRequest request) {
        return silenceDetection.detectSilence(request);
    }

    public HighlightDetectionPort.HighlightDetectionResult detectHighlights(
            HighlightDetectionPort.HighlightDetectionRequest request) {
        return highlightDetection.detectHighlights(request);
    }

    public VideoUnderstandingPort.VideoUnderstandingResult analyzeVideo(
            VideoUnderstandingPort.VideoUnderstandingRequest request) {
        return videoUnderstanding.analyze(request);
    }
}
