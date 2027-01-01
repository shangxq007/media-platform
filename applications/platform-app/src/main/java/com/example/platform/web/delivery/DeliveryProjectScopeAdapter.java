package com.example.platform.web.delivery;

import com.example.platform.delivery.app.DeliveryProjectScopePort;
import com.example.platform.identity.api.project.ProjectOwnership;
import org.springframework.stereotype.Component;

@Component
public final class DeliveryProjectScopeAdapter implements DeliveryProjectScopePort {
    private final ProjectOwnership projects;

    public DeliveryProjectScopeAdapter(ProjectOwnership projects) { this.projects = projects; }

    @Override
    public boolean belongsToTenant(String tenantId, String projectId) {
        return projects.belongsToTenant(tenantId, projectId);
    }
}
