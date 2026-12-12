package com.example.platform.render.infrastructure.asset.provider;

import com.example.platform.render.domain.capability.CapabilityDescriptor;
import com.example.platform.render.domain.producer.Producer;

final class InactiveDescriptor {
    private InactiveDescriptor() {}

    static CapabilityDescriptor forTask(Producer task) {
        var original = CapabilityDescriptor.of("unknown", task.producerId(), "local-process", "local-process");
        return new CapabilityDescriptor(original.capabilityId(), original.capability(), original.producerId(),
                original.producerName(), original.producerVersion(), original.backendId(), original.backendType(),
                task.supportedRepresentations(), task.supportedOutputTypes(), false, original.priority(), false);
    }
}
