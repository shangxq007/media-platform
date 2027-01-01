package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.identity.api.dto.*;
import com.example.platform.identity.domain.*;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.shared.authorization.*;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class TenantProjectService implements ProjectReadQuery {
    private final CanonicalActorResolver actors;
    private final com.example.platform.identity.api.workspace.WorkspaceQueries workspaces;
    private final AuthorizationDecisionPort authorization;
    private static final AuthorizationAction READ = new AuthorizationAction("READ", AuthorizationResourceType.PROJECT, "Read Project");

    private static final AuthorizationAction TENANT_ADMIN = new AuthorizationAction(
            "ADMIN", AuthorizationResourceType.TENANT, "Manage tenant identities");
    private static final AuthorizationAction TENANT_READ = new AuthorizationAction(
            "READ", AuthorizationResourceType.TENANT, "Read tenant");

    private final TenantRepository tenantRepository;
    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final IdentityAccessService identityAccessService;

    public TenantProjectService(TenantRepository tenantRepository,
            ProjectRepository projectRepository,
            UserRepository userRepository,
            IdentityAccessService identityAccessService, CanonicalActorResolver actors, AuthorizationDecisionPort authorization, com.example.platform.identity.api.workspace.WorkspaceQueries workspaces) {
        this.tenantRepository = tenantRepository;
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.identityAccessService = identityAccessService;
        this.actors = java.util.Objects.requireNonNull(actors);
        this.workspaces=workspaces;
        this.authorization = java.util.Objects.requireNonNull(authorization);
    }

    public TenantResponse createTenant(CreateTenantRequest request) {
        String id = ("ten_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        Tenant tenant = new Tenant(id, request.name(), Tenant.TenantStatus.ACTIVE, Instant.now());
        tenantRepository.save(tenant);
        return TenantResponse.from(tenant);
    }

    public TenantResponse getTenant(String tenantId) {
        requireTenantPermission(tenantId, TENANT_READ);
        return TenantResponse.from(requireTenant(tenantId));
    }

    @org.springframework.transaction.annotation.Transactional
    public ProjectResponse createProject(String tenantId, CreateProjectRequest request) {
        var actor=requireReadActor(tenantId);
        if(request.workspaceId()==null||request.workspaceId().isBlank())throw new PlatformException(CommonErrorCode.INVALID_REQUEST,"Explicit Workspace required");
        var workspace=workspaces.getWorkspace(request.workspaceId());
        if(!tenantId.equals(workspace.tenantId()))throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION,"Project scope unavailable");
        authorization.requireAuthorized(new AuthorizationRequest(actor,
                new AuthorizationAction("CREATE",AuthorizationResourceType.PROJECT,"Create Project"),
                new AuthorizableResourceRef(AuthorizationResourceType.PROJECT,null,tenantId),
                new AuthorizationContext("project-create",workspace.id(),Map.of())));
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
        String id = ("prj_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        Project project = new Project(id, tenantId, request.name(),
                request.description() != null ? request.description() : "",
                Project.ProjectStatus.ACTIVE, Instant.now(), request.workspaceId());
        projectRepository.saveOwned(project, actor.actorId());
        return ProjectResponse.from(project);
    }

    @Override
    public List<ProjectResponse> listProjects(String tenantId) {
        return listProjects(tenantId, null);
    }

    public List<ProjectResponse> listProjects(String tenantId, String workspaceId) {
        CanonicalActor actor = requireReadActor(tenantId);
        checkWorkspace(tenantId, workspaceId);
        return projectRepository.findByTenantId(tenantId).stream()
                .filter(project -> workspaceId == null || workspaceId.equals(project.workspaceId()))
                .filter(project -> {
                    var decision = authorization.decide(readRequest(actor, tenantId, project.id()));
                    if ("RBAC_ERROR".equals(decision.reasonCode())) {
                        throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Project discovery unavailable");
                    }
                    return decision.allowed();
                })
                .map(ProjectResponse::from).toList();
    }

    @Override
    public ProjectResponse getProject(String tenantId, String projectId) {
        return getProject(tenantId, projectId, null);
    }

    // An explicit selector narrows discovery. The personal list keeps its own scope.
    private void checkWorkspace(String tenantId, String workspaceId) {
        if (workspaceId == null) return;
        if (workspaceId.isBlank()) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Workspace required");
        }
        var workspace = workspaces.getWorkspace(workspaceId);
        if (!workspaceId.equals(workspace.id()) || !tenantId.equals(workspace.tenantId())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Workspace unavailable");
        }
    }

    public ProjectResponse getProject(String tenantId, String projectId, String workspaceId) {
        CanonicalActor actor = requireReadActor(tenantId);
        checkWorkspace(tenantId, workspaceId);
        if (projectId == null || projectId.isBlank()) throw new PlatformException(CommonErrorCode.RESOURCE_NOT_FOUND, "Resource not found");
        var decision = authorization.decide(readRequest(actor, tenantId, projectId));
        if ("RBAC_ERROR".equals(decision.reasonCode())) {
            throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Project authority unavailable");
        }
        if (!decision.allowed()) throw new AuthorizationDeniedException(decision);
        Project project = projectRepository.findByIdAndTenant(projectId, tenantId)
                .filter(row -> workspaceId == null || workspaceId.equals(row.workspaceId()))
                .orElseThrow(() -> new PlatformException(CommonErrorCode.RESOURCE_NOT_FOUND, "Resource not found"));
        return ProjectResponse.from(project);
    }

    // No HTTP surface. A transfer is an explicit act by a qualified current owner,
    // never a claim on an unassigned historical project.
    @org.springframework.transaction.annotation.Transactional(
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public void transferOwnership(String projectId, String successor) {
        var tenant = TenantContext.get();
        var actor = requireReadActor(tenant);
        var decision = authorization.decide(ShareOperation.TRANSFER.inProject(actor, projectId, successor));
        if ("RBAC_ERROR".equals(decision.reasonCode())) {
            throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Authorization unavailable");
        }
        if (!decision.allowed() || !projectRepository.transfer(tenant, projectId, actor.actorId(), successor)) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Transfer unavailable");
        }
    }

    private CanonicalActor requireReadActor(String tenantId) {
        CanonicalActor actor = actors.resolveCurrentActor().orElseThrow(() -> new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authentication required"));
        if (tenantId == null || tenantId.isBlank() || !tenantId.equals(TenantContext.get()) || !tenantId.equals(actor.tenantId()))
            throw new AuthorizationDeniedException(AuthorizationDecision.deny("TENANT_BOUNDARY", "IDENTITY", "Resource unavailable"));
        return actor;
    }

    private AuthorizationRequest readRequest(CanonicalActor actor, String tenantId, String projectId) {
        return new AuthorizationRequest(actor, READ,
                new AuthorizableResourceRef(AuthorizationResourceType.PROJECT, projectId, tenantId, projectId, null),
                new AuthorizationContext("project-read", null, Map.of()));
    }

    public UserResponse createUser(String tenantId, CreateUserRequest request) {
        requireTenantAdministrator(tenantId);
        requireTenant(tenantId);
        String id = ("usr_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        User user = new User(id, tenantId, request.username(), request.email(),
                request.roleOrDefault(), User.UserStatus.ACTIVE, Instant.now());
        userRepository.save(user);
        return UserResponse.from(user);
    }

    public List<UserResponse> listUsers(String tenantId) {
        requireTenantAdministrator(tenantId);
        return userRepository.findByTenantId(tenantId).stream()
                .map(UserResponse::from)
                .collect(Collectors.toList());
    }

    public CreateApiKeyResponse createApiKey(String tenantId, CreateApiKeyRequest request) {
        requireTenantAdministrator(tenantId);
        requireTenant(tenantId);
        String plainKey = "ak_" + UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        String hashedKey = identityAccessService.hashApiKey(plainKey);
        String fingerprint = identityAccessService.fingerprint(plainKey);
        String id = ("ak_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        ApiKeyRecord record = new ApiKeyRecord(id, tenantId, fingerprint, hashedKey,
                request.principal(), Instant.now(), null, null);
        identityAccessService.storeRecord(record);
        return new CreateApiKeyResponse(id, plainKey, fingerprint, request.principal(), Instant.now());
    }

    public List<ApiKeySummaryResponse> listApiKeys(String tenantId) {
        requireTenantAdministrator(tenantId);
        return identityAccessService.listRecords(tenantId).stream()
                .map(ApiKeySummaryResponse::from)
                .collect(Collectors.toList());
    }

    /**
     * List all tenants for platform admin. No TenantContext restriction —
     * caller must have ADMIN role (enforced by controller).
     *
     * @param limit max number to return (clamped to [1, 500])
     */
    public List<TenantResponse> listAllTenants(int limit) {
        return tenantRepository.findAll(limit).stream()
                .map(TenantResponse::from)
                .collect(Collectors.toList());
    }

    private Tenant requireTenant(String tenantId) {
        return tenantRepository.findById(tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Tenant not found"));
    }

    public String requireTenantAdministrator(String tenantId) {
        return requireTenantPermission(tenantId, TENANT_ADMIN).tenantId();
    }

    private CanonicalActor requireTenantPermission(String tenantId, AuthorizationAction action) {
        if (tenantId == null || tenantId.isBlank() || !tenantId.equals(TenantContext.get())) {
            throw new IllegalArgumentException("Resource not found");
        }
        var actor = requireReadActor(tenantId);
        if (action == TENANT_ADMIN && actor.actorType() != ActorType.USER)
            throw new AuthorizationDeniedException(AuthorizationDecision.deny("RBAC_DENY", "IDENTITY"));
        authorization.requireAuthorized(new AuthorizationRequest(actor, action,
                new AuthorizableResourceRef(AuthorizationResourceType.TENANT, tenantId, tenantId),
                new AuthorizationContext("identity-surface", null, Map.of())));
        return actor;
    }
}
