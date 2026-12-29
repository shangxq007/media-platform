package com.example.platform.config.render;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Formal RenderJob submission HTTP request body.
 *
 * <p>Carries only the render target and the explicit output intent: the target revision, the real
 * render extent, the output format, and a mandatory profile. {@code tenantId} and the render
 * initiator are NOT accepted from the body — they are resolved from the authenticated security
 * context. No value here carries a default.
 */
public record RenderJobSubmissionHttpRequest(
        @NotBlank String revisionId,
        @NotNull @Valid RenderJobExtentHttpRequest extent,
        @NotNull OutputFormat outputFormat,
        @NotBlank String profile) implements RenderRequestFields {
}

/** Only declared output intent is accepted. Identity and allocation come from server-side context. */
sealed interface RenderRequestFields
        permits RenderJobSubmissionHttpRequest, IncrementalRenderHttpRequest, RenderJobExtentHttpRequest {
    @com.fasterxml.jackson.annotation.JsonAnySetter
    default void rejectUnknown(String name, Object value) {
        throw new IllegalArgumentException("Unsupported render request field");
    }
}
