package com.example.platform.web;

import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.entitlement.app.EntitlementPolicyService;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.identity.app.PermissionService;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.app.WorkspaceService;
import com.example.platform.identity.api.dto.ProjectResponse;
import com.example.platform.shared.web.PlatformException;
import org.springframework.mock.web.MockHttpServletRequest;
import com.example.platform.policy.featureflag.FeatureFlagService;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class MeControllerProjectsAuthorizationTest {

    private final ProjectReadQuery projects = mock(ProjectReadQuery.class);
    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final PermissionService permissions = mock(PermissionService.class);
    private final MeController controller = new MeController(
            workspaces, projects, permissions,
            mock(EntitlementService.class), mock(EntitlementPolicyService.class),
            mock(FeatureFlagService.class), mock(AuditPort.class),
            mock(com.example.platform.web.collaboration.SharedResourceService.class));

    @BeforeEach
    void resetFixtures() {
        reset(projects);
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clearRequestState() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void missingAuthenticationIsUnauthorized() {
        assertEquals(401, controller.getProjects(0, 20).getStatusCode().value());
        verifyNoInteractions(projects);
    }

    @Test
    void authenticatedIdentityWithoutTenantScopeIsForbidden() {
        authenticate("user-a");
        assertEquals(403, controller.getProjects(0, 20).getStatusCode().value());
        verifyNoInteractions(projects);
    }

    @Test
    void authenticatedTenantScopeUsesOnlyServerContext() {
        authenticate("user-a");
        TenantContext.set("tenant-a");
        when(projects.listProjects("tenant-a")).thenReturn(List.of());

        var response = controller.getProjects(0, 20);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(Map.of("projects", List.of(), "total", 0, "page", 0, "size", 20), response.getBody());
        verify(projects).listProjects("tenant-a");
        verify(projects, never()).listProjects("user-a");
    }

    @Test
    void requestContextsDoNotCrossBetweenThreads() throws Exception {
        var seenTenants = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        doAnswer(invocation -> {
            seenTenants.add(invocation.getArgument(0));
            return List.of();
        }).when(projects).listProjects(anyString());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> scopedResult("tenant-a"));
            var second = executor.submit(() -> scopedResult("tenant-b"));
            assertEquals("tenant-a", first.get());
            assertEquals("tenant-b", second.get());
        } finally {
            executor.shutdownNow();
        }
        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Set.of("tenant-a", "tenant-b"), new java.util.HashSet<>(seenTenants));
    }

    @Test
    void aBrokenDiscoveryQueryCannotBeReportedAsNoProjects() {
        authenticate("user-a");
        TenantContext.set("tenant-a");
        when(projects.listProjects("tenant-a")).thenThrow(new IllegalStateException("unavailable"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> controller.getProjects(0, 20));
    }

    private String scopedResult(String tenant) {
        try {
            authenticate(tenant + "-user");
            TenantContext.set(tenant);
            when(projects.listProjects(tenant)).thenReturn(List.of());
            controller.getProjects(0, 20);
            return tenant;
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
        }
    }

    private void authenticate(String subject) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(subject, null, List.of()));
    }

    private MockHttpServletRequest dashboard(String... ids) {
        authenticate("alice");
        TenantContext.set("tenant-a");
        var request = new MockHttpServletRequest("GET", "/api/me/dashboard");
        request.setAttribute("jwt.subject", "alice");
        request.setAttribute("jwt.tenantId", "tenant-a");
        if (ids.length > 0) request.addParameter("workspaceId", ids);
        return request;
    }

    @Test
    void personalAndSelectedRecentItemsAreLimitedIndependently() {
        when(workspaces.currentMembership("other")).thenReturn(
                new WorkspaceService.Membership("other", "tenant-a", "alice", "Workspace B", "ACTIVE", "EDITOR"));
        when(projects.listProjects("tenant-a")).thenReturn(java.util.stream.IntStream.range(0, 7)
                .mapToObj(i -> new ProjectResponse("p" + i, "tenant-a", "sample", "", "ACTIVE",
                        java.time.Instant.EPOCH, i == 6 ? "other" : "first")).toList());
        var personal = controller.getDashboard(dashboard()).getBody();
        assertEquals("PERSONAL", personal.get("scope"));
        assertEquals(5, ((List<?>) personal.get("recentProjects")).size());
        var scoped = controller.getDashboard(dashboard("other")).getBody();
        assertEquals("WORKSPACE", scoped.get("scope"));
        assertEquals("other", ((Map<?, ?>) scoped.get("workspace")).get("id"));
        var recent = (List<?>) scoped.get("recentProjects");
        assertEquals(1, recent.size());
        assertEquals("p6", ((Map<?, ?>) recent.getFirst()).get("id"));
    }

    @Test
    void tenantIdAndAmbiguousSelectorsDoNotEstablishWorkspaceAccess() {
        when(workspaces.currentMembership("tenant-a")).thenThrow(new PlatformException(
                com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION, "Workspace unavailable"));
        when(workspaces.currentMembership("other")).thenReturn(
                new WorkspaceService.Membership("other", "tenant-a", "bob", "Workspace B", "ACTIVE", "OWNER"));
        for (var request : List.of(dashboard("other"), dashboard("tenant-a"), dashboard("first", "other"), dashboard(""))) {
            org.junit.jupiter.api.Assertions.assertThrows(PlatformException.class, () -> controller.getDashboard(request));
        }
        verifyNoInteractions(projects);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "NONE", "READ", "ADMIN", "MEMBER_MANAGE", "ADMIN,MEMBER_MANAGE", "ERROR"
    })
    void quickActionsKeepOptionalReasonsAndExistingTenantAuthority(String variant) {
        if ("ERROR".equals(variant)) {
            when(permissions.resolveTenantPermissions("alice", "tenant-a")).thenThrow(new IllegalStateException());
        } else {
            when(permissions.resolveTenantPermissions("alice", "tenant-a"))
                    .thenReturn("NONE".equals(variant) ? java.util.Set.of() : java.util.Set.of(variant.split(",")));
        }
        var actions = (List<?>) controller.getDashboard(dashboard()).getBody().get("quickActions");
        assertEquals(List.of("new_project", "upload_media", "try_demo", "invite_team", "view_reports", "manage_billing"),
                actions.stream().map(item -> ((Map<?, ?>) item).get("key")).toList());
        for (var item : actions) {
            var action = (Map<?, ?>) item;
            boolean restricted = List.of("invite_team", "manage_billing").contains(action.get("key"));
            boolean enabled = !restricted || List.of("ADMIN", "MEMBER_MANAGE", "ADMIN,MEMBER_MANAGE").contains(variant);
            assertEquals(true, action.get("visible"));
            assertEquals(enabled, action.get("enabled"));
            assertEquals(!enabled, action.containsKey("disabledReason"));
            if (!enabled) assertEquals("ADMIN_PERMISSION_REQUIRED", action.get("disabledReason"));
        }
    }
}
