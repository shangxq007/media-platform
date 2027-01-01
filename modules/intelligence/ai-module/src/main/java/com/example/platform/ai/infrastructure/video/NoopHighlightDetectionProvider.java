package com.example.platform.ai.infrastructure.video;

import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.api.video.HighlightDetectionPort;
import org.springframework.stereotype.Component;

@Component
public class NoopHighlightDetectionProvider implements HighlightDetectionPort {

    @Override
    public HighlightDetectionResult detectHighlights(HighlightDetectionRequest request) {
        throw new AiCapabilityUnavailable();
    }
}
