package com.example.platform.component.workspace;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
/** Canonical membership resolvability is required for usable ownership. */
class WorkspaceMembershipResolutionTest extends WorkspaceAuthorityHttpTest {
    @Test void workspaceRoleCannotManageTenantIdentityAndTenantCountsAreIsolated() throws Exception {
        String ws = create();
        // The HTTP fixture starts with migrated tables and no application seed data.
        context.getBean(com.example.platform.identity.app.BuiltinDataInitializer.class).init();
        var roles = context.getBean(com.example.platform.identity.infrastructure.RoleRepository.class);
        String role = roles.findByKey("ADMIN").orElseThrow().id();
        assertTrue(roles.findPermissionsByRoleId(role).stream().anyMatch(p -> p.permissionKey().equals("ADMIN")));
        String assignment = """
                insert into identity.user_role_assignment (id,tenant_id,workspace_id,user_id,role_id,created_at)
                values (?,?,?,?,?,now())
                """;
        jdbc.update(assignment, UUID.randomUUID().toString(), tenant, ws, creator, role);
        String base = "/api/identity/tenants/" + tenant;
        String overview = "/api/identity/access/overview";
        String accounts = "/api/identity/access/service-accounts";
        long users = count("select count(*) from identity.\"user\" where tenant_id=?", tenant);
        long tenants = count("select count(*) from identity.tenant");
        for (String actor : java.util.List.of(member, creator)) {
            for (String path : java.util.List.of(overview, accounts, base + "/users", base + "/apikeys")) {
                assertEquals(403, call("GET", path, null, actor).statusCode(), path);
            }
            assertEquals(403, call("POST", base + "/users", java.util.Map.of(
                    "username", "unavailable", "email", "example@test.invalid", "role", "ADMIN"), actor).statusCode());
            assertEquals(403, call("POST", base + "/apikeys", java.util.Map.of("principal", "unavailable"), actor).statusCode());
        }
        assertEquals(users, count("select count(*) from identity.\"user\" where tenant_id=?", tenant));
        assertEquals(0, count("select count(*) from identity.api_key where tenant_id=?", tenant));

        String other = jdbc.queryForObject("select tenant_id from identity.\"user\" where id=?", String.class, foreign);
        String insert = """
                insert into identity.api_key (id, tenant_id, fingerprint, hashed_key, principal, created_at, revoked_at)
                values (?,?, 'display', ?, ?, now(), case when ? then now() end)
                """;
        for (String name : java.util.List.of("local", "local", "revoked", "foreign")) {
            String id = UUID.randomUUID().toString();
            jdbc.update(insert, id, name.equals("foreign") ? other : tenant, "fixture-" + id, name, name.equals("revoked"));
        }
        String tenantRole = UUID.randomUUID().toString();
        jdbc.update(assignment, tenantRole, tenant, null, creator, role);
        var response = call("GET", overview, null, creator);
        assertEquals(200, response.statusCode());
        var summary = json.readTree(response.body());
        assertEquals(3, summary.get("apiKeyCount").asInt());
        assertEquals(2, summary.get("activeKeyCount").asInt());
        assertEquals(1, summary.get("revokedKeyCount").asInt());
        assertEquals(json.valueToTree(java.util.List.of(java.util.Map.of("principal", "local"))),
                json.readTree(call("GET", accounts, null, creator).body()));
        var keys = json.readTree(call("GET", base + "/apikeys", null, creator).body());
        assertEquals(3, keys.size());
        for (var item : keys) {
            assertNotEquals("foreign", item.get("principal").asText());
            assertFalse(item.has("hashedKey") || item.has("apiKey"));
        }
        assertEquals(users, json.readTree(call("GET", base + "/users", null, creator).body()).size());
        assertNotEquals(200, call("GET", "/api/identity/tenants/" + other + "/apikeys", null, creator).statusCode());
        assertEquals(403, call("POST", "/api/identity/tenants", java.util.Map.of("name", "unavailable"), creator).statusCode());
        assertEquals(tenants, count("select count(*) from identity.tenant"));
        assertEquals(1, jdbc.update("delete from identity.user_role_assignment where id=?", tenantRole));
        assertEquals(403, call("GET", accounts, null, creator).statusCode());
    }

    @Test void duplicatedMembershipMustNotCountAsAnotherUsableOwner() throws Exception {
        String ws=create();assertEquals(200,add(ws,member,"OWNER",creator).statusCode());
        assertEquals(200,call("GET",path(ws),null,member).statusCode(),"healthy second-owner positive control");
        // Baseline addMember inserted duplicate rows; actual schema has no workspace/user uniqueness.
        jdbc.update("insert into identity.workspace_member(id,workspace_id,user_id,role,status,joined_at,updated_at) values (?,?,?,'OWNER','ACTIVE',now(),now())","duplicate-"+UUID.randomUUID(),ws,member);
        addOwnerRoleAssignment(ws);
        var before=jdbc.queryForList("select * from identity.workspace_member where workspace_id=? order by id",ws);
        var assignments=jdbc.queryForList("select * from identity.user_role_assignment where workspace_id=? order by id",ws);
        long audits=ownerAudits();
        var secondRead=call("GET",path(ws),null,member);
        assertNotEquals(200,secondRead.statusCode(),"duplicate membership is unusable through canonical actor access");
        var removal=call("DELETE",path(ws)+"/members/"+creator,null,creator);
        var after=jdbc.queryForList("select * from identity.workspace_member where workspace_id=? order by id",ws);
        System.out.println("DUPLICATE_OWNER_PROBE secondRead="+secondRead.statusCode()+" removal="+removal.statusCode()+" remainingActive="+members(ws));
        assertAll(()->assertEquals(409,removal.statusCode(),"do not remove last usable owner"),()->assertEquals(before,after),
                ()->assertEquals(assignments,jdbc.queryForList("select * from identity.user_role_assignment where workspace_id=? order by id",ws)),
                ()->assertEquals(audits,ownerAudits()));
        assertEquals(200,call("GET",path(ws),null,creator).statusCode());
        assertEquals(200,call("GET","/api/workspaces/"+ws+"/entitlements/grants",null,creator).statusCode());
    }

    @Test void anotherStatusOrRoleStillMakesTheCanonicalMembershipAmbiguous() throws Exception {
        for(String status:java.util.List.of("REMOVED","INACTIVE")) {
            String ws=create();assertEquals(200,add(ws,member,"OWNER",creator).statusCode());
            assertEquals(200,call("GET",path(ws),null,member).statusCode());
            jdbc.update("insert into identity.workspace_member(id,workspace_id,user_id,role,status,joined_at,updated_at) values (?,?,?,'VIEWER',?,now(),now())","duplicate-"+UUID.randomUUID(),ws,member,status);
            addOwnerRoleAssignment(ws);
            var before=jdbc.queryForList("select * from identity.workspace_member where workspace_id=? order by id",ws);
            var roles=jdbc.queryForList("select * from identity.user_role_assignment where workspace_id=? order by id",ws);long audits=ownerAudits();
            assertNotEquals(200,call("GET",path(ws),null,member).statusCode());
            assertNotEquals(200,call("GET","/api/workspaces/"+ws+"/entitlements/grants",null,member).statusCode());
            var removal=call("DELETE",path(ws)+"/members/"+creator,null,creator);
            assertEquals(409,removal.statusCode(),removal.body());
            assertEquals(before,jdbc.queryForList("select * from identity.workspace_member where workspace_id=? order by id",ws));
            assertEquals(roles,jdbc.queryForList("select * from identity.user_role_assignment where workspace_id=? order by id",ws));assertEquals(audits,ownerAudits());
            assertEquals(200,call("GET",path(ws),null,creator).statusCode());
        }
    }
    @Test void anUnambiguousThirdOwnerAllowsDepartureWithoutRepairingTheMalformedOwner() throws Exception {
        String ws=create();assertEquals(200,add(ws,member,"OWNER",creator).statusCode());assertEquals(200,add(ws,outsider,"OWNER",creator).statusCode());
        jdbc.update("insert into identity.workspace_member(id,workspace_id,user_id,role,status,joined_at,updated_at) values (?,?,?,'OWNER','ACTIVE',now(),now())","duplicate-"+UUID.randomUUID(),ws,member);
        var malformed=jdbc.queryForList("select * from identity.workspace_member where workspace_id=? and user_id=? order by id",ws,member);
        assertNotEquals(200,call("GET",path(ws),null,member).statusCode());
        assertEquals(200,call("GET",path(ws),null,outsider).statusCode());
        assertEquals(204,call("DELETE",path(ws)+"/members/"+creator,null,creator).statusCode());
        assertEquals(403,call("GET",path(ws),null,creator).statusCode());
        assertEquals(200,call("GET",path(ws),null,outsider).statusCode());
        assertEquals(409,call("DELETE",path(ws)+"/members/"+outsider,null,outsider).statusCode());
        assertEquals(malformed,jdbc.queryForList("select * from identity.workspace_member where workspace_id=? and user_id=? order by id",ws,member));
        assertEquals(200,call("GET","/api/workspaces/"+ws+"/entitlements/grants",null,outsider).statusCode());
    }
    @Test void healthyTwoOwnersResolveIndependentlyOfRowsInOtherWorkspaces() throws Exception {
        String ws=create(),other=create();assertEquals(200,add(ws,member,"OWNER",creator).statusCode());
        assertEquals(200,add(other,member,"VIEWER",creator).statusCode());
        assertEquals(200,call("GET",path(ws),null,creator).statusCode());assertEquals(200,call("GET",path(ws),null,member).statusCode());
        assertEquals(204,call("DELETE",path(ws)+"/members/"+creator,null,creator).statusCode());
        assertEquals(200,call("GET",path(ws),null,member).statusCode());
        assertEquals(200,call("GET","/api/workspaces/"+ws+"/entitlements/grants",null,member).statusCode());
        assertEquals(409,call("DELETE",path(ws)+"/members/"+member,null,member).statusCode());
        assertEquals(1,count("select count(*) from identity.workspace_member where workspace_id=? and user_id=? and status='ACTIVE'",other,member));
    }
    private void addOwnerRoleAssignment(String ws) {
        String role="ir2-"+UUID.randomUUID();
        jdbc.update("insert into identity.role(id,role_key,name,scope,created_at) values (?,?,?,'WORKSPACE',now())",role,role,"Owner role regression");
        jdbc.update("insert into identity.user_role_assignment(id,tenant_id,workspace_id,user_id,role_id,created_at) values (?,?,?,?,?,now())","ir2-"+UUID.randomUUID(),tenant,ws,creator,role);
    }
}
