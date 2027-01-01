package com.example.platform.identity.app;

import com.example.platform.entitlement.api.sharing.GrantDatabase;
import com.example.platform.identity.infrastructure.RoleRepository;
import com.example.platform.identity.infrastructure.WorkspaceGroupRepository;
import com.example.platform.identity.infrastructure.WorkspaceMemberRepository;
import com.example.platform.identity.infrastructure.WorkspaceRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Optional;

public record SharingAssembly(PermissionService permissions, RbacAuthorizationDecisionPort auth,
                              TenantProjectService query, WorkspaceService spaces) {
    public static SharingAssembly install(AnnotationConfigApplicationContext spring,
            org.jooq.DSLContext dsl, JdbcTemplate db, UserRepository users,
            com.example.platform.identity.api.authorization.CanonicalActorResolver actors,
            com.example.platform.auditcontract.api.AuditPort audit) {
        var permissions = new PermissionService(new RoleRepository(dsl));
        var projectStore = new ProjectRepository(dsl);
        var store = GrantDatabase.open(db, java.time.Clock.systemUTC());
        var members = new WorkspaceMemberRepository(dsl);
        var auth = new RbacAuthorizationDecisionPort(permissions, projectStore, new WorkspaceRepository(dsl),
                members, users, new SharingAuthorization(permissions, projectStore, members, users, store));
        var query = new TenantProjectService(new TenantRepository(dsl), projectStore, users, null, actors, auth, null);
        spring.registerBean(SharedResourceService.class,
                () -> new SharedResourceService(Optional.of(store), actors, users, query, auth, audit));
        var spaces = new WorkspaceService(new WorkspaceRepository(dsl), members,
                new WorkspaceGroupRepository(dsl), new RoleRepository(dsl), audit, actors, users);
        return new SharingAssembly(permissions, auth, query, spaces);
    }

    public static WorkspaceService rebuildWorkspace(org.springframework.context.ApplicationContext context) {
        return new WorkspaceService(context.getBean(com.example.platform.identity.infrastructure.WorkspaceRepository.class),
                    context.getBean(com.example.platform.identity.infrastructure.WorkspaceMemberRepository.class),context.getBean(com.example.platform.identity.infrastructure.WorkspaceGroupRepository.class),
                    context.getBean(com.example.platform.identity.infrastructure.RoleRepository.class),context.getBean(com.example.platform.auditcontract.api.AuditPort.class),
                    context.getBean(com.example.platform.identity.api.authorization.CanonicalActorResolver.class),context.getBean(com.example.platform.identity.app.UserRepository.class));
    }
}
