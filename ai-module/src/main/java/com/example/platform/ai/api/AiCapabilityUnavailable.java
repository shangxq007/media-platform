package com.example.platform.ai.api;

/** No eligible implementation produced an observation. Never serialize provider details. */
public final class AiCapabilityUnavailable extends IllegalStateException {
    public static final String CODE = "AI_CAPABILITY_UNAVAILABLE";

    public AiCapabilityUnavailable() {
        super(CODE);
    }
}
