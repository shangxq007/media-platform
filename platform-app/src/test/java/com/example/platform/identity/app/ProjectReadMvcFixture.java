package com.example.platform.identity.app;

import com.example.platform.auditcontract.api.AdminAuditPublisher;
import com.example.platform.identity.api.TenantProjectController;
import org.springframework.context.support.GenericApplicationContext;

/** Assemble the Identity MVC read surface within its owning module for integration tests. */
public final class ProjectReadMvcFixture {
    private ProjectReadMvcFixture() {}

    public static void register(GenericApplicationContext context, TenantProjectService projects,
                                AdminAuditPublisher publisher) {
        context.registerBean(TenantProjectController.class, () -> new TenantProjectController(projects, publisher));
    }
}
