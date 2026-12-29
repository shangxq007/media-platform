package com.example.platform.entitlement.app;

import com.example.platform.entitlement.domain.AccessDecision;
import com.example.platform.entitlement.domain.EntitlementCommandResult;
import com.example.platform.entitlement.domain.EntitlementCommandType;
import com.example.platform.entitlement.domain.EntitlementGrantCommand;
import com.example.platform.entitlement.domain.EntitlementGrantView;
import com.example.platform.entitlement.domain.EntitlementSnapshot;
import com.example.platform.entitlement.domain.FeatureCheckCommand;
import com.example.platform.entitlement.domain.WorkspaceMemberEntitlementGrant;
import com.example.platform.entitlement.infrastructure.EntitlementCommandAuditRepository;
import com.example.platform.entitlement.infrastructure.EntitlementGrantRepository;
import com.example.platform.entitlement.infrastructure.InMemoryEntitlementCache;
import com.example.platform.entitlement.infrastructure.WorkspaceMemberEntitlementGrantRepository;
import com.example.platform.shared.commercial.PrincipalRef;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Sole logical command and fail-closed read boundary for Entitlement grants. */
@Service
public class EntitlementService implements com.example.platform.entitlement.api.commercial.EntitlementBasisQueries {
    private final EntitlementGrantRepository grants;
    private final WorkspaceMemberEntitlementGrantRepository workspaceGrants;
    private final EntitlementCommandAuditRepository audit;
    private final InMemoryEntitlementCache cache;

    public EntitlementService(
            EntitlementGrantRepository grants,
            WorkspaceMemberEntitlementGrantRepository workspaceGrants,
            EntitlementCommandAuditRepository audit,
            InMemoryEntitlementCache cache) {
        this.grants = grants;
        this.workspaceGrants = workspaceGrants;
        this.audit = audit;
        this.cache = cache;
    }

    /** Idempotency claim, state mutation, and durable audit completion are one transaction. */
    @Transactional
    public EntitlementCommandResult execute(EntitlementGrantCommand command) {
        String commandId = ("ent_cmd_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        if (!audit.claim(commandId, command, Instant.now())) return audit.replay(command);
        EntitlementGrantView result = switch (command.commandType()) {
            case GRANT -> grants.insert(command, Instant.now());
            case REVOKE -> grants.transition(command, "REVOKED", currentExpiry(command));
            case EXTEND -> extendGeneric(command);
            case WORKSPACE_GRANT -> workspaceGrants.insert(command, Instant.now());
            case WORKSPACE_REVOKE -> workspaceGrants.transition(command, "REVOKED", currentExpiry(command));
            case WORKSPACE_EXTEND -> extendWorkspace(command);
        };
        audit.complete(commandId, result, Instant.now());
        publishProjectionAfterCommit(result);
        return new EntitlementCommandResult(commandId, result);
    }

    private EntitlementGrantView extendGeneric(EntitlementGrantCommand command) {
        EntitlementGrantView current = grants.find(command.principal(), command.grantId())
                .orElseThrow(() -> new IllegalArgumentException("Entitlement grant not found for principal"));
        validateExtension(current, command.expiresAt());
        return grants.transition(command, "ACTIVE", command.expiresAt());
    }

    private EntitlementGrantView extendWorkspace(EntitlementGrantCommand command) {
        EntitlementGrantView current = workspaceGrants.find(command.principal(), command.grantId())
                .orElseThrow(() -> new IllegalArgumentException("Workspace grant not found for principal"));
        validateExtension(current, command.expiresAt());
        return workspaceGrants.transition(command, "ACTIVE", command.expiresAt());
    }

    private Instant currentExpiry(EntitlementGrantCommand command) {
        Optional<EntitlementGrantView> current = command.commandType().name().startsWith("WORKSPACE_")
                ? workspaceGrants.find(command.principal(), command.grantId())
                : grants.find(command.principal(), command.grantId());
        return current.orElseThrow(() -> new IllegalArgumentException(
                "Entitlement grant not found for principal: " + command.grantId())).expiresAt();
    }

    private static void validateExtension(EntitlementGrantView current, Instant nextExpiry) {
        if (!"ACTIVE".equals(current.status())) throw new IllegalStateException("Only ACTIVE grants may be extended");
        if (nextExpiry == null || (current.expiresAt() != null && !nextExpiry.isAfter(current.expiresAt()))) {
            throw new IllegalStateException("Grant extension must move expiry forward");
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public List<EntitlementGrantView> lockAdmissionGrants(PrincipalRef principal) {
        if (principal.workspaceId() != null) throw new IllegalArgumentException("Tenant admission required");
        return grants.lockPrincipal(principal);
    }

    @Transactional(readOnly = true)
    public Optional<EntitlementGrantView> findGrant(PrincipalRef principal, String grantId) {
        try {
            Optional<EntitlementGrantView> generic = grants.find(principal, grantId);
            if (principal.workspaceId() == null) return generic;
            var scoped = workspaceGrants.find(principal, grantId);
            // The two tables have separate identifiers. A collision is not a selection.
            if (scoped.isPresent() && generic.isPresent()) return Optional.empty();
            return scoped.or(() -> generic);
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    @Transactional(readOnly = true)
    public List<EntitlementGrantView> listGrants(PrincipalRef principal) {
        try {
            Instant now = Instant.now();
            java.util.ArrayList<EntitlementGrantView> result = new java.util.ArrayList<>(
                    grants.findActive(principal, now));
            result.addAll(workspaceGrants.findActive(principal, now));
            return List.copyOf(result);
        } catch (RuntimeException unavailable) {
            cache.remove(cacheKey(principal));
            return List.of();
        }
    }

    @Transactional(readOnly = true)
    public List<WorkspaceMemberEntitlementGrant> listWorkspaceGrants(
            String tenantId, String workspaceId) {
        try {
            return workspaceGrants.findByWorkspace(tenantId, workspaceId);
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }

    @Transactional(readOnly = true)
    public AccessDecision checkFeature(PrincipalRef principal, String featureCode) {
        try {
            List<EntitlementGrantView> active = listGrants(principal);
            Instant now = Instant.now();
            var matches = eligible(active, principal, featureCode, null, null, now);
            if (matches.size() != 1) {
                cache.remove(cacheKey(principal));
                return decision(false, null, matches.isEmpty() ? "no-grant" : "ambiguous-grant");
            }
            cache.put(project(principal, active, now));
            return decision(true, matches.getFirst().grantId(), "explicit-grant");
        } catch (RuntimeException unavailable) {
            cache.remove(cacheKey(principal));
            return decision(false, null, "persistence-unavailable");
        }
    }

    @Transactional(readOnly = true)
    public EntitlementSnapshot getSnapshot(PrincipalRef principal) {
        List<EntitlementGrantView> active = listGrants(principal);
        var projection = project(principal, active, Instant.now());
        cache.put(projection);
        return projection;
    }

    // Candidate selection only. Callers still own membership, resource authorization and locking.
    static List<EntitlementGrantView> eligible(List<EntitlementGrantView> rows, PrincipalRef principal,
            String feature, String requestedId, String version, Instant now) {
        var general = PrincipalRef.tenantScoped(principal.tenantId(), principal.principalType(), principal.principalId());
        return rows.stream().filter(g -> g.principal() != null && g.grantId() != null && !g.grantId().isBlank()
                && (principal.equals(g.principal()) || (!g.workspaceGrant() && principal.organizationId() == null
                    && general.equals(g.principal())))
                && (!g.workspaceGrant() || principal.workspaceId() != null)
                && feature != null && feature.equals(g.bundleCode())
                && (requestedId == null || requestedId.equals(g.grantId()))
                && (version == null || version.equals(Long.toString(g.version())))
                && "ACTIVE".equals(g.status()) && g.effectiveAt() != null && !g.effectiveAt().isAfter(now)
                && (g.expiresAt() == null || g.expiresAt().isAfter(now))).toList();
    }

    private static EntitlementSnapshot project(PrincipalRef principal, List<EntitlementGrantView> rows, Instant now) {
        var visible = rows.stream().map(EntitlementGrantView::bundleCode).distinct()
                .map(feature -> eligible(rows, principal, feature, null, null, now))
                .filter(matches -> matches.size() == 1).map(List::getFirst).toList();
        var profiles = visible.stream().map(EntitlementGrantView::quotaProfileCode)
                .filter(java.util.Objects::nonNull).distinct().toList();
        var expiry = visible.stream().map(EntitlementGrantView::expiresAt)
                .filter(java.util.Objects::nonNull).min(Instant::compareTo).orElse(null);
        return new EntitlementSnapshot(cacheKey(principal),
                visible.stream().map(EntitlementGrantView::bundleCode).sorted().toList(),
                profiles.size() == 1 ? profiles.getFirst() : null, expiry);
    }

    /** Ambiguous legacy reads cannot grant access. */
    public AccessDecision checkFeature(FeatureCheckCommand command) {
        return decision(false, null, "principal-required");
    }

    public AccessDecision checkFeatureAccess(FeatureCheckCommand command) { return checkFeature(command); }

    private void publishProjectionAfterCommit(EntitlementGrantView result) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                if ("ACTIVE".equals(result.status())) {
                    cache.put(new EntitlementSnapshot(cacheKey(result.principal()),
                            List.of(result.bundleCode()), result.quotaProfileCode(), result.expiresAt()));
                } else {
                    cache.remove(cacheKey(result.principal()));
                }
            }
        });
    }

    private static AccessDecision decision(boolean allowed, String grantId, String reason) {
        return new AccessDecision(allowed, allowed ? "ALLOW" : "DENY", reason,
                allowed ? "Access granted" : "Access denied", null, List.of(), grantId,
                null, null, null, null, List.of(), null, false);
    }

    private static String cacheKey(PrincipalRef principal) {
        return principal.tenantId() + ":" + principal.principalId();
    }

}
