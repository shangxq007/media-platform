package com.example.platform.render.api.port;

/** Render catalog facts. Entitlements and execution binding are separate decisions. */
public interface EffectAvailability {
    enum Status { UNKNOWN, UNAVAILABLE, AVAILABLE }
    Status status(String effectKey);
}
