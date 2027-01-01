package com.example.platform.entitlement.api.collaboration;

import java.util.Optional;

/**
 * Read-only projections from the resource owner. No permissions, decisions
 * or grant mutation capabilities are exposed by this interface.
 */
public interface SharingRelationships {
    record Basis(String projectOwner, String liveOption) {}
    record ManagedObject(String projectId, String workspaceId) {
        public boolean orphan() { return projectId == null; }
    }

    java.util.List<String> activePermissions(String tenant, String user, String type, String id);
    Optional<String> optionIssuer(String tenant, String project, String optionId);
    Optional<Basis> basis(String tenant, ShareTarget target, String grantor, String recipient);
    Optional<ManagedObject> managedObject(String tenant, String grantId);
    Optional<String> originalRecipient(String tenant, String actor, String grantId, ShareTarget target);
    Optional<ShareTarget> target(String tenant, ShareTarget.Kind kind, String id);
}
