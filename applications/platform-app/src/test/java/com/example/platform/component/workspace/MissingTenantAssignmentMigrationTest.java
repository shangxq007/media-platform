package com.example.platform.component.workspace;

import com.example.platform.identity.app.PermissionService;
import com.example.platform.identity.infrastructure.RoleRepository;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the V1 quarantine flag with real permission readers. The boolean is a missing
 * tenant attribution in V1. No supported upgrade infers it from a matching resource ID. */
class MissingTenantAssignmentMigrationTest extends AccountResourceExecutionAcceptanceTest {
    @ParameterizedTest
    @CsvSource({
        "workspace,missing,false", "workspace,missing,true",
        "tenant,missing,false", "tenant,missing,true",
        "workspace,ACTIVE,false", "project,ACTIVE,false", "tenant,ACTIVE,false",
        "workspace,INACTIVE,false", "project,INACTIVE,false", "tenant,INACTIVE,false"
    })
    void missingTenantUpgradePreservesHistory(String scope, String tenantState, boolean missingAttribution) throws Exception {
        String key = scope + "-" + tenantState + "-" + missingAttribution;
        boolean missing = tenantState.equals("missing");
        var before = row(key);
        assertEquals(missing || missingAttribution, before.get("scope_unresolved"));
        assertEquals(missingAttribution ? null : "t-" + key, before.get("tenant_id"));
        assertEquals(scope.equals("project") ? "p-" + key : null, before.get("project_id"));
        assertEquals(scope.equals("workspace") ? "w-" + key : null, before.get("workspace_id"));
        assertEquals("historical-owner", before.get("assigned_by"));
        var roles = context.getBean(RoleRepository.class);
        var permissions = context.getBean(PermissionService.class);
        assertEquals(!missing, roles.findUserRoleAssignmentsByUserId("u-" + key)
                .stream().anyMatch(a -> a.id().equals(key)));
        if (missing) {
            assertEquals(0, count("select count(*) from identity.tenant where id=?", "t-" + key));
            assertFalse(permissions.hasPermission("u-" + key, "t-" + key, "w-" + key, "READ"));
            assertFalse(permissions.hasTenantPermission("u-" + key, "t-" + key, "READ"));
            jdbc.update("insert into identity.tenant(id,name,status,created_at) values (?,'Restored','ACTIVE',now())", "t-" + key);
            assertTrue(roles.findUserRoleAssignmentsByUserId("u-" + key).isEmpty());
            assertEquals(before, row(key), "Restoring a tenant cannot classify an unresolved role");
        } else {
            // INACTIVE is the inherited scenario name. SUSPENDED is the actual Tenant status.
            String status = tenantState.equals("INACTIVE") ? "SUSPENDED" : tenantState;
            assertEquals(status, jdbc.queryForObject("select status from identity.tenant where id=?", String.class, "t-" + key));
            if (status.equals("SUSPENDED")) {
                assertThrows(com.example.platform.shared.web.PlatformException.class, () ->
                        accounts.createMembership(operator(), account, "t-" + key, "denied", "denied@test.invalid", "MEMBER"));
                assertEquals(0, count("select count(*) from identity.\"user\" where tenant_id=? and account_id=?", "t-" + key, account));
            }
        }
        assertEquals(!missing && scope.equals("workspace"),
                permissions.hasPermission("u-" + key, "t-" + key, "w-" + key, "READ"));
        assertEquals(!missing && scope.equals("project"),
                permissions.hasProjectPermission("u-" + key, "t-" + key, "p-" + key, "READ"));
        assertEquals(!missing && scope.equals("tenant"), permissions.hasTenantPermission("u-" + key, "t-" + key, "READ"));
        assertFalse(permissions.hasProjectPermission("u-" + key, "tenant-old", "p-" + key, "READ"));
        String assignment = bindUpgradedScope(key);
        assertScopePermissions(permissions, scope, !missing);
        if (missing) verifyMaterializedConsumer(assignment, "role-old-read", row(assignment));
        assertUpgradeReplay();
        assertEquals(before, row(key), "Flyway replay cannot clear quarantine or change assignment history");
    }

    private Map<String,Object> row(String assignment) {
        return jdbc.queryForMap("""
                select id, tenant_id, workspace_id, project_id, user_id, role_id, assigned_by,
                       created_at, scope_unresolved, share_epoch from identity.user_role_assignment where id=?
                """, assignment);
    }

    private void assertScopePermissions(PermissionService permissions, String scope, boolean usable) {
        assertEquals(usable && scope.equals("workspace"), permissions.hasPermission(member, tenant, wsA, "READ"));
        assertEquals(usable && scope.equals("workspace"), permissions.resolvePermissions(member, wsA).contains("READ"));
        assertEquals(usable && scope.equals("tenant"), permissions.hasTenantPermission(member, tenant, "READ"));
        assertEquals(usable && scope.equals("project"), permissions.hasProjectPermission(member, tenant, projectA, "READ"));
        assertFalse(permissions.hasProjectPermission(member, tenant, projectB, "READ"));
    }

    private void assertExcluded(RoleRepository roles, PermissionService permissions, String assignment) {
        assertTrue(roles.findUserRoleAssignmentsByUserId(member).stream().noneMatch(a -> assignment.equals(a.id())));
        assertTrue(roles.findUserRoleAssignmentsByWorkspaceId(wsA).stream().noneMatch(a -> assignment.equals(a.id())));
        assertTrue(roles.findTenantRoleAssignments(member, tenant).stream().noneMatch(a -> assignment.equals(a.id())));
        assertTrue(roles.findProjectRoleAssignments(member, tenant, projectA).stream().noneMatch(a -> assignment.equals(a.id())));
        assertScopePermissions(permissions, "workspace", false);
    }

    private void verifyMaterializedConsumer(String assignment, String role,
            Map<String,Object> preserved) throws Exception {
        String other = readId(callScope(tenant, creator, "POST", "/api/identity/tenants/" + tenant + "/projects",
                Map.of("name", "Another Project", "workspaceId", wsA)), "id");
        var roles = context.getBean(RoleRepository.class);
        assertExcluded(roles, context.getBean(PermissionService.class), assignment);
        assertEquals(403, callScope(tenant, member, "GET", "/api/identity/projects/" + projectA, null).statusCode());
        assertEquals(403, callScope(tenant, member, "GET", "/api/identity/projects/" + other, null).statusCode());
        String roleKey = roles.findById(role).orElseThrow().roleKey();
        roles.deleteMemberAssignments(wsA, member);
        roles.deleteUserRoleAssignmentByWorkspace(member, roleKey, wsA);
        roles.deleteUserRoleAssignment(member, roleKey);
        assertEquals(preserved, row(assignment), "Ordinary removal preserves quarantined history");
        String path = "/api/workspaces/" + wsA + "/members/" + memberId(wsA, member) + "/roles";
        assertEquals(403, callScope(tenant, member, "POST", path, Map.of("roleKey", roleKey, "assignedBy", creator)).statusCode());
        assertEquals(200, callScope(tenant, creator, "POST", path, Map.of("roleKey", roleKey, "assignedBy", creator)).statusCode());
        assertEquals(1, count("select count(*) from identity.user_role_assignment where user_id=? and role_id=? and not scope_unresolved and id<>?", member, role, assignment));
        assertEquals(preserved, row(assignment), "Canonical grant creates a separate assignment");
        assertEquals(200, callScope(tenant, member, "GET", "/api/identity/projects/" + projectA, null).statusCode());
    }
}
