package com.example.platform.workflow.run;

import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.*;
import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.shared.authorization.*;
import com.example.platform.workflow.authorization.AuthorizationActions;
import com.example.platform.workflow.plan.WorkflowPlanCodec;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class WorkflowRunService {
    private final WorkflowRunStore store;
    private final WorkflowAdmission admission;
    private final CanonicalActorResolver actors;
    private final ProjectScopeQueries scopes;
    private final AuthorizationDecisionPort authorization;
    private final OutboxEventService outbox;
    private final WorkflowPlanCodec codec = new WorkflowPlanCodec();

    public WorkflowRunService(
            WorkflowRunStore store,
            WorkflowAdmission admission,
            CanonicalActorResolver actors,
            ProjectScopeQueries scopes,
            AuthorizationDecisionPort authorization,
            OutboxEventService outbox) {
        this.store = store;
        this.admission = admission;
        this.actors = actors;
        this.scopes = scopes;
        this.authorization = authorization;
        this.outbox = outbox;
    }

    public record Start(
            String definitionId,
            int definitionVersion,
            String projectId,
            String idempotencyKey,
            String inputsJson) {
        public Start {
            if (definitionId == null
                    || definitionId.isBlank()
                    || definitionVersion < 1
                    || projectId == null
                    || projectId.isBlank()
                    || inputsJson == null)
                throw new IllegalArgumentException("Exact definition, Project and inputs required");
        }
    }

    public record View(
            String id,
            String tenantId,
            String workspaceId,
            String projectId,
            String status,
            String workflowPlanDigest,
            String failureCode,
            List<Map<String, Object>> steps) {}

    @Transactional
    public View start(String tenant, Start command) {
        return acknowledgement(admit(tenant, command, false, false));
    }

    /** Internal adapter only. Inputs are snapshots assembled from project owners. */
    @Transactional
    public View startCreative(String tenant, Start command) {
        return acknowledgement(admit(tenant, command, false, true));
    }

    @Transactional
    public String startShotProduction(String tenant, String project, String key, String pinnedInputs) {
        return admit(tenant, new Start(com.example.platform.workflow.plan.ShotProductionPlan.DEFINITION,
                1, project, key, pinnedInputs), true, false).id();
    }

    private WorkflowRunStore.Run admit(String tenant, Start command, boolean shotProduction, boolean creative) {
        if (!shotProduction && com.example.platform.workflow.plan.ShotProductionPlan.DEFINITION.equals(command.definitionId()))
            throw new IllegalArgumentException("Use the project shot-delivery admission");
        if (command.idempotencyKey() == null
                || command.idempotencyKey().isBlank()
                || command.idempotencyKey().length() > 128)
            throw new IllegalArgumentException("Bounded idempotency key required");
        var actor = actor(tenant);
        var scope =
                authorize(
                        actor,
                        tenant,
                        command.projectId(),
                        null,
                        AuthorizationActions.WORKFLOW_EXECUTION_START);
        var inputs = RunJson.inputs(command.inputsJson());
        String requestDigest =
                RunJson.digest(
                        RunJson.write(
                                List.of(
                                        command.definitionId(),
                                        command.definitionVersion(),
                                        scope,
                                        actor.actorId(),
                                        actor.actorType(),
                                        Objects.toString(actor.accountId(), ""),
                                        inputs)));
        var existing = store.request(tenant, command.idempotencyKey());
        if (existing.isPresent()) {
            if (!existing.get().requestDigest().equals(requestDigest))
                throw new IllegalArgumentException("Conflicting idempotency key");
            return existing.get();
        }
        com.example.platform.workflow.plan.WorkflowPlan plan;
        if (shotProduction) {
            plan = com.example.platform.workflow.plan.ShotProductionPlan.forProject(tenant, scope.projectId());
        } else {
            var definition = admission.published(tenant, command.definitionId(), command.definitionVersion());
            if (!scope.projectId().equals(definition.projectId()))
                throw new IllegalArgumentException("Definition Project mismatch");
            plan = admission.resolve(definition);
        }
        if (com.example.platform.workflow.plan.CreativePlan.matches(plan) != creative)
            throw new IllegalArgumentException("Use the matching project admission");
        com.example.platform.workflow.plan.CreativePlan.requireHumanEditing(plan);
        var bindings = admission.preflight(plan, actor, inputs);
        String id = UUID.randomUUID().toString();
        var run =
                new WorkflowRunStore.Run(
                        id,
                        tenant,
                        scope.workspaceId(),
                        scope.projectId(),
                        command.idempotencyKey(),
                        requestDigest,
                        RunJson.write(actor),
                        plan.definitionId(),
                        plan.definitionVersion(),
                        codec.digest(plan),
                        codec.encode(plan),
                        RunJson.write(inputs),
                        RunJson.write(bindings),
                        "ACCEPTED",
                        false,
                        null);
        store.insert(run);
        outbox.append(
                RunEvents.START.append(
                        tenant,
                        new RunEvents.Start(tenant, id, run.workflowPlanDigest()),
                        "workflow-start:" + id));
        return run;
    }

    @Transactional
    public Optional<View> recover(String tenant, String project, String key, String intent) {
        var actor = actor(tenant);
        authorize(actor, tenant, project, null, AuthorizationActions.WORKFLOW_EXECUTION_START);
        return store.request(tenant, key).map(run -> {
            var accepted = RunJson.read(run.actorJson(), CanonicalActor.class);
            if (!project.equals(run.projectId()) || !actor.actorId().equals(accepted.actorId())
                    || !Objects.equals(actor.accountId(), accepted.accountId()) || actor.actorType() != accepted.actorType()
                    || !com.example.platform.workflow.plan.CreativePlan.matches(codec.decode(run.planJson()))
                    || !intent.equals(RunJson.read(run.inputsJson(), com.fasterxml.jackson.databind.JsonNode.class).path("intent").textValue()))
                throw new IllegalArgumentException("Conflicting idempotency key");
            return acknowledgement(run);
        });
    }

    public List<String> recentCreative(String tenant, String project) {
        authorize(actor(tenant), tenant, project, null, AuthorizationActions.WORKFLOW_EXECUTION_READ);
        return store.recentCreative(tenant, project);
    }

    @Transactional
    public View pause(String tenant, String project, String id, boolean paused) {
        var actor = actor(tenant);
        authorize(actor, tenant, project, id, paused ? AuthorizationActions.WORKFLOW_EXECUTION_CANCEL
                : AuthorizationActions.WORKFLOW_EXECUTION_START);
        var run = require(tenant, id);
        if (!run.projectId().equals(project) || !com.example.platform.workflow.plan.CreativePlan.matches(codec.decode(run.planJson())))
            throw new IllegalArgumentException("Creative run required");
        run = store.lock(id);
        if (WorkflowRunStore.terminal(run) || run.cancelRequested()) throw new IllegalArgumentException("Run terminal/cancelling");
        store.setPaused(id, paused, RunJson.write(actor));
        return acknowledgement(run);
    }

    public record ShotDelivery(String id, String status, String input, String output) {}

    public List<ShotDelivery> shotDeliveries(String tenant, String project, String runId) {
        authorize(actor(tenant), tenant, project, runId, AuthorizationActions.WORKFLOW_EXECUTION_READ);
        return store.shotRuns(tenant, project, runId).stream()
                .map(row -> new ShotDelivery(row.id(), row.status(),
                        RunJson.read(row.input(), com.fasterxml.jackson.databind.JsonNode.class).required("shot").textValue(),
                        row.output())).toList();
    }

    public View get(String tenant, String id) {
        var run = require(tenant, id);
        authorize(actor(tenant),tenant,run.projectId(),id,AuthorizationActions.WORKFLOW_EXECUTION_READ);
        return com.example.platform.workflow.plan.CreativePlan.matches(codec.decode(run.planJson()))
                ? acknowledgement(run) : view(run);
    }

    Optional<WorkflowRunStore.Run> creativeRun(String tenant, String project, String id) {
        return store.find(tenant, id).filter(run -> project.equals(run.projectId())).flatMap(run -> {
            authorize(actor(tenant),tenant,project,id,AuthorizationActions.WORKFLOW_EXECUTION_READ);
            return com.example.platform.workflow.plan.CreativePlan.matches(codec.decode(run.planJson()))
                    ? Optional.of(run) : Optional.empty();
        });
    }

    @Transactional
    public View cancel(String tenant, String id) {
        var run = require(tenant, id);
        var actor = actor(tenant);
        authorize(
                actor, tenant, run.projectId(), id, AuthorizationActions.WORKFLOW_EXECUTION_CANCEL);
        run = store.lock(id);
        if (!WorkflowRunStore.terminal(run) && !run.cancelRequested()) {
            store.requestCancel(id, RunJson.write(actor));
            outbox.append(
                    RunEvents.CONTROL.append(
                            tenant,
                            new RunEvents.Control(tenant, id, null, "cancel", false, true),
                            "workflow-cancel:" + id));
        }
        return acknowledgement(store.require(id));
    }

    @Transactional
    public View release(
            String tenant, String id, String stepId, String releaseId, boolean approved) {
        return releaseChecked(tenant, id, stepId, releaseId, approved, null, null);
    }

    /**
     * The application revalidates local creative inputs in this transaction, after the
     * workflow has distinguished a new approval from a historical receipt.
     */
    @FunctionalInterface
    public interface CreativeReview {
        void check(boolean firstApproval);
    }

    @Transactional
    public View releaseChecked(String tenant, String id, String stepId, String releaseId,
            boolean approved, String expectedWorkflowPlanDigest, CreativeReview review) {
        if (releaseId == null || releaseId.isBlank() || releaseId.length() > 128)
            throw new IllegalArgumentException("Release identity required");
        var run = require(tenant, id);
        var actor = actor(tenant);
        authorize(
                actor,
                tenant,
                run.projectId(),
                id,
                AuthorizationActions.WORKFLOW_EXECUTION_APPROVE);
        run = store.lock(id);
        boolean creative = com.example.platform.workflow.plan.CreativePlan.matches(codec.decode(run.planJson()));
        boolean closed = WorkflowRunStore.terminal(run) || run.cancelRequested();
        if (creative && (review == null || !run.workflowPlanDigest().equals(expectedWorkflowPlanDigest)))
            throw new IllegalArgumentException("Review the exact creative plan first");
        if ("@pause".equals(stepId)) throw new IllegalArgumentException("Resume before releasing");
        var rows = store.lockWait(id, stepId);
        if (rows.size() != 1) throw new IllegalArgumentException("Wait not found");
        var row = rows.getFirst();
        boolean receipt = creative && row.get("release_id") != null && "APPROVAL".equals(row.get("wait_kind"));
        if (!receipt) {
            if (closed) throw new IllegalArgumentException("Run terminal/cancelling");
            if (creative && store.paused(id)) throw new IllegalArgumentException("Resume before releasing");
            if (!"WAITING".equals(row.get("status")) || "TIMER".equals(row.get("wait_kind")))
                throw new IllegalArgumentException("Not a releasable wait");
        }
        if (creative) {
            review.check(approved && !receipt);
            // A permission may have been withdrawn while the run or inputs were locked.
            authorize(actor, tenant, run.projectId(), id, AuthorizationActions.WORKFLOW_EXECUTION_APPROVE);
        }
        if (row.get("release_id") != null) {
            var acceptedActor =
                    RunJson.read((String) row.get("released_by_json"), CanonicalActor.class);
            if (!actor.actorId().equals(acceptedActor.actorId())
                    || actor.actorType() != acceptedActor.actorType()
                    || !Objects.equals(actor.accountId(), acceptedActor.accountId()))
                throw new IllegalArgumentException("Release identity belongs to another actor");
            if (!releaseId.equals(row.get("release_id"))
                    || !Objects.equals(approved, row.get("approved")))
                throw new IllegalArgumentException("Conflicting wait release");
            return acknowledgement(run);
        }
        // Deadline uses database time at the command boundary, not a mutable browser clock.
        int changed = store.release(id, stepId, releaseId, approved, RunJson.write(actor));
        if (changed != 1) throw new IllegalArgumentException("Wait deadline expired");
        outbox.append(
                RunEvents.CONTROL.append(
                        tenant,
                        new RunEvents.Control(tenant, id, stepId, releaseId, approved, false),
                        "workflow-release:" + id + ":" + RunJson.digest(stepId)));
        return acknowledgement(run);
    }

    public record Decision(String releaseId, boolean approved, String actorId) {}

    @Transactional
    public Decision decision(String tenant, String project, String id, String stepId) {
        var run = require(tenant, id);
        var actor = actor(tenant);
        authorize(actor, tenant, project, id, AuthorizationActions.WORKFLOW_EXECUTION_APPROVE);
        if (!project.equals(run.projectId())
                || !com.example.platform.workflow.plan.CreativePlan.matches(codec.decode(run.planJson())))
            throw new IllegalArgumentException("Decision unavailable");
        var rows = store.lockWait(id, stepId);
        if (rows.size() != 1 || rows.getFirst().get("release_id") == null
                || !"APPROVAL".equals(rows.getFirst().get("wait_kind")))
            throw new IllegalArgumentException("Decision unavailable");
        var row = rows.getFirst();
        var author = RunJson.read((String) row.get("released_by_json"), CanonicalActor.class);
        if (!actor.actorId().equals(author.actorId()) || actor.actorType() != author.actorType()
                || !Objects.equals(actor.accountId(), author.accountId()))
            throw new IllegalArgumentException("Decision unavailable");
        return new Decision((String) row.get("release_id"),
                Boolean.TRUE.equals(row.get("approved")), actor.actorId());
    }

    private WorkflowRunStore.Run require(String tenant, String id) {
        return store.find(tenant, id)
                .orElseThrow(() -> new IllegalArgumentException("Run not found"));
    }

    private CanonicalActor actor(String tenant) {
        var actor =
                actors.resolveCurrentActor()
                        .orElseThrow(
                                () ->
                                        new org.springframework.web.server.ResponseStatusException(
                                                org.springframework.http.HttpStatus.UNAUTHORIZED));
        if (!tenant.equals(actor.tenantId())
                || actor.actorType() == ActorType.USER
                        && (actor.accountId() == null || actor.accountId().isBlank()))
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN);
        return actor;
    }

    private ProjectScope authorize(
            CanonicalActor actor,
            String tenant,
            String project,
            String run,
            AuthorizationActions action) {
        var scope = scopes.resolveForAcceptance(tenant, project);
        authorization.requireAuthorized(
                new AuthorizationRequest(
                        actor,
                        action.action(),
                        new AuthorizableResourceRef(
                                AuthorizationResourceType.WORKFLOW_EXECUTION,
                                run,
                                tenant,
                                project,
                                null),
                        new AuthorizationContext("workflow", scope.workspaceId(), Map.of())));
        return scope;
    }

    private View acknowledgement(WorkflowRunStore.Run run) {
        return new View(run.id(), run.tenantId(), run.workspaceId(), run.projectId(), run.status(),
                run.workflowPlanDigest(), null, List.of());
    }

    View view(WorkflowRunStore.Run run) {
        return new View(
                run.id(),
                run.tenantId(),
                run.workspaceId(),
                run.projectId(),
                run.status(),
                run.workflowPlanDigest(),
                run.failureCode(),
                store.steps(run.id()));
    }
}
