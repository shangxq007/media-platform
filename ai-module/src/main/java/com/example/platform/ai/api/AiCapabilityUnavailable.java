package com.example.platform.ai.api;

/** No eligible implementation produced an observation. Never serialize provider details. */
public final class AiCapabilityUnavailable extends IllegalStateException {
    public static final String CODE = "AI_CAPABILITY_UNAVAILABLE";

    private final boolean outcomeUnknown;

    public AiCapabilityUnavailable() {
        this(false);
    }

    public AiCapabilityUnavailable(boolean outcomeUnknown) {
        super(CODE);
        this.outcomeUnknown = outcomeUnknown;
    }

    public boolean outcomeUnknown() {
        return outcomeUnknown;
    }
}
