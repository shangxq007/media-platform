package com.example.platform.web.collaboration;

import com.example.platform.shared.authorization.CanonicalActor;

import java.util.UUID;

/** Internal qualification, resolved anew for one exact target and recipient. */
@FunctionalInterface
public interface SharingAuthority {
    enum Kind { PROJECT, CLIENT_SESSION, RENDER_JOB }

    record Target(Kind kind, String id, String projectId, String workspaceId, UUID instance,
                  UUID projectInstance, UUID epoch) {}

    boolean permits(CanonicalActor actor, Target target, String recipientId, String permission);
}
