package com.example.platform.workflow;

import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinitionId;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinitionVersion;
import com.example.platform.workflow.definition.domain.UserWorkflowTriggerBinding;
import com.example.platform.workflow.definition.api.dto.UserWorkflowDefinitionDto;
import com.example.platform.workflow.plan.CreativePlan;
import com.example.platform.workflow.plan.WorkflowPlanCompiler;
import com.example.platform.workflow.plan.WorkflowPlanCodec;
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

    private Optional<UserWorkflowDefinition> find(String tenant, String project, String id, int version) {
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

    public record Inspection(UserWorkflowDefinitionDto definition, String planDigest, boolean editableProfile) {}

    public Optional<Inspection> inspect(String tenant, String project, String id, int version) {
        return find(tenant, project, id, version).map(definition -> {
            var dto = UserWorkflowDefinitionDto.from(definition);
            if (definition.schemaVersion() != 2) return new Inspection(dto, null, false);
            var plan = new WorkflowPlanCompiler().compile(definition);
            return new Inspection(dto, new WorkflowPlanCodec().digest(plan), CreativePlan.matches(plan));
        });
    }

    public Optional<UserWorkflowDefinitionDto> lookup(String tenant, String project, String id, int version) {
        return find(tenant, project, id, version).map(UserWorkflowDefinitionDto::from);
    }

    public UserWorkflowDefinitionDto copyPublished(String tenant, String project, String sourceProject, String id,
            int version, int templateVersion, String actor) {
        var d = find(tenant, sourceProject, id, version).orElseThrow();
        if (!"PUBLISHED".equals(d.status().name()) || d.schemaVersion() != 2)
            throw new IllegalArgumentException("A published schema 2 workflow is required");
        return UserWorkflowDefinitionDto.from(definitions.create(tenant, project, d.name() + " · " + templateVersion,
                "Private template instance", d.nodes(), d.edges(), d.parameters(),
                UserWorkflowTriggerBinding.manual(), 2, actor));
    }

    public List<UserWorkflowDefinitionDto> list(String tenant, String project) {
        return definitions.list(tenant, project).stream()
                .filter(d -> project.equals(d.projectId()))
                .map(UserWorkflowDefinitionDto::from).toList();
    }
}
