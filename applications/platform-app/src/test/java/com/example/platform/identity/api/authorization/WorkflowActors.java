package com.example.platform.identity.api.authorization;

import com.example.platform.identity.api.dto.*;
import com.example.platform.identity.api.workspace.*;
import com.example.platform.identity.app.*;
import com.example.platform.identity.domain.*;
import com.example.platform.identity.infrastructure.RoleRepository;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.TenantContext;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;

/** Real memberships and permissions for the workflow integration tests. */
public final class WorkflowActors {
    private final JdbcTemplate jdbc;
    private final ApplicationContext context;
    private String tenant, user, workspace, project, outsider;

    public WorkflowActors(JdbcTemplate jdbc, ApplicationContext context) {
        this.jdbc = jdbc;
        this.context = context;
    }

    public record Actors(String tenant, String user, String workspace, String project, String outsider) {}

    public Actors provision() {
        tenant = "wf-" + UUID.randomUUID();
        jdbc.update(
                "insert into identity.tenant(id,name,status,created_at) values (?,?,'ACTIVE',now())",
                tenant,
                "workflow test");
        user = member();
        outsider = member();
        as(
                user,
                () -> {
                    workspace =
                            context.getBean(WorkspaceService.class)
                                    .createWorkspace(
                                            tenant,
                                            new CreateWorkspaceRequest("workflow", null, null))
                                    .id();
                });
        var roles = context.getBean(RoleRepository.class);
        var permissionService = context.getBean(PermissionService.class);
        var role =
                context.getBean(RoleService.class)
                        .createRole(
                                "workflow-" + UUID.randomUUID(),
                                "Workflow test",
                                null,
                                com.example.platform.identity.domain.Role.RoleScope.WORKSPACE);
        for (String key :
                List.of(
                        "CREATE",
                        "READ",
                        "WRITE",
                        "workflow.execution.start",
                        "workflow.execution.read",
                        "workflow.execution.cancel",
                        "workflow.execution.approve",
                        "workflow-definition.edit",
                        "workflow-definition.read",
                        "workflow-definition.publish",
                        "workflow-definition.archive")) {
            var permission =
                    roles.findAllPermissions().stream()
                            .filter(p -> p.permissionKey().equals(key))
                            .findFirst()
                            .orElseGet(
                                    () ->
                                            permissionService.createPermission(
                                                    key, key, null, "PROJECT"));
            roles.saveRolePermission(
                    new RolePermission(
                            UUID.randomUUID().toString(),
                            role.id(),
                            permission.id(),
                            Instant.now()));
        }
        String membership =
                jdbc.queryForObject(
                        "select id from identity.workspace_member where workspace_id=? and user_id=?",
                        String.class,
                        workspace,
                        user);
        as(
                user,
                () ->
                        context.getBean(WorkspaceService.class)
                                .assignRoleToMember(
                                        workspace,
                                        membership,
                                        new AssignRoleRequest(role.roleKey(), user)));
        as(
                user,
                () ->
                        project =
                                context.getBean(TenantProjectService.class)
                                        .createProject(
                                                tenant,
                                                new CreateProjectRequest(
                                                        "workflow", null, workspace))
                                        .id());
        return new Actors(tenant, user, workspace, project, outsider);
    }

    String member() {
        String id = "member-" + UUID.randomUUID();
        jdbc.update(
                "insert into identity.\"user\"(id,tenant_id,username,email,role,status,created_at) values"
                        + " (?,?,?,?,'MEMBER','ACTIVE',now())",
                id,
                tenant,
                id,
                id + "@test.invalid");
        var accounts = context.getBean(AccountMembershipService.class);
        var actor = CanonicalActor.system("system:identity-provisioning", tenant);
        var account = accounts.provisionVerifiedAccount(actor, "urn:media-platform:local-hmac", id);
        accounts.linkMembership(actor, account, tenant, id);
        return id;
    }

    public void as(String subject, Runnable action) {
        var request = new MockHttpServletRequest();
        request.setAttribute("auth.subject", subject);
        request.setAttribute("jwt.issuer", "urn:media-platform:local-hmac");
        request.setAttribute("jwt.tenantId", tenant);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        TenantContext.set(tenant);
        try {
            action.run();
        } finally {
            RequestContextHolder.resetRequestAttributes();
            TenantContext.clear();
        }
    }

    public record Author(String user, String workspace, String project) {}

    public static Author author(JdbcTemplate jdbcTemplate, ApplicationContext context) {
        String user="author-"+java.util.UUID.randomUUID();
        jdbcTemplate.update("insert into identity.tenant(id,name,status,created_at) values ('tenant-a','Workflow','ACTIVE',now()) on conflict do nothing");
        jdbcTemplate.update("insert into identity.\"user\"(id,tenant_id,username,email,role,status,created_at) values (?,'tenant-a',?,?,'MEMBER','ACTIVE',now())",user,user,user+"@test.invalid");
        var accounts=context.getBean(com.example.platform.identity.app.AccountMembershipService.class);
        var operator=com.example.platform.shared.authorization.CanonicalActor.system("system:identity-provisioning","tenant-a");
        var account=accounts.provisionVerifiedAccount(operator,"urn:media-platform:local-hmac",user);accounts.linkMembership(operator,account,"tenant-a",user);
        var roles=context.getBean(com.example.platform.identity.infrastructure.RoleRepository.class);
        var permissions=context.getBean(com.example.platform.identity.app.PermissionService.class);
        var role=context.getBean(com.example.platform.identity.app.RoleService.class).createRole(user,"Workflow author",null,com.example.platform.identity.domain.Role.RoleScope.GLOBAL);
        for(String key:java.util.List.of("workflow-definition.edit","workflow-definition.read","workflow-definition.publish","workflow-definition.archive")) {
            var permission=roles.findAllPermissions().stream().filter(p->p.permissionKey().equals(key)).findFirst().orElseGet(()->permissions.createPermission(key,key,null,"WORKFLOW_DEFINITION"));
            roles.saveRolePermission(new com.example.platform.identity.domain.RolePermission(java.util.UUID.randomUUID().toString(),role.id(),permission.id(),java.time.Instant.now()));
        }
        roles.saveUserRoleAssignment(new com.example.platform.identity.domain.UserRoleAssignment(java.util.UUID.randomUUID().toString(),"tenant-a",null,user,role.id(),user,java.time.Instant.now()));
        String workspaceId="ws-"+java.util.UUID.randomUUID();
        String projectId="proj-"+java.util.UUID.randomUUID();
        jdbcTemplate.update("insert into identity.workspace(id,tenant_id,name,plan_tier,status,created_at,updated_at) values (?,?,?,'FREE','ACTIVE',now(),now())",workspaceId,"tenant-a","wf-ws");
        jdbcTemplate.update("insert into identity.workspace_member(id,workspace_id,user_id,role,status,joined_at,updated_at) values (?,?,?,'MEMBER','ACTIVE',now(),now())","wm-"+java.util.UUID.randomUUID(),workspaceId,user);
        jdbcTemplate.update("insert into identity.project(id,tenant_id,name,status,created_at,workspace_id) values (?,?,?,'ACTIVE',now(),?)",projectId,"tenant-a","wf-project",workspaceId);
        roles.saveUserRoleAssignment(new com.example.platform.identity.domain.UserRoleAssignment(java.util.UUID.randomUUID().toString(),"tenant-a",workspaceId,user,role.id(),user,java.time.Instant.now()));
        return new Author(user, workspaceId, projectId);
    }
}
