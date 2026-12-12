package com.example.platform.render.infrastructure.asset.provider;

import com.example.platform.render.domain.producer.*;
import com.example.platform.render.domain.capability.CapabilityDescriptor;
import java.util.List;
import org.springframework.stereotype.Component;

/** Historical descriptor only. This adapter has no physical execution path. */
@Component
public class WhisperProducer implements Producer {

    @Override public String producerId() { return "whisper-asr"; }
    @Override public List<String> supportedOutputTypes() { return List.of("TRANSCRIPT"); }

    @Override public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor("whisper-asr-cap", "ASR",
                "whisper-asr", "Whisper ASR", "1.0",
                "local-process", "ASR",
                List.of("JSON_DOCUMENT"), List.of("TRANSCRIPT"),
                false, 50, false);
    }

    @Override
    public ProducerResult execute(ProducerContext context) {
        return ProducerResult.failure("CAPABILITY_UNAVAILABLE", 0);
    }
}
