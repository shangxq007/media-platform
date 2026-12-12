package com.example.platform.web.render;

import com.example.platform.workflow.run.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Check the original evidence again at first adoption, including revised proposals. */
@Service
public class WorkflowEvidence {
    private final WorkflowRunStore store;
    private final SourceInterest marks;
    private final WorkflowPackages packages;
    public WorkflowEvidence(WorkflowRunStore store, SourceInterest marks, WorkflowPackages packages) {
        this.packages = packages;
        this.store = store;
        this.marks = marks;
    }
    static JsonNode input(WorkflowRunStore.Run run, String field) {
        return RunJson.read(RunJson.read(run.inputsJson(), JsonNode.class).required(field).textValue(), JsonNode.class);
    }
    boolean linked(String tenant, String project, UUID id) {
        return store.proposalSource(tenant,project,id).isPresent();
    }

    void requireCurrent(String tenant, String project, UUID proposal, CreativeProposalDraft draft) {
        store.proposalSource(tenant,project,proposal).ifPresent(run -> {
            var pin = RunJson.read(input(run,"mark").required("pin").toString(),ProjectCreativeVersions.Pin.class);
            marks.current(tenant,project,pin);
            packages.check(tenant,project,RunJson.read(input(run,"intent").toString(),CreativeProcess.Intent.class));
            var body = input(run,"target").required("body");
            var actual = RunJson.read(RunJson.write(draft),JsonNode.class);
            for (String key : java.util.List.of("recipe","storyboard","baseContentHash","baseRevisionId"))
                if (!actual.path(key).equals(body.path(key))) throw new IllegalArgumentException("Rebind changed dependencies in a new run");
        });
    }
}
