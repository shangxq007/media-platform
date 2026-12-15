package com.example.platform.identity.app;

import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.api.account.MembershipEligibility;
import com.example.platform.entitlement.api.sharing.GrantLedger;
import com.example.platform.entitlement.api.collaboration.SharedResourceGrant;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class SharedResourceService {

    private final Optional<GrantLedger> ledger;

    private final CanonicalActorResolver actors;
    private final MembershipEligibility users;
    private final ProjectReadQuery projects;

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SharedResourceService.class);
    private final AuthorizationDecisionPort authorization;
    private final AuditPort audit;

    public SharedResourceService(Optional<GrantLedger> ledger,
                                 CanonicalActorResolver actors, MembershipEligibility users,
                                 ProjectReadQuery projects, AuthorizationDecisionPort authorization,
                                 AuditPort audit) {
        this.audit = java.util.Objects.requireNonNull(audit);
        this.ledger = ledger;
        this.actors = actors;
        this.users = users;
        this.projects = projects;
        this.authorization = java.util.Objects.requireNonNull(authorization);
    }

    private CanonicalActor currentUser() {
        var actor = actors.resolveCurrentActor().orElseThrow(() ->
                new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authenticated member required"));
        if (actor.actorType() != ActorType.USER || actor.actorId().isBlank()
                || actor.tenantId() == null || actor.tenantId().isBlank()
                || !actor.tenantId().equals(TenantContext.get())) {
            throw denied();
        }
        return actor;
    }

    // Map the canonical decision to the established HTTP failure contract.
    // A missing exact relation stays indistinguishable from an excluded one.
    static void require(AuthorizationDecision decision) {
        if (decision.allowed()) return;
        if ("RBAC_ERROR".equals(decision.reasonCode())) {
            throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Authorization unavailable");
        }
        throw denied();
    }

    static PlatformException denied() {
        return new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Sharing scope unavailable");
    }

    private GrantLedger repository() {
        return ledger.orElseThrow(() ->
                new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Sharing storage unavailable"));
    }

    public Map<String, Object> listSharedResources(String tenantId, String userId) {
        List<Map<String, Object>> sharedProjects = new ArrayList<>();
        List<Map<String, Object>> sharedExports = new ArrayList<>();

        if (ledger.isPresent() && tenantId != null && userId != null) {
            require(authorization.decide(ShareOperation.DISCOVER.scoped(currentUser(), tenantId, userId)));
            for (SharedResourceGrant grant :
                    ledger.get().findActiveForRecipient(tenantId, userId)) {
                Map<String, Object> item = grantToMap(grant);
                if ("project".equalsIgnoreCase(grant.resourceType())) {
                    sharedProjects.add(item);
                } else if ("export".equalsIgnoreCase(grant.resourceType())) {
                    sharedExports.add(item);
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sharedProjects", sharedProjects);
        result.put("sharedExports", sharedExports);
        result.put("totalShared", sharedProjects.size() + sharedExports.size());
        return result;
    }

    @Transactional
    public SharedResourceGrant grantAccess(
            GrantSharedResourceRequest request, String declaredActor) {
        var actor = currentUser();
        checkDeclarations(actor, request, declaredActor);
        return create(actor, request);
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "SharingOperationReceipt")
    public record Receipt(String action, String result, String grantId, Instant completedAt) {
        static Receipt from(GrantLedger.Outcome result) {
            return new Receipt(result.action(), result.result(), result.grantId(), result.completedAt());
        }
    }

    private CanonicalActor initiator() {
        var actor = currentUser();
        require(authorization.decide(ShareOperation.OUTCOME.scoped(actor, actor.tenantId(), actor.actorId())));
        return actor;
    }

    @Transactional(readOnly = true)
    public Optional<Receipt> outcome(String key) {
        var actor = initiator();
        return repository().outcome(actor, key).map(Receipt::from);
    }

    @Transactional
    public Receipt createOnce(String key, GrantSharedResourceRequest request, String declaredActor) {
        var actor = initiator();
        checkDeclarations(actor, request, declaredActor);
        var intent = new GrantLedger.CreateIntent(
                request.resourceType() == null ? "project" : request.resourceType(),
                request.resourceId(), request.resourceName() == null ? request.resourceId() : request.resourceName(),
                request.sharedWithUserId(), request.permission() == null ? "READ"
                        : request.permission().toUpperCase(java.util.Locale.ROOT));
        return Receipt.from(repository().createOnce(actor, key, intent, () -> create(actor, request).grantId()));
    }

    @Transactional
    public Receipt withdrawOnce(String key, String grantId) {
        var actor = initiator();
        return Receipt.from(repository().withdrawOnce(actor, key, grantId, () -> {
            if (!withdraw(actor, grantId)) {
                throw new PlatformException(CommonErrorCode.RESOURCE_NOT_FOUND, "Sharing relation unavailable");
            }
        }));
    }

    private static void checkDeclarations(CanonicalActor actor, GrantSharedResourceRequest request, String declaredActor) {
        if (request.tenantId() != null && !actor.tenantId().equals(request.tenantId())) {
            throw denied();
        }
        if ((request.sharedByUserId() != null && !actor.actorId().equals(request.sharedByUserId()))
                || (declaredActor != null && !actor.actorId().equals(declaredActor))) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Inconsistent sharing identity");
        }
    }

    private SharedResourceGrant create(CanonicalActor actor,
                                                                   GrantSharedResourceRequest request) {
        var store = repository();
        if (!users.isUsableMembership(request.sharedWithUserId(), actor.tenantId())) {
            throw denied();
        }
        String type = request.resourceType() == null ? "project" : request.resourceType();
        String permission = request.permission() == null ? "READ" : request.permission();
        if (!("project".equals(type) || "export".equals(type))
                || !("READ".equalsIgnoreCase(permission) || "WRITE".equalsIgnoreCase(permission)
                    || "ADMIN".equalsIgnoreCase(permission))) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Unsupported sharing record");
        }
        if (!"READ".equalsIgnoreCase(permission)) throw denied();
        var target = requireResourceScope(actor.tenantId(), type, request.resourceId());
        require(authorization.decide(ShareOperation.CREATE.on(
                actor, target, request.sharedWithUserId(), null, null)));
        var grant = new SharedResourceGrant(
                "srg_" + java.util.UUID.randomUUID().toString().replace("-", ""),
                actor.tenantId(), type, request.resourceId(),
                request.resourceName() == null ? request.resourceId() : request.resourceName(),
                null, "ACTIVE", actor.actorId(), request.sharedWithUserId(),
                "READ",
                "ACTIVE", Instant.now(), null);
        store.save(grant, target);
        return grant;
    }

    // The project's canonical scope check is a prerequisite only. A grant is not
    // a source of project membership, project access or delegation authority.
    private ShareTarget requireResourceScope(String tenant, String type, String id) {
        if ("project".equals(type)) {
            var project = projects.getProject(tenant, id);
            var resolved = repository().resolve(tenant, ShareTarget.Kind.PROJECT, id);
            if (!resolved.workspaceId().equals(project.workspaceId())) throw denied();
            return resolved;
        }
        if (!"export".equals(type)) {
            throw denied();
        }
        var targets = repository().exportParents(tenant, id);
        if (targets.size() != 1) {
            throw denied();
        }
        var target = targets.getFirst();
        var project = projects.getProject(tenant, target.projectId());
        if (target.workspaceId() != null && !target.workspaceId().equals(project.workspaceId())) {
            throw denied();
        }
        var resolved = repository().resolve(tenant, target.kind(), id);
        if (!resolved.instance().equals(target.instance()) || !resolved.projectId().equals(project.id())
                || !resolved.workspaceId().equals(project.workspaceId())) throw denied();
        return resolved;
    }

    private CanonicalActor requireCurrentAdmin(String tenantId) {
        var actor = currentUser();
        if (!actor.tenantId().equals(tenantId) || !actor.roles().contains("ADMIN")) {
            throw denied();
        }
        return actor;
    }

    // Reconfirmation is explicit and versioned. It cannot bind an unknown
    // legacy row, change a recipient or transfer a grant to another instance.
    @Transactional
    public void reviewOwnGrant(String grantId) {
        var actor = currentUser();
        var store = repository();
        var original = store.lockOwn(actor.tenantId(), actor.actorId(), grantId).stream()
                .findFirst().orElseThrow(SharedResourceService::denied);
        var target = requireResourceScope(actor.tenantId(), original.resourceType(), original.resourceId());
        if (!"READ".equalsIgnoreCase(original.permission())
                || (original.expiresAt() != null && !original.expiresAt().isAfter(Instant.now()))) throw denied();
        require(authorization.decide(ShareOperation.REVIEW.on(
                actor, target, original.sharedWithUserId(), grantId, null)));
        store.confirm(original, target);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listGrantsForTenant(String tenantId, boolean includeRevoked) {
        var admin = requireCurrentAdmin(tenantId);
        var operation = includeRevoked ? ShareOperation.HISTORY : ShareOperation.CURRENT;
        require(authorization.decide(operation.scoped(admin, tenantId, null)));
        boolean current = true;
        if (includeRevoked) {
            var live = authorization.decide(ShareOperation.CURRENT.scoped(admin, tenantId, null));
            if ("RBAC_ERROR".equals(live.reasonCode())) require(live);
            current = live.allowed();
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (var grant : repository().findManaged(tenantId, admin.actorId(), current, includeRevoked)) {
            Map<String, Object> item = grantToMap(grant);
            item.put("grantId", grant.grantId());
            item.put("sharedWithUserId", grant.sharedWithUserId());
            item.put("grantStatus", grant.status());
            items.add(item);
        }
        return items;
    }

    @Transactional
    public boolean revokeOwnGrant(String grantId) {
        return withdraw(currentUser(), grantId);
    }

    private boolean withdraw(CanonicalActor actor, String grantId) {
        var matching = repository().lockOwn(actor.tenantId(), actor.actorId(), grantId);
        if (matching.isEmpty()) {
            return false;
        }
        var original = matching.getFirst();
        var target = requireResourceScope(actor.tenantId(), original.resourceType(), original.resourceId());
        var decision = authorization.decide(ShareOperation.WITHDRAW.on(
                actor, target, original.sharedWithUserId(), grantId, null));
        if (!decision.allowed() && "SHARING_NOT_FOUND".equals(decision.reasonCode())) return false;
        require(decision);
        return repository().revokeOwn(actor.tenantId(), actor.actorId(), grantId, target);
    }

    @Transactional
    public boolean revokeManagedGrant(String tenantId, String grantId) {
        var admin = requireCurrentAdmin(tenantId);
        var decision = authorization.decide(ShareOperation.REVOKE.scoped(admin, tenantId, grantId));
        if (!decision.allowed() && "SHARING_NOT_FOUND".equals(decision.reasonCode())) return false;
        require(decision);
        var scope = repository().revokeManaged(tenantId, admin.actorId(), grantId);
        if (scope.isEmpty()) return false;

        // The canonical audit record is the final local destination. A failure
        // must escape this transaction, unlike best-effort controller logging.
        var operation = java.util.UUID.randomUUID().toString();
        var details = new LinkedHashMap<String, Object>();
        details.put("operationId", operation);
        details.put("actorId", admin.actorId());
        details.put("targetTenantId", tenantId);
        details.put("scope", scope.get().orphan() ? "CUSTODY" : "BOUND");
        details.put("workspaceId", scope.get().workspaceId());
        details.put("projectId", scope.get().projectId());
        details.put("result", "SUCCESS");
        try {
            audit.record("ADMIN", "ADMIN_REVOKE_SHARED_GRANT", "ADMIN_AUDIT",
                    "shared_resource", grantId, details);
        } catch (RuntimeException unavailable) {
            log.error("Management audit unavailable, rolling back shared withdrawal operation={}", operation);
            throw new AuditUnavailable();
        }
        return true;
    }

    public static final class AuditUnavailable extends RuntimeException {}

    private Map<String, Object> grantToMap(SharedResourceGrant grant) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", grant.resourceId());
        item.put("name", grant.resourceName() != null ? grant.resourceName() : grant.resourceId());
        item.put("description", grant.resourceDescription());
        item.put("status", grant.resourceStatus() != null ? grant.resourceStatus() : "ACTIVE");
        item.put("sharedBy", grant.sharedByUserId());
        item.put("permission", grant.permission());
        item.put("createdAt", grant.createdAt().toString());
        item.put("type", grant.resourceType());
        return item;
    }
}
