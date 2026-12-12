package com.example.platform.render.infrastructure.asset.provider;

import com.example.platform.render.domain.producer.*;
import com.example.platform.render.domain.capability.CapabilityDescriptor;
import java.util.List;
import org.springframework.stereotype.Component;

/** Historical descriptor only. This adapter has no physical execution path. */
@Component
public class RemotionProducer implements Producer {

    @Override public String producerId() { return "remotion-render"; }
    @Override public List<String> supportedOutputTypes() { return List.of("PREVIEW", "FINAL_RENDER"); }

    @Override public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor("remotion-cap", "MEDIA_PIPELINE",
                "remotion-render", "Remotion Renderer", "1.0",
                "remotion-process", "MEDIA_PIPELINE",
                List.of("MEDIA_FILE"), List.of("PREVIEW", "FINAL_RENDER"),
                false, 50, false);
    }

    @Override
    public ProducerResult execute(ProducerContext context) {
        return ProducerResult.failure("CAPABILITY_UNAVAILABLE", 0);
    }
}
