package com.example.platform.entitlement.app;

import com.example.platform.entitlement.domain.AccessDecision;
import com.example.platform.entitlement.domain.EntitlementCommandResult;
import com.example.platform.entitlement.domain.EntitlementCommandType;
import com.example.platform.entitlement.domain.EntitlementGrantCommand;
import com.example.platform.entitlement.domain.EntitlementGrantView;
import com.example.platform.entitlement.domain.EntitlementSnapshot;
import com.example.platform.entitlement.domain.WorkspaceMemberEntitlementGrant;
import com.example.platform.entitlement.infrastructure.EntitlementCommandAuditRepository;
import com.example.platform.entitlement.infrastructure.EntitlementCommandAuditRepository.Receipt;
import com.example.platform.entitlement.infrastructure.EntitlementGrantRepository;
import com.example.platform.entitlement.infrastructure.WorkspaceMemberEntitlementGrantRepository;
import com.example.platform.shared.commercial.PrincipalRef;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Sole logical command and fail-closed read boundary for Entitlement grants. */
@Service
public class EntitlementService implements com.example.platform.entitlement.api.commercial.EntitlementBasisQueries {
    private final EntitlementGrantRepository grants;
    private final WorkspaceMemberEntitlementGrantRepository workspaceGrants;
    private final EntitlementCommandAuditRepository audit;

    public EntitlementService(
            EntitlementGrantRepository grants,
            WorkspaceMemberEntitlementGrantRepository workspaceGrants,
            EntitlementCommandAuditRepository audit) {
        this.grants = grants;
        this.workspaceGrants = workspaceGrants;
        this.audit = audit;
    }

    /** Idempotency claim, state mutation, and durable audit completion are one transaction. */
    @Transactional
    public EntitlementCommandResult execute(EntitlementGrantCommand command) {
        return issue(command, 0, command.effectiveAt()).result();
    }

    // Called under the same transaction and pool lock as the usage update.
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    Receipt issue(EntitlementGrantCommand command, long amount, Instant requestedStart) {
        if (amount < 0 || (amount > 0 && command.commandType() != EntitlementCommandType.WORKSPACE_GRANT)) {
            throw new IllegalArgumentException("Invalid workspace grant amount");
        }
        String commandId = "ent_cmd_" + java.util.UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String fingerprint = audit.fingerprint(command, amount, requestedStart);
        if (!audit.claim(commandId, command, fingerprint, now)) {
            return audit.replay(command, fingerprint, amount > 0);
        }
        EntitlementGrantView result = switch (command.commandType()) {
            case GRANT -> grants.insert(command, Instant.now());
            case REVOKE -> grants.transition(command, "REVOKED", currentExpiry(command));
            case EXTEND -> extendGeneric(command);
            case WORKSPACE_GRANT -> workspaceGrants.insert(command, amount, now);
            case WORKSPACE_REVOKE -> workspaceGrants.transition(command, "REVOKED", currentExpiry(command));
            case WORKSPACE_EXTEND -> extendWorkspace(command);
        };
        audit.complete(commandId, result, Instant.now());
        return new Receipt(new EntitlementCommandResult(commandId, result), now, false);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    void reclaim(PrincipalRef member, String feature, long amount) {
        workspaceGrants.reclaim(member, feature, amount);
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
        Instant now = Instant.now();
        var result = new java.util.ArrayList<>(grants.findActive(principal, now));
        result.addAll(workspaceGrants.findActive(principal, now));
        return List.copyOf(result);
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
        if (principal == null) return decision(false, null, "principal-required");
        try {
            List<EntitlementGrantView> active = listGrants(principal);
            Instant now = Instant.now();
            var matches = eligible(active, principal, featureCode, null, null, now);
            if (matches.size() != 1) {
                return decision(false, null, matches.isEmpty() ? "no-grant" : "ambiguous-grant");
            }
            return decision(true, matches.getFirst().grantId(), "explicit-grant");
        } catch (RuntimeException unavailable) {
            return decision(false, null, "persistence-unavailable");
        }
    }

    @Transactional(readOnly = true)
    public EntitlementSnapshot getSnapshot(PrincipalRef principal) {
        List<EntitlementGrantView> active = listGrants(principal);
        return project(principal, active, Instant.now());
    }

    // Candidate selection only. Callers still own membership, resource authorization and locking.
    static List<EntitlementGrantView> eligible(List<EntitlementGrantView> rows, PrincipalRef principal,
            String feature, String requestedId, String version, Instant now) {
        var general = PrincipalRef.tenantScoped(principal.tenantId(), principal.principalType(), principal.principalId());
        return rows.stream().filter(g -> g.principal() != null && g.grantId() != null && !g.grantId().isBlank()
                && (g.workspaceGrant() ? principal.workspaceId() != null && principal.equals(g.principal())
                        : principal.organizationId() == null && general.equals(g.principal()))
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
        return new EntitlementSnapshot(principal.tenantId() + ":" + principal.principalId(),
                visible.stream().map(EntitlementGrantView::bundleCode).sorted().toList(),
                profiles.size() == 1 ? profiles.getFirst() : null, expiry);
    }

    private static AccessDecision decision(boolean allowed, String grantId, String reason) {
        return new AccessDecision(allowed, allowed ? "ALLOW" : "DENY", reason,
                allowed ? "Access granted" : "Access denied", null, List.of(), grantId,
                null, null, null, null, List.of(), null, false);
    }
}
