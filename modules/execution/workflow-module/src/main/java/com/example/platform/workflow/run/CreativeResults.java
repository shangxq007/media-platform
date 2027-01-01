package com.example.platform.workflow.run;

import com.example.platform.workflow.plan.*;
import com.example.platform.workflow.temporal.PlanWalkActivities;
import com.fasterxml.jackson.databind.JsonNode;
import io.temporal.activity.Activity;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.example.platform.workflow.run.RunJson.*;

/** Pure project snapshots only. No account delegation, timeline commands, asset fetches or network. */
public class CreativeResults extends WorkflowRunProjections implements PlanWalkActivities {
    private final WorkflowPlanCodec codec = new WorkflowPlanCodec();
    public CreativeResults(WorkflowRunStore store) { super(store); }

    public record Result(String action, JsonNode value, String decision, String digest, String reusedFrom, int attempt) {
        public boolean intact() { return digest.equals(RunJson.digest(write(List.of(action,value)))); }
    }

    public static String step(WorkflowPlan p, String node) {
        if (node.equals(p.rootNodeId())) return WorkflowStepIdentity.root(node);
        var parent = p.edges().stream().filter(e -> e.childId().equals(node)).findFirst().orElseThrow();
        return WorkflowStepIdentity.child(step(p, parent.parentId()),node);
    }

    private WorkflowPlan checked(WorkflowRunStore.Run run) {
        var plan = codec.decode(run.planJson());
        if (run.cancelRequested() || WorkflowRunStore.terminal(run) || !CreativePlan.matches(plan)
                || !run.workflowPlanDigest().equals(codec.digest(plan)))
            throw new IllegalArgumentException("Inactive or mismatched creative run");
        return plan;
    }

    @Override @Transactional
    public void waiting(String runId, String stepId, String kind, long deadline) {
        var plan = checked(store.lock(runId));
        var wait = plan.nodes().stream().filter(n -> n.waitSpec()!=null).findFirst().orElseThrow();
        if (!step(plan,wait.id()).equals(stepId) || !wait.waitSpec().kind().name().equals(kind))
            throw new IllegalArgumentException("Wrong approval step");
        store.waiting(runId,stepId,kind,deadline);
    }

    @Override @Transactional
    public String invoke(String runId, String stepId, String planJson, String nodeId, Map<String,String> bindings) {
        var run = store.lock(runId);
        var plan = checked(run);
        var node = plan.nodes().stream().filter(n -> n.id().equals(nodeId)).findFirst().orElseThrow();
        if (!CreativePlan.leaf(node.kind()) || !step(plan,nodeId).equals(stepId)
                || !run.planJson().equals(planJson) || !node.bindings().keySet().equals(bindings.keySet()))
            throw new IllegalArgumentException("Unrecognized creative action");
        var rows = store.steps(runId);
        var accepted = rows.stream().filter(r -> stepId.equals(r.get("step_id")) && "COMPLETED".equals(r.get("status"))).findFirst();
        if (accepted.isPresent()) return (String)accepted.get().get("result_json");
        if (store.paused(runId)) return "PAUSED";
        var inputs = read(run.inputsJson(), JsonNode.class);
        var fields = new HashMap<String,JsonNode>();
        node.bindings().forEach((name,ref) -> {
            if (ref.source()==WorkflowPlan.Source.INPUT) {
                var raw = inputs.required(ref.key()).textValue();
                if (!raw.equals(bindings.get(name))) throw new IllegalArgumentException("Input mismatch");
                fields.put(name,read(raw,JsonNode.class));
            } else {
                var original = rows.stream().filter(r -> step(plan,ref.key()).equals(r.get("step_id"))
                        && "COMPLETED".equals(r.get("status"))).findFirst().orElseThrow();
                if (!bindings.get(name).equals(original.get("result_json"))) throw new IllegalArgumentException("Result mismatch");
                var result = read(bindings.get(name),Result.class);
                if (!result.intact()) throw new IllegalArgumentException("Corrupt result");
                fields.put(name,result.value());
            }
        });
        var reuse = read(inputs.required("reuse").textValue(),JsonNode.class).path(nodeId);
        String action = node.kind().name();
        JsonNode value;
        String origin = null;
        switch (node.kind()) {
            case READ_MARK, READ_TARGET -> {
                var input = fields.values().iterator().next();
                if (reuse.isMissingNode()) {
                    value = input;
                } else {
                    origin = reuse.required("run").asText();
                    value = reuse.required("value");
                    if (!input.equals(value) || !digest(write(List.of(action,value))).equals(reuse.required("digest").asText()))
                        throw new IllegalArgumentException("Stale origin");
                }
            }
            case RETURN_MARK -> {
                value = fields.get(CreativePorts.composed(plan) ? "evidence" : "mark");
                if (!CreativePorts.composed(plan) && !"EXCLUDE".equals(value.path("decision").asText())) throw new IllegalArgumentException("Wrong branch");
            }
            case PREPARE_PROPOSAL -> {
                boolean selection = CreativePorts.composed(plan);
                if ((!selection && !"INTEREST".equals(fields.get("mark").path("decision").asText()))
                        || rows.stream().noneMatch(r -> "APPROVAL".equals(r.get("wait_kind"))
                        && "COMPLETED".equals(r.get("status")) && Boolean.TRUE.equals(r.get("approved"))
                        && r.get("release_id")!=null))
                    throw new IllegalArgumentException("Recorded approval required");
                var draft = fields.get("target").required("body").deepCopy();
                ((com.fasterxml.jackson.databind.node.ObjectNode)draft).put("title",fields.get("title").textValue());
                value = read(write(Map.of("draft",draft,"evidence",selection ? fields.get("target").required("choice") : fields.get("mark"),
                        "dependencies",fields.get("target"))),JsonNode.class);
            }
            default -> throw new IllegalArgumentException("Action unavailable");
        }
        var result = new Result(action,value,value.path("decision").textValue(),digest(write(List.of(action,value))),
                origin,Activity.getExecutionContext().getInfo().getAttempt());
        var output = write(result);
        store.completed(runId,stepId,output);
        return output;
    }
}
