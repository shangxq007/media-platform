package com.example.platform.identity.api.authorization;

import com.example.platform.identity.api.WorkspaceController;
import com.example.platform.identity.api.dto.*;
import com.example.platform.identity.api.workspace.*;
import com.example.platform.identity.app.TenantProjectService;
import com.example.platform.identity.app.WorkspaceService;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** Synthetic project owners using actual membership, project and grant commands. */
public final class ProjectMembers {
    private ProjectMembers() {}

    public static String tenant(ApplicationContext context, String name) {
        return context.getBean(TenantProjectService.class).createTenant(new CreateTenantRequest(name)).id();
    }

    public static String project(ApplicationContext context, String tenant, String name, String workspace) {
        return context.getBean(TenantProjectService.class)
                .createProject(tenant, new CreateProjectRequest(name, null, workspace)).id();
    }

    public static void assign(WorkspaceService owner, String workspace, String membership, String role, String actor) {
        owner.assignRoleToMember(workspace, membership, new AssignRoleRequest(role, actor));
    }

    public static void requestGrant(ApplicationContext context, String workspace, String member, String actor) {
        context.getBean(WorkspaceController.class).createWorkspaceGrant(workspace,
                new WorkspaceController.CreateWorkspaceGrantRequest(member, "review.feature", 10, null,
                        null, "ir", UUID.randomUUID().toString(), "ir", "ir"), actor);
    }
}
