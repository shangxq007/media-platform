package com.example.platform.timeline.app;

import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.api.revision.TimelineRevisionDiff;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * CFRH-I2 ownership-scoped timeline revision diff / patch-preview authority.
 *
 * <p>Replaces the compare/preview behaviors of {@code TimelineRevisionService}
 * (retired). All base reads are ownership-scoped (projectId + tenantId
 * participate in the persistence query) — no ambient-global revision lookup,
 * no load-then-check ownership. Read-only: never creates revisions.
 */
@Service
public class TimelineRevisionDiffQuery {

    private final TimelineRevisionRepository revisionRepository;
    private final TimelineSnapshotService snapshotService;
    private final TimelineRevisionDiffService diffService;

    public TimelineRevisionDiffQuery(
            TimelineRevisionRepository revisionRepository,
            TimelineSnapshotService snapshotService,
            TimelineRevisionDiffService diffService) {
        this.revisionRepository = revisionRepository;
        this.snapshotService = snapshotService;
        this.diffService = diffService;
    }

    public CompareResult compareRevisions(
            String projectId, String tenantId, String fromRevisionId, String toRevisionId) {
        TimelineRevisionRepository.RevisionRow from = revisionRepository
                .findOwnedById(fromRevisionId, projectId, tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Revision not found: " + fromRevisionId));
        TimelineRevisionRepository.RevisionRow to = revisionRepository
                .findOwnedById(toRevisionId, projectId, tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Revision not found: " + toRevisionId));
        var detailed = diffService.compareDocuments(document(from), document(to));
        // V2: compare output is derived solely from the requested from->to payloads.
        // Stored target patch metadata is never substituted as compare authority.
        List<PatchPathItem> patchPaths = detailed.entities().stream()
                .map(TimelineRevisionDiffQuery::toActualPairPath)
                .toList();

        return new CompareResult(
                TimelineRevisionQueryService.toInfo(from),
                TimelineRevisionQueryService.toInfo(to),
                detailed.summary(),
                detailed.entities(),
                patchPaths);
    }

    private static PatchPathItem toActualPairPath(
            TimelineRevisionDiff.EntityChange change) {
        String op = switch (change.action()) {
            case "added" -> "add";
            case "removed" -> "remove";
            default -> "replace";
        };
        return new PatchPathItem(op, "/" + change.kind() + "s/" + change.entityId());
    }

    private TimelineDocument document(TimelineRevisionRepository.RevisionRow row) {
        var snapshot = snapshotService.findOwnedById(row.projectId(), row.tenantId(), row.snapshotId())
                .orElseThrow(() -> new IllegalArgumentException("Snapshot missing"));
        return TimelineRevisionQueryService.verifiedDocument(row, snapshot);
    }

    public record PatchPathItem(String op, String path) {}

    public record CompareResult(
            TimelineRevisionQueries.RevisionInfo fromRevision,
            TimelineRevisionQueries.RevisionInfo toRevision,
            TimelineRevisionDiff.ChangeSummary summary,
            List<TimelineRevisionDiff.EntityChange> entityChanges,
            List<PatchPathItem> patchPaths) {}

}
