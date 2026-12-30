package com.example.platform.render.app.capability;

import com.example.platform.render.domain.capability.CapabilityDescriptor;
import com.example.platform.render.domain.producer.Producer;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Metadata from the discovered producers, including disabled entries.
 * The execution planner binds eligible candidates through ProviderBindingEntryService.
 */
@Service
public class CapabilityCatalogService {

    private final Map<String, List<CapabilityDescriptor>> capabilityIndex;

    public CapabilityCatalogService(List<Producer> producers) {
        capabilityIndex = Collections.unmodifiableMap(producers.stream()
                .map(Producer::descriptor)
                .collect(Collectors.groupingBy(CapabilityDescriptor::capability,
                        LinkedHashMap::new, Collectors.toUnmodifiableList())));
    }

    public List<CapabilityDescriptor> listCapabilities() {
        return capabilityIndex.values().stream().flatMap(Collection::stream).toList();
    }

    public Map<String, List<CapabilityDescriptor>> catalog() {
        return capabilityIndex;
    }
}
