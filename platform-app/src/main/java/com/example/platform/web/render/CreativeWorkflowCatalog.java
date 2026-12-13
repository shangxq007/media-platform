package com.example.platform.web.render;

import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.api.dto.UserWorkflowDefinitionDto;
import com.example.platform.workflow.definition.domain.*;
import com.example.platform.workflow.authorization.AuthorizationActions;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.*;
import com.example.platform.workflow.plan.*;
import com.example.platform.workflow.run.*;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
public class CreativeWorkflowCatalog {
    private final UserWorkflowDefinitionService definitions;
    private final AuthorizationDecisionPort permissions;
    private final TimelineProjectAuthorizationService access;
    private final WorkflowRunService runs;
    private final WorkflowRunStore store;
    private final SourceInterest marks;
    private final ProjectCreativeVersions versions;
    private final CreativeRecipeLibrary recipes;

    public CreativeWorkflowCatalog(UserWorkflowDefinitionService definitions, AuthorizationDecisionPort permissions,
            TimelineProjectAuthorizationService access, WorkflowRunService runs, WorkflowRunStore store,
            SourceInterest marks, CreativeRecipeLibrary recipes, ProjectCreativeVersions versions) {
        this.versions = versions;
        this.marks=marks;
        this.recipes=recipes;
        this.definitions = definitions;
        this.permissions = permissions;
        this.access = access;
        this.runs = runs;
        this.store = store;
    }

    CanonicalActor authorize(String tenant, String project, String id, AuthorizationActions action) {
        var actor = access.requireRead(tenant, project);
        permissions.requireAuthorized(new AuthorizationRequest(actor, action.action(),
                new AuthorizableResourceRef(AuthorizationResourceType.WORKFLOW_DEFINITION, id, tenant, project, null),
                new AuthorizationContext("web")));
        return actor;
    }

    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow unavailable in this project");
    }

    UserWorkflowDefinition definition(String tenant, String project, String id, int version) {
        authorize(tenant, project, id, AuthorizationActions.WORKFLOW_DEFINITION_READ);
        var identity = UserWorkflowDefinitionId.of(id);
        var pin = UserWorkflowDefinitionVersion.of(version);
        UserWorkflowDefinition d;
        try {
            d = definitions.getVersion(tenant, identity, pin);
        } catch (UserWorkflowDefinition.UserWorkflowException missing) {
            // Exact lookup reports VERSION_NOT_FOUND. Keep missing and out-of-project
            // versions indistinguishable, without exposing the stored identifier.
            throw unavailable();
        }
        if (!project.equals(d.projectId())) throw unavailable();
        return d;
    }

    public record Snapshot(UserWorkflowDefinitionDto definition, String planDigest, boolean editableProfile) {
        com.example.platform.workflow.CreativeProfile.Definition ports() { return definition; }
    }

    public Snapshot read(String tenant, String project, String id, int version) {
        var d = definition(tenant, project, id, version);
        var dto = UserWorkflowDefinitionDto.from(d);
        if (d.schemaVersion() != 2) return new Snapshot(dto, null, false);
        var plan = new WorkflowPlanCompiler().compile(d);
        return new Snapshot(dto, new WorkflowPlanCodec().digest(plan), CreativePlan.matches(plan));
    }

    void requireDefinitionRead(String tenant, String project) {
        authorize(tenant, project, null, AuthorizationActions.WORKFLOW_DEFINITION_READ);
    }

    public List<UserWorkflowDefinitionDto> list(String tenant, String project) {
        requireDefinitionRead(tenant, project);
        return definitions.list(tenant, project).stream().filter(d -> project.equals(d.projectId()))
                .map(UserWorkflowDefinitionDto::from).toList();
    }

    public record Handoff(WorkflowRunService.View run, boolean cancelRequested, String definitionId,
                          int version, String requestDigest, List<String> pending) {}

    public Handoff status(String tenant, String project, String runId) {
        access.requireRead(tenant, project);
        var run = store.find(tenant, runId).filter(r -> project.equals(r.projectId())).orElseThrow(CreativeWorkflowCatalog::unavailable);
        var view = runs.getCreative(tenant, runId);
        var definitionId = run.definitionId();
        authorize(tenant, project, definitionId, AuthorizationActions.WORKFLOW_DEFINITION_READ);
        if (!CreativePlan.matches(new WorkflowPlanCodec().decode(run.planJson()))) throw unavailable();
        var intent=RunJson.read(WorkflowEvidence.input(run,"intent").toString(),CreativeProcess.Intent.class);
        if (intent.composed()) {
            intent.sources().values().forEach(pin -> marks.read(tenant,project,pin));
            var source = WorkflowEvidence.input(run,"target").path("choice").path("sourceMark");
            if (source.isObject()) marks.read(tenant,project,ProjectCreativeVersions.pin(source));
        } else marks.read(tenant,project,intent.mark());
        var target = WorkflowEvidence.input(run,"target");
        if (target.has("instance")) {
            if (!target.required("instance").isTextual()) throw unavailable();
            var instance = UUID.fromString(target.get("instance").textValue());
            var key = ProjectCreativeVersions.Kind.WORKFLOW_INSTANCE;
            var installed = versions.versions(tenant,project,key,instance).stream()
                    .map(e -> versions.read(tenant,project,key,e.pin(),WorkflowPackages.Instance.class))
                    .filter(x -> x.definitionId().equals(definitionId)).findFirst().orElseThrow(CreativeWorkflowCatalog::unavailable);
            var pin = ProjectCreativeVersions.pin(target.required("template"));
            if (!pin.equals(installed.file().pin())) throw unavailable();
            var manifest = versions.read(tenant, installed.sourceProject(), ProjectCreativeVersions.Kind.WORKFLOW_TEMPLATE,
                    pin, WorkflowPackages.Manifest.class);
            if (!manifest.equals(installed.file().manifest())) throw unavailable();
            var dependency = manifest.contract().dependencies().getFirst();
            definition(tenant,installed.sourceProject(),dependency.identity(),dependency.version());
        }
        var recipe=intent.recipe();
        if (recipe!=null && recipes.list(tenant,project).stream().noneMatch(r->r.recipeId().equals(recipe.recipeId())
                && r.version()==recipe.version() && r.contentDigest().equals(recipe.contentDigest()))) throw unavailable();
        var pending = view.steps().stream().filter(s -> "WAITING".equals(s.get("status"))
                && "APPROVAL".equals(s.get("wait_kind")) && s.get("release_id") == null)
                .map(s -> s.get("step_id").toString()).toList();
        return new Handoff(view, run.cancelRequested(), definitionId, run.definitionVersion(), run.requestDigest(), pending);
    }
}
