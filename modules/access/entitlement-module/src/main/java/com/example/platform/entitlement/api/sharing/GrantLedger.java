package com.example.platform.entitlement.api.sharing;

import com.example.platform.entitlement.api.collaboration.*;
import com.example.platform.shared.authorization.CanonicalActor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Joined to the Identity transaction. Authorization precedes mutation, including after locking. */
public interface GrantLedger extends SharingRelationships {
    record ExportParent(String projectId, String workspaceId, ShareTarget.Kind kind, UUID instance) {}
    record Outcome(String action, String result, String grantId, Instant completedAt) {}
    record CreateIntent(String type, String id, String name, String recipient, String permission) {}

    boolean issueReadOption(CanonicalActor issuer, ShareTarget target, String delegate, String recipient,
                            Instant expiresAt, String option);
    boolean withdrawReadOption(CanonicalActor issuer, String projectId, String optionId);

    Optional<Outcome> outcome(CanonicalActor actor, String key);
    Outcome createOnce(CanonicalActor actor, String key, CreateIntent intent, Supplier<String> authorizedCreate);
    Outcome withdrawOnce(CanonicalActor actor, String key, String grantId, Runnable authorizedWithdrawal);

    ShareTarget resolve(String tenant, ShareTarget.Kind kind, String id);
    List<ExportParent> exportParents(String tenant, String resource);
    List<SharedResourceGrant> findActiveForRecipient(String tenant, String recipient);
    List<SharedResourceGrant> findManaged(String tenant, String actor, boolean current, boolean history);
    List<SharedResourceGrant> lockOwn(String tenant, String grantor, String grantId);
    void save(SharedResourceGrant grant, ShareTarget target);
    void confirm(SharedResourceGrant grant, ShareTarget target);
    boolean revokeOwn(String tenant, String grantor, String grantId, ShareTarget target);
    Optional<ManagedObject> revokeManaged(String tenant, String actor, String grantId);
}
