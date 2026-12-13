package com.example.platform.web.collaboration;

import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.app.UserRepository;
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

    private final Optional<SharedResourceJdbcRepository> jdbcRepository;

    private final CanonicalActorResolver actors;
    private final UserRepository users;

    public SharedResourceService(Optional<SharedResourceJdbcRepository> jdbcRepository,
                                 CanonicalActorResolver actors, UserRepository users) {
        this.jdbcRepository = jdbcRepository;
        this.actors = actors;
        this.users = users;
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

    private static PlatformException denied() {
        return new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Sharing scope unavailable");
    }

    private SharedResourceJdbcRepository repository() {
        return jdbcRepository.orElseThrow(() ->
                new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Sharing storage unavailable"));
    }

    public Map<String, Object> listSharedResources(String tenantId, String userId) {
        List<Map<String, Object>> sharedProjects = new ArrayList<>();
        List<Map<String, Object>> sharedExports = new ArrayList<>();

        if (jdbcRepository.isPresent() && tenantId != null && userId != null) {
            for (SharedResourceJdbcRepository.SharedResourceGrant grant :
                    jdbcRepository.get().findActiveForRecipient(tenantId, userId)) {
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
    public SharedResourceJdbcRepository.SharedResourceGrant grantAccess(
            GrantSharedResourceRequest request, String declaredActor) {
        var actor = currentUser();
        if (request.tenantId() != null && !actor.tenantId().equals(request.tenantId())) {
            throw denied();
        }
        if ((request.sharedByUserId() != null && !actor.actorId().equals(request.sharedByUserId()))
                || (declaredActor != null && !actor.actorId().equals(declaredActor))) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Inconsistent sharing identity");
        }
        var store = repository();
        if (!users.isUsableMembership(request.sharedWithUserId(), actor.tenantId())) {
            throw denied();
        }
        String type = request.resourceType() == null ? "project" : request.resourceType();
        var grant = new SharedResourceJdbcRepository.SharedResourceGrant(
                "srg_" + java.util.UUID.randomUUID().toString().replace("-", ""),
                actor.tenantId(), type, request.resourceId(),
                request.resourceName() == null ? request.resourceId() : request.resourceName(),
                null, "ACTIVE", actor.actorId(), request.sharedWithUserId(),
                request.permission() == null ? "READ" : request.permission(),
                "ACTIVE", Instant.now(), null);
        store.save(grant);
        return grant;
    }

    private void requireCurrentAdmin(String tenantId) {
        var actor = currentUser();
        if (!actor.tenantId().equals(tenantId) || !actor.roles().contains("ADMIN")) {
            throw denied();
        }
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listGrantsForTenant(String tenantId, boolean includeRevoked) {
        requireCurrentAdmin(tenantId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (var grant : repository().findByTenant(tenantId, includeRevoked)) {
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
        var actor = currentUser();
        return repository().revokeOwn(actor.tenantId(), actor.actorId(), grantId);
    }

    @Transactional
    public boolean revokeManagedGrant(String tenantId, String grantId) {
        requireCurrentAdmin(tenantId);
        return repository().revokeManaged(tenantId, grantId);
    }

    private Map<String, Object> grantToMap(SharedResourceJdbcRepository.SharedResourceGrant grant) {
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
