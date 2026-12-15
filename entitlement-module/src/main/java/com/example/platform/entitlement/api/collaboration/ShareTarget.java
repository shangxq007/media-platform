package com.example.platform.entitlement.api.collaboration;

import java.util.UUID;

/** Instance coordinates only. Provenance and rights must be read independently. */
public record ShareTarget(Kind kind, String id, String projectId, String workspaceId,
                          UUID instance, UUID projectInstance, UUID epoch) {
    public enum Kind { PROJECT, CLIENT_SESSION, RENDER_JOB }
}
