package com.example.platform.web.social;

import com.example.platform.identity.api.project.ProjectOwnership;
import com.example.platform.social.app.SocialProjectScopePort;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Platform composition adapter over the canonical Project authority. */
@Component
public final class SocialPublicationSourceScopeAdapter implements SocialProjectScopePort {

    private final ProjectOwnership projects;

    public SocialPublicationSourceScopeAdapter(ProjectOwnership projects) {
        this.projects = Objects.requireNonNull(projects, "projects");
    }

    @Override
    public boolean belongsToTenant(String tenantId, String projectId) {
        return projects.belongsToTenant(tenantId, projectId);
    }
}
