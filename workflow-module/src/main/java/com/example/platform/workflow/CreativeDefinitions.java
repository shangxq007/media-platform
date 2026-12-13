package com.example.platform.workflow;

import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinitionId;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinitionVersion;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Project-scoped reads for an authorized creative catalog. Never substitute the latest version. */
@Service
public final class CreativeDefinitions {
    private final UserWorkflowDefinitionService definitions;

    public CreativeDefinitions(UserWorkflowDefinitionService definitions) {
        this.definitions = definitions;
    }

    public Optional<UserWorkflowDefinition> find(String tenant, String project, String id, int version) {
        var identity = UserWorkflowDefinitionId.of(id);
        var pin = UserWorkflowDefinitionVersion.of(version);
        try {
            var exact = definitions.getVersion(tenant, identity, pin);
            return project.equals(exact.projectId()) ? Optional.of(exact) : Optional.empty();
        } catch (UserWorkflowDefinition.UserWorkflowException error) {
            if (error.errorCode() == UserWorkflowDefinition.UserWorkflowErrorCode.Code.VERSION_NOT_FOUND)
                return Optional.empty();
            throw error;
        }
    }

    public List<UserWorkflowDefinition> list(String tenant, String project) {
        return definitions.list(tenant, project).stream()
                .filter(d -> project.equals(d.projectId()))
                .toList();
    }
}
