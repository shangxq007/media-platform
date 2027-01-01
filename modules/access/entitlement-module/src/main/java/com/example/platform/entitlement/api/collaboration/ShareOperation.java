package com.example.platform.entitlement.api.collaboration;

import com.example.platform.shared.authorization.AuthorizableResourceRef;
import com.example.platform.shared.authorization.AuthorizationAction;
import com.example.platform.shared.authorization.AuthorizationContext;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.authorization.AuthorizationResourceType;
import com.example.platform.shared.authorization.CanonicalActor;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Operation selectors for AuthorizationDecisionPort.decide. These keys name
 * operations, not assignable grants. Only the identity service interprets them.
 */
public enum ShareOperation {
    CREATE, REVIEW, WITHDRAW, DISCOVER, MATCH, ISSUE, CANCEL, TRANSFER, CURRENT, HISTORY, REVOKE, OUTCOME;

    private final AuthorizationAction action = new AuthorizationAction(
            "sharing." + name(), AuthorizationResourceType.GENERIC, "Sharing " + name());

    public static Optional<ShareOperation> from(AuthorizationAction candidate) {
        for (var operation : values()) {
            if (operation.action.equals(candidate)) return Optional.of(operation);
        }
        return Optional.empty();
    }

    /** Frozen persisted receipt codes. The remaining selectors are never commands. */
    public String receiptCode() {
        return switch (this) {
            case CREATE -> "CREATE";
            case WITHDRAW -> "WITHDRAW";
            default -> throw new IllegalStateException("No receipt for this selector");
        };
    }

    public static ShareOperation receiptOperation(String code) {
        return switch (code) {
            case "CREATE" -> CREATE;
            case "WITHDRAW" -> WITHDRAW;
            default -> throw new IllegalStateException("Unknown sharing receipt");
        };
    }

    public static String requestedPermission(String value) {
        return value == null ? "READ" : value.toUpperCase(java.util.Locale.ROOT);
    }

    public String managementPermission() {
        return switch (this) {
            case CURRENT, HISTORY, REVOKE -> "SHARE_" + name();
            default -> throw new IllegalStateException("Not a management request");
        };
    }

    public String custodyPermission() {
        return managementPermission().replace("SHARE_", "SHARE_CUSTODY_");
    }

    public static AuthorizationRequest match(CanonicalActor actor, String tenant, String recipient,
                                             String type, String id, String action) {
        return MATCH.request(actor, tenant, id, null, null,
                Map.of("recipient", recipient, "type", type, "action", action));
    }

    public AuthorizationRequest scoped(CanonicalActor actor, String tenant, String id) {
        return request(actor, tenant, id, null, null, Map.of());
    }

    public AuthorizationRequest inProject(CanonicalActor actor, String projectId, String id) {
        return request(actor, actor.tenantId(), id, projectId, null, Map.of());
    }

    public AuthorizationRequest on(CanonicalActor actor, ShareTarget target, String recipient,
                                   String grantId, String delegate) {
        var selectors = new HashMap<String, String>();
        selectors.put("kind", target.kind().name());
        selectors.put("instance", target.instance().toString());
        selectors.put("projectInstance", target.projectInstance().toString());
        selectors.put("epoch", target.epoch().toString());
        if (recipient != null) selectors.put("recipient", recipient);
        if (grantId != null) selectors.put("grant", grantId);
        if (delegate != null) selectors.put("delegate", delegate);
        return request(actor, actor.tenantId(), target.id(), target.projectId(), target.workspaceId(), selectors);
    }

    private AuthorizationRequest request(CanonicalActor actor, String tenant, String id,
                                         String project, String workspace, Map<String, String> selectors) {
        return new AuthorizationRequest(actor, action,
                new AuthorizableResourceRef(AuthorizationResourceType.GENERIC, id, tenant, project, null),
                new AuthorizationContext("sharing", workspace, selectors));
    }

    /** Parse only coordinates. A matching current resource must still be loaded. */
    public static Optional<ShareTarget> coordinates(AuthorizationRequest request) {
        var keys = request.context().additionalReadOnlySignals();
        try {
            return Optional.of(new ShareTarget(ShareTarget.Kind.valueOf(keys.get("kind")),
                    request.resource().resourceId(), request.resource().projectId(), request.context().workspaceId(),
                    UUID.fromString(keys.get("instance")), UUID.fromString(keys.get("projectInstance")),
                    UUID.fromString(keys.get("epoch"))));
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return Optional.empty();
        }
    }
}
