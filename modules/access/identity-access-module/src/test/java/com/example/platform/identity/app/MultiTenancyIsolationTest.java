package com.example.platform.identity.app;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.example.platform.identity.api.dto.*;
import com.example.platform.shared.web.TenantContext;

/**
 * Multi-tenancy isolation tests.
 */
class MultiTenancyIsolationTest extends IdentityPostgresFixture {
    private TenantProjectService tenantProjectService;

    @AfterEach void clearScope() { TenantContext.clear(); }

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        ApiKeyRepository apiKeyRepository = new ApiKeyRepository(dsl);
        ProjectRepository projectRepository = new ProjectRepository(dsl);
        TenantRepository tenantRepository = new TenantRepository(dsl);
        UserRepository userRepository = new UserRepository(dsl);

        IdentityProperties properties = new IdentityProperties();
        properties.setApiKeyAuthEnabled(false);
        properties.setApiKeys(new LinkedHashMap<>());
        var identityAccessService = new IdentityAccessService(properties, apiKeyRepository);
        var workspaces=org.mockito.Mockito.mock(com.example.platform.identity.api.workspace.WorkspaceQueries.class);
        org.mockito.Mockito.when(workspaces.getWorkspace(org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation->
                new com.example.platform.identity.api.workspace.WorkspaceResponse(invocation.getArgument(0),TenantContext.get(),"Fixture",null,"FREE","ACTIVE",Instant.now(),Instant.now()));
        tenantProjectService = new TenantProjectService(tenantRepository, projectRepository,
                userRepository, identityAccessService,
                () -> java.util.Optional.ofNullable(TenantContext.get()).map(tenant -> com.example.platform.shared.authorization.CanonicalActor.user("fixture", tenant, java.util.Set.of(), "test")),
                request -> com.example.platform.shared.authorization.AuthorizationDecision.allow("tenant-repository-test-only"), workspaces);
    }

    private com.example.platform.identity.api.dto.ProjectResponse createProjectForFixture(String tenant,CreateProjectRequest request) {
        dsl.execute("""
                insert into identity.workspace(id,tenant_id,name,created_at,updated_at)
                values (?,?,'Fixture',now(),now()) on conflict (id) do nothing
                """, "fixture-ws-" + tenant, tenant);
        String previous=TenantContext.get();TenantContext.set(tenant);
        try {return tenantProjectService.createProject(tenant,new CreateProjectRequest(request.name(),request.description(),"fixture-ws-"+tenant));}
        finally {if(previous==null)TenantContext.clear();else TenantContext.set(previous);}
    }

    @Test
    void tenantContext_storesAndRetrievesTenantId() {
        TenantContext.set("tenant-1");
        assertEquals("tenant-1", TenantContext.get());
    }

    @Test
    void tenantContext_clearRemovesTenantId() {
        TenantContext.set("tenant-1");
        TenantContext.clear();
        assertNull(TenantContext.get());
    }

    @Test
    void tenantContext_getReturnsNullWhenNotSet() {
        assertNull(TenantContext.get());
    }

    @Test
    void tenantA_cannotAccessTenantB_project() {
        TenantContext.clear();
        var tenantA = tenantProjectService.createTenant(new CreateTenantRequest("Tenant A"));
        var projectA = createProjectForFixture(tenantA.id(),
                new CreateProjectRequest("Project A", "desc"));

        var tenantB = tenantProjectService.createTenant(new CreateTenantRequest("Tenant B"));
        var projectB = createProjectForFixture(tenantB.id(),
                new CreateProjectRequest("Project B", "desc"));

        TenantContext.set(tenantA.id());

        assertThrows(com.example.platform.shared.web.PlatformException.class, () -> {
            tenantProjectService.getProject(tenantA.id(), projectB.id());
        });
    }

    @Test
    void tenantA_cannotListTenantB_projects() {
        TenantContext.clear();
        var tenantA = tenantProjectService.createTenant(new CreateTenantRequest("Tenant A"));
        createProjectForFixture(tenantA.id(),
                new CreateProjectRequest("Project A", "desc"));

        var tenantB = tenantProjectService.createTenant(new CreateTenantRequest("Tenant B"));
        createProjectForFixture(tenantB.id(),
                new CreateProjectRequest("Project B", "desc"));

        TenantContext.set(tenantA.id());

        var projects = tenantProjectService.listProjects(tenantA.id());
        assertEquals(1, projects.size());
        assertEquals("Project A", projects.get(0).name());
    }

    @Test
    void sameTenant_canAccessOwnProject() {
        TenantContext.clear();
        var tenantA = tenantProjectService.createTenant(new CreateTenantRequest("Tenant A"));
        var project = createProjectForFixture(tenantA.id(),
                new CreateProjectRequest("My Project", "desc"));

        TenantContext.set(tenantA.id());

        var retrieved = tenantProjectService.getProject(tenantA.id(), project.id());
        assertEquals("My Project", retrieved.name());
        assertEquals(tenantA.id(), retrieved.tenantId());
    }

    @Test
    void sameTenant_canListOwnProjects() {
        TenantContext.clear();
        var tenantA = tenantProjectService.createTenant(new CreateTenantRequest("Tenant A"));
        createProjectForFixture(tenantA.id(),
                new CreateProjectRequest("Project 1", "desc"));
        createProjectForFixture(tenantA.id(),
                new CreateProjectRequest("Project 2", "desc"));

        TenantContext.set(tenantA.id());

        var projects = tenantProjectService.listProjects(tenantA.id());
        assertEquals(2, projects.size());
    }

    @Test
    void noTenantContext_rejectsProjectDisclosure() {
        TenantContext.clear();

        var tenantA = tenantProjectService.createTenant(new CreateTenantRequest("Tenant A"));
        var project = createProjectForFixture(tenantA.id(),
                new CreateProjectRequest("Project A", "desc"));

        assertThrows(com.example.platform.shared.web.PlatformException.class, () -> tenantProjectService.getProject(tenantA.id(), project.id()));
    }

    @Test
    void tenantA_cannotCreateUserForTenantB() {
        TenantContext.clear();
        var tenantA = tenantProjectService.createTenant(new CreateTenantRequest("Tenant A"));
        var tenantB = tenantProjectService.createTenant(new CreateTenantRequest("Tenant B"));

        TenantContext.set(tenantA.id());

        assertThrows(IllegalArgumentException.class, () -> {
            tenantProjectService.createUser(tenantB.id(),
                    new CreateUserRequest("hacker", "h@evil.com", "ADMIN"));
        });
    }
}
