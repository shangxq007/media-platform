package com.example.platform.timeline.adapter;

import com.example.platform.timeline.api.revision.RevisionGraph;
import com.example.platform.timeline.version.TimelineRevisionRef;
import com.example.platform.timeline.revisioncommand.RevisionCommandErrorCode;
import com.example.platform.timeline.revisioncommand.RevisionCommandException;
import org.jooq.DSLContext;

import java.util.List;

/**
 * REVISION_COMMAND_MODEL_V1 (RC31/§25-26): narrow revision-graph mechanics over
 * timeline_revision_parent ONLY (single graph authority, RCI3). No generic
 * graph DB; no JGit. Owns ancestry traversal and best-common-ancestor
 * resolution. TimelineMergeEngine never discovers graph bases.
 */
public class RevisionGraphService {

    private final DSLContext dsl;

    public RevisionGraphService(DSLContext dsl) {
        this.dsl = dsl;
    }

    /** readParents(revisionId) -> ordered parents (parent_order asc) — graph authority only. */
    public List<String> readParents(String projectId, String revisionId) {
        return dsl.fetch(
                        "select parent_revision_id from timeline.timeline_revision_parent "
                                + "where project_id = ? and revision_id = ? order by parent_order",
                        projectId, revisionId)
                .map(r -> r.get(0, String.class));
    }

    private RevisionGraph<TimelineRevisionRef> graph(String projectId) {
        return new RevisionGraph<>(ref -> readParents(projectId, ref.value()).stream()
                .map(TimelineRevisionRef::new).toList());
    }

    public boolean isAncestor(String projectId, String ancestor, String descendant) {
        return graph(projectId).isAncestor(new TimelineRevisionRef(ancestor), new TimelineRevisionRef(descendant));
    }

    public String findBestMergeBase(String projectId, String ours, String theirs) {
        var maximal = graph(projectId).bestBases(new TimelineRevisionRef(ours), new TimelineRevisionRef(theirs));
        if (maximal.isEmpty()) {
            throw new RevisionCommandException(RevisionCommandErrorCode.NO_COMMON_ANCESTOR,
                    "no common ancestor between " + ours + " and " + theirs);
        }
        if (maximal.size() > 1) {
            throw new RevisionCommandException(RevisionCommandErrorCode.AMBIGUOUS_MERGE_BASE,
                    "multiple equally-best merge bases: " + maximal);
        }
        return maximal.iterator().next().value();
    }
}
