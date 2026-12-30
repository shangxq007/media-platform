package com.example.platform.extension.api.port;

import java.util.Optional;

/** Internal, exact-version binding for authorized planning. Never expose the pin in public responses. */
@FunctionalInterface
public interface CompatibleRegistration {
    Optional<String> find(String capabilityId, String contractVersion, String input, String output);
}
