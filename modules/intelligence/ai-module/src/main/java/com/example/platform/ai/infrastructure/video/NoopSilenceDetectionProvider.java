package com.example.platform.ai.infrastructure.video;

import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.api.video.SilenceDetectionPort;
import org.springframework.stereotype.Component;

@Component
public class NoopSilenceDetectionProvider implements SilenceDetectionPort {

    @Override
    public SilenceDetectionResult detectSilence(SilenceDetectionRequest request) {
        throw new AiCapabilityUnavailable();
    }
}
