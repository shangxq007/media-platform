package com.example.platform.entitlement.app;

import com.example.platform.entitlement.domain.WorkspaceEntitlementPool;
import com.example.platform.entitlement.domain.WorkspaceMemberEntitlementGrant;
import com.example.platform.entitlement.domain.EntitlementCommandType;
import com.example.platform.entitlement.domain.EntitlementCommandResult;
import com.example.platform.entitlement.domain.EntitlementGrantCommand;
import com.example.platform.entitlement.infrastructure.WorkspaceEntitlementPoolRepository;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
public class WorkspaceEntitlementPoolService {

    private final WorkspaceEntitlementPoolRepository poolRepository;
    private final EntitlementService entitlementService;
    private final AuditPort auditPort;

    public WorkspaceEntitlementPoolService(
            WorkspaceEntitlementPoolRepository poolRepository,
            EntitlementService entitlementService,
            AuditPort auditPort) {
        this.poolRepository = poolRepository;
        this.entitlementService = entitlementService;
        this.auditPort = auditPort;
    }

    public List<WorkspaceEntitlementPool> getPool(String workspaceId) {
        if (poolRepository != null) {
            return poolRepository.findByWorkspaceId(workspaceId);
        }
        return List.of();
    }

    public WorkspaceEntitlementPool getPoolForFeature(String workspaceId, String featureKey) {
        if (poolRepository != null) {
            return poolRepository.findByWorkspaceAndFeature(workspaceId, featureKey)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "No entitlement pool for workspace " + workspaceId + " feature " + featureKey));
        }
        throw new IllegalStateException("No pool repository available");
    }

    @Transactional
    public WorkspaceEntitlementPool extendPoolQuota(String workspaceId, String featureKey,
            long additionalQuota, String actor) {
        requirePositive(additionalQuota);
        WorkspaceEntitlementPool pool = poolRepository.lockPool(workspaceId, featureKey);
        long newTotal = Math.addExact(pool.totalQuota(), additionalQuota);
        poolRepository.updateTotal(pool.id(), newTotal);
        WorkspaceEntitlementPool updated = new WorkspaceEntitlementPool(
                pool.id(), pool.workspaceId(), pool.featureKey(),
                newTotal, pool.usedQuota(), pool.period(), pool.createdAt(), java.time.Instant.now());
        audit("workspace.pool.extended", Map.of(
                "workspaceId", workspaceId, "featureKey", featureKey, "additionalQuota", additionalQuota,
                "newTotal", newTotal));
        return updated;
    }

    @Transactional
    public WorkspaceEntitlementPool createPool(String workspaceId, String featureKey,
            long totalQuota, String period, String actor) {
        if (totalQuota < 0) throw new IllegalArgumentException("Negative pool total");
        String id = ("ws_pool_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        Instant now = Instant.now();
        WorkspaceEntitlementPool pool = new WorkspaceEntitlementPool(
                id, workspaceId, featureKey, totalQuota, 0L, period, now, now);
        if (poolRepository != null) {
            poolRepository.save(pool);
        }
        audit("workspace.pool.created", Map.of(
                "workspaceId", workspaceId, "featureKey", featureKey, "totalQuota", totalQuota));
        return pool;
    }

    @Transactional
    public WorkspaceMemberEntitlementGrant allocateToMember(
            String tenantId, String workspaceId, String featureKey,
            String memberId, long quotaAmount, Instant startsAt, Instant expiresAt, String actor,
            String sourceRef, String idempotencyKey, String reason, String traceId) {
        requirePositive(quotaAmount);
        var pool = poolRepository.lockPool(workspaceId, featureKey);
        var member = new PrincipalRef(tenantId, PrincipalType.USER, memberId, workspaceId, null);
        var command = new EntitlementGrantCommand(EntitlementCommandType.WORKSPACE_GRANT, member,
                "ws_grant_" + java.util.UUID.randomUUID().toString().replace("-", ""), featureKey, null,
                "ADMIN", sourceRef, idempotencyKey, actor, reason, traceId,
                startsAt == null ? Instant.now() : startsAt, expiresAt, 0);
        var receipt = entitlementService.issue(command, quotaAmount, startsAt);
        if (!receipt.replayed()) {
            if (quotaAmount > pool.totalQuota() - pool.usedQuota()) {
                throw new com.example.platform.shared.web.PlatformException(
                        com.example.platform.shared.web.CommonErrorCode.CONFLICT, "Insufficient pool quota");
            }
            poolRepository.updateUsage(pool.id(), pool.usedQuota() + quotaAmount);
            audit("workspace.pool.allocated", Map.of(
                    "workspaceId", workspaceId, "memberId", memberId,
                    "featureKey", featureKey, "quotaAmount", quotaAmount));
        }
        var grant = receipt.result().grant();
        return new WorkspaceMemberEntitlementGrant(grant.grantId(), workspaceId, memberId,
                featureKey, quotaAmount, grant.effectiveAt(), grant.expiresAt(), grant.status(),
                actor, receipt.createdAt(), receipt.createdAt());
    }

    public EntitlementCommandResult revokeFromMember(
            String tenantId, String workspaceId, String grantId, String memberId,
            long expectedVersion, String actor, String sourceRef, String idempotencyKey,
            String reason, String traceId) {
        PrincipalRef member = new PrincipalRef(
                tenantId, PrincipalType.USER, memberId, workspaceId, null);
        return entitlementService.execute(new EntitlementGrantCommand(
                EntitlementCommandType.WORKSPACE_REVOKE, member, grantId, null, null,
                "ADMIN", sourceRef, idempotencyKey, actor, reason, traceId,
                null, null, expectedVersion));
    }

    @Transactional
    public void reclaimFromMember(String tenantId, String workspaceId, String memberId, String featureKey,
            long quotaAmount, String actor) {
        requirePositive(quotaAmount);
        if (poolRepository == null) return;
        var pool = poolRepository.lockPool(workspaceId, featureKey);
        if (quotaAmount > pool.usedQuota()) throw new com.example.platform.shared.web.PlatformException(
                com.example.platform.shared.web.CommonErrorCode.CONFLICT, "Insufficient allocated quota");
        var member = new PrincipalRef(tenantId, PrincipalType.USER, memberId, workspaceId, null);
        entitlementService.reclaim(member, featureKey, quotaAmount);
        poolRepository.updateUsage(pool.id(), pool.usedQuota() - quotaAmount);
        audit("workspace.pool.reclaimed", Map.of(
                "workspaceId", workspaceId, "memberId", memberId,
                "featureKey", featureKey, "quotaAmount", quotaAmount));
    }

    private static void requirePositive(long amount) {
        if (amount <= 0) throw new com.example.platform.shared.web.PlatformException(
                com.example.platform.shared.web.CommonErrorCode.INVALID_REQUEST, "Quota amount must be positive");
    }

    public List<WorkspaceMemberEntitlementGrant> getMemberGrants(String tenantId, String workspaceId) {
        return entitlementService.listWorkspaceGrants(tenantId, workspaceId);
    }

    private void audit(String action, Map<String, Object> payload) {
        if (auditPort != null) {
            auditPort.record("ADMIN", action, "ENTITLEMENT",
                    "WORKSPACE_POOL", payload.getOrDefault("workspaceId", "unknown").toString(), payload);
        }
    }
}
