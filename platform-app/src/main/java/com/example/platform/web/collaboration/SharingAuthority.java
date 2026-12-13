package com.example.platform.web.collaboration;

import com.example.platform.shared.authorization.CanonicalActor;

import java.time.Instant;

/**
 * Internal, transaction-local qualification for one new relationship. Only a current
 * project owner within an approved bound or an independent grant option can qualify.
 * A provider must validate the exact recipient, object, ceiling and continuing validity
 * at use. A read failure must propagate. No such source exists in the current read DTO
 * or role assignments, so the application must not register a fallback provider.
 */
@FunctionalInterface
public interface SharingAuthority {
    enum Kind { PROJECT, CLIENT_SESSION, RENDER_JOB }

    record Target(Kind kind, String id, String projectId, String workspaceId, Instant createdAt) {}

    boolean permits(CanonicalActor actor, Target target, String recipientId, String permission);
}
