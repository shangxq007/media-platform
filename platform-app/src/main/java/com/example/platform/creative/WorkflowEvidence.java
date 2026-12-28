package com.example.platform.creative;

import com.example.platform.workflow.CreativeProgress;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Check the original evidence again at first adoption, including revised proposals. */
@Service
public class WorkflowEvidence {
    private final CreativeProgress progress;
    private final SourceInterest marks;
    private final WorkflowPackages packages;
    public WorkflowEvidence(CreativeProgress progress, SourceInterest marks, WorkflowPackages packages) {
        this.packages = packages;
        this.progress = progress;
        this.marks = marks;
    }
    String planDigest(String tenant, String project, UUID id) {
        return progress.proposalSource(tenant, project, id)
                .map(source -> ReviewedContent.decode(source.intent(), CreativeProcess.Intent.class).planDigest())
                .orElse(null);
    }

    boolean linked(String tenant, String project, UUID id) {
        return progress.proposalSource(tenant,project,id).isPresent();
    }

    void requireCurrent(String tenant, String project, UUID proposal, CreativeProposalDraft draft) {
        progress.proposalSource(tenant,project,proposal).ifPresent(run -> {
            var intent = ReviewedContent.decode(run.intent(),CreativeProcess.Intent.class);
            if (intent.composed()) {
                intent.sources().values().forEach(pin -> marks.current(tenant,project,pin));
                var source = run.target().path("choice").path("sourceMark");
                if (source.isObject()) marks.current(tenant,project,ProjectCreativeVersions.pin(source));
            } else marks.current(tenant,project,intent.mark());
            packages.check(tenant,project,intent);
            var body = run.target().required("body");
            var actual = ReviewedContent.value(draft);
            for (String key : java.util.List.of("placements","storyboard","baseContentHash","baseRevisionId"))
                if (!actual.path(key).equals(body.path(key))) throw new IllegalArgumentException("Rebind changed dependencies in a new run");
        });
    }
}
