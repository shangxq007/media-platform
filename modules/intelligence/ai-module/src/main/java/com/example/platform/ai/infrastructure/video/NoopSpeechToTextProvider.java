package com.example.platform.ai.infrastructure.video;

import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.api.video.SpeechToTextPort;
import org.springframework.stereotype.Component;

@Component
public class NoopSpeechToTextProvider implements SpeechToTextPort {

    @Override
    public SpeechToTextResult transcribe(TranscribeRequest request) {
        throw new AiCapabilityUnavailable();
    }
}
