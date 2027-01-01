package com.example.platform.ai.infrastructure.video;

import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.api.video.VideoUnderstandingPort;
import org.springframework.stereotype.Component;

@Component
public class NoopVideoUnderstandingProvider implements VideoUnderstandingPort {

    @Override
    public VideoUnderstandingResult analyze(VideoUnderstandingRequest request) {
        throw new AiCapabilityUnavailable();
    }
}
