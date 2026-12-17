package com.example.platform.workflow.run;

import com.example.platform.workflow.CreativeProgress;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.example.platform.workflow.run.RunJson.*;

/** Scoped creative reads. Project, catalog and source access remain with the calling application. */
@Service
class CreativeProgressService implements CreativeProgress {
    private final WorkflowRunStore store;
    private final WorkflowRunService runs;

    CreativeProgressService(WorkflowRunStore store, WorkflowRunService runs) {
        this.store = store;
        this.runs = runs;
    }

    private static JsonNode field(JsonNode inputs, String name) {
        return read(inputs.required(name).textValue(), JsonNode.class);
    }

    private static Evidence evidence(JsonNode inputs) {
        return new Evidence(field(inputs,"intent"), field(inputs,"target"));
    }

    public Optional<Evidence> proposalSource(String tenant, String project, UUID proposal) {
        return store.proposalSource(tenant, project, proposal)
                .map(run -> evidence(read(run.inputsJson(), JsonNode.class)));
    }

    private Optional<Transfer> transfer(String id) {
        return store.receipt(id,"@proposal").stream().findFirst()
                .map(row -> read((String)row.get("result_json"), Transfer.class));
    }

    public Optional<Snapshot> inspect(String tenant, String project, String id) {
        return runs.creativeRun(tenant, project, id).map(progress -> {
            var view = runs.view(progress);
            var inputs = read(progress.inputsJson(), JsonNode.class);
            var pending = view.steps().stream().filter(step -> "WAITING".equals(step.get("status"))
                    && "APPROVAL".equals(step.get("wait_kind")) && step.get("release_id") == null)
                    .map(step -> step.get("step_id").toString()).toList();
            return new Snapshot(view, progress.cancelRequested(), progress.definitionId(), progress.definitionVersion(),
                    progress.requestDigest(), pending, evidence(inputs), field(inputs,"mark"), transfer(id).orElse(null));
        });
    }

    record RunId(String value) {
        RunId { if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing run"); }
    }
    record Attempt(int value) {
        Attempt { if (value < 1) throw new IllegalArgumentException("Invalid execution attempt"); }
    }
    record Output(RunId run, String step, Attempt attempt, CreativeResults.Result result) {
        Output {
            if (step.isBlank() || attempt.value() != result.attempt() || !result.intact())
                throw new IllegalArgumentException("Origin integrity failed");
        }
        Reusable reuse(RunId expected, String action) {
            if (!expected.equals(run) || !result.action().equals(action))
                throw new IllegalArgumentException("Wrong origin");
            return new Reusable(result.value(),result.digest());
        }
    }
    private static Output output(RunId run, java.util.Map<String,?> row) {
        var result = read((String)row.get("result_json"), CreativeResults.Result.class);
        return new Output(run,row.get("step_id").toString(),new Attempt(result.attempt()),result);
    }

    public Reusable reusable(com.example.platform.workflow.CreativeRuns.View view, String node, String action) {
        var row = view.steps().stream().filter(step -> step.get("step_id").toString().startsWith(node + ":")
                && "COMPLETED".equals(step.get("status"))).findFirst().orElseThrow();
        var owner = new RunId(view.id());
        return output(owner,row).reuse(owner,action);
    }

    /** The caller saves the manual draft inside the same row lock and transaction as the receipt. */
    @Transactional
    public Transfer handoff(String tenant, String project, String id, Function<Prepared,Transfer> save) {
        runs.creativeRun(tenant, project, id).orElseThrow();
        var locked = store.lock(id);
        if (!tenant.equals(locked.tenantId()) || !project.equals(locked.projectId())
                || !"SUCCEEDED".equals(locked.status()) || locked.cancelRequested())
            throw new IllegalArgumentException("Successful run required");
        return transfer(id).orElseGet(() -> {
            var result = store.steps(id).stream().filter(step -> step.get("result_json") != null)
                    .map(step -> output(new RunId(id),step).result())
                    .filter(value -> value.action().equals("PREPARE_PROPOSAL") && value.intact()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No approved proposal"));
            var receipt = save.apply(new Prepared(result.value().required("draft"), result.digest()));
            if (!id.equals(receipt.run()) || !result.digest().equals(receipt.stepDigest()))
                throw new IllegalArgumentException("Mismatched handoff");
            store.receipt(id,"@proposal",result.digest(),write(receipt));
            return receipt;
        });
    }
}
