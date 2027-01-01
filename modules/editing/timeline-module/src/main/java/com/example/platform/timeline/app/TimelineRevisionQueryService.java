package com.example.platform.timeline.app;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import java.nio.charset.StandardCharsets;
import com.example.platform.timeline.api.revision.TimelineRevisionDiff;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;

import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;


/**
 * CFRH-I2 ownership-scoped timeline revision query authority.
 *
 * <p>Replaces the query behaviors of the retired legacy timeline revision service.
 * Every production read carries explicit projectId + tenantId and ownership
 * participates in the persistence query — no ambient-global lookup, no
 * load-then-check ownership. This service is a non-authoritative projection /
 * application read authority: it never creates revisions and never mutates
 * canonical semantic state.
 */
@Service
public class TimelineRevisionQueryService implements TimelineRevisionQueries {

    private static final Logger log = LoggerFactory.getLogger(TimelineRevisionQueryService.class);

    private final TimelineRevisionRepository revisionRepository;
    private final TimelineSnapshotService snapshotService;
    private static final TimelineContentDigester DIGESTER = new TimelineContentDigester();

    public TimelineRevisionQueryService(
            TimelineRevisionRepository revisionRepository,
            TimelineSnapshotService snapshotService) {
        this.revisionRepository = revisionRepository;
        this.snapshotService = snapshotService;
    }

    public Optional<RevisionInfo> findHead(String projectId, String tenantId) {
        return revisionRepository.findOwnedHead(projectId, tenantId).map(TimelineRevisionQueryService::toInfo);
    }

    @Override
    public List<String> listEditingRefs(String projectId, String tenantId) {
        return revisionRepository.listOwnedRefIds(projectId, tenantId);
    }

    @Override
    public Optional<BranchHistory> getBranchHistory(String projectId, String tenantId, String refId, int limit) {
        return revisionRepository.findOwnedHead(projectId, tenantId, refId).map(head ->
                new BranchHistory(refId, toInfo(head), revisionRepository.listOwnedAncestors(
                        projectId, tenantId, head.id(), limit).stream().map(TimelineRevisionQueryService::toInfo).toList()));
    }

    public Optional<RevisionInfo> findById(String projectId, String tenantId, String revisionId) {
        return revisionRepository.findOwnedById(revisionId, projectId, tenantId)
                .map(TimelineRevisionQueryService::toInfo);
    }

    /**
     * Load canonical TimelineDocument JSON for a revision's owned snapshot.
     */
    public Optional<RevisionSnapshotPayload> getRevisionSnapshotPayload(
            String projectId, String tenantId, String revisionId) {
        return revisionRepository.findOwnedById(revisionId, projectId, tenantId).flatMap(row ->
                snapshotService.findOwnedById(projectId, tenantId, row.snapshotId()).flatMap(snapshot -> {
                    try {
                        TimelineDocument document = verifiedDocument(row, snapshot);
                        // The render-only projection remains on the stored snapshot. Editing clients
                        // verify the exact original document bytes, including for predecessor history.
                        String json = "timeline-1.0".equals(row.schemaVersion())
                                ? new String(TimelineDocumentJsonSerializer.predecessorContent(
                                        snapshot.payloadJson()), StandardCharsets.UTF_8)
                                : TimelineDocumentJsonSerializer.serialize(document);
                        return Optional.of(new RevisionSnapshotPayload(row.snapshotId(), json, row.schemaVersion()));
                    } catch (IllegalArgumentException malformed) {
                        log.warn("Revision snapshot failed integrity checks, id={}", row.id());
                        return Optional.empty();
                    }
                }));
    }

    static TimelineDocument verifiedDocument(
            TimelineRevisionRepository.RevisionRow row, TimelineSnapshotView snapshot) {
        if (row.schemaVersion() == null || !row.schemaVersion().equals(snapshot.schemaVersion())
                || !row.snapshotId().equals(snapshot.id()) || !row.projectId().equals(snapshot.projectId())
                || !row.tenantId().equals(snapshot.tenantId())) {
            throw new IllegalArgumentException("Revision snapshot metadata mismatch");
        }
        var document = TimelineDocumentJsonSerializer.deserialize(snapshot.payloadJson(), row.schemaVersion());
        String digest = "timeline-1.0".equals(row.schemaVersion())
                ? DIGESTER.predecessorDigest(snapshot.payloadJson()) : DIGESTER.digest(document);
        if (!digest.equals(row.contentHash())) {
            throw new IllegalArgumentException("Revision snapshot content mismatch");
        }
        return document;
    }

    public List<RevisionInfo> listHistory(String projectId, String tenantId, int limit) {
        return listHistory(projectId, tenantId, null, null, null, limit);
    }

    public List<RevisionInfo> listHistory(
            String projectId, String tenantId, String editSessionId, String authorUserId, String source, int limit) {
        return revisionRepository
                .listOwnedByProject(projectId, tenantId, editSessionId, authorUserId, source, limit)
                .stream()
                .map(TimelineRevisionQueryService::toInfo)
                .toList();
    }

    public RevisionFacets listFacets(String projectId, String tenantId) {
        List<String> sources = revisionRepository.listOwnedDistinctSources(projectId, tenantId);
        List<AuthorFacet> authors = revisionRepository.listOwnedAuthorFacets(projectId, tenantId, 30).stream()
                .map(a -> new AuthorFacet(a.authorUserId(), a.revisionCount()))
                .toList();
        return new RevisionFacets(sources, authors);
    }

    public List<EditSessionInfo> listEditSessions(String projectId, String tenantId, int limit) {
        return revisionRepository.listOwnedEditSessions(projectId, tenantId, limit).stream()
                .map(r -> new EditSessionInfo(
                        r.editSessionId(),
                        r.lastAt() != null ? r.lastAt().toString() : null,
                        r.revisionCount()))
                .toList();
    }

    public Optional<RevisionDetail> getDetail(String projectId, String tenantId, String revisionId) {
        return revisionRepository.findOwnedById(revisionId, projectId, tenantId).map(row -> {
            RevisionInfo info = toInfo(row);
            TimelineRevisionDiff.ChangeSummary summary = parseSummary(row.changeSummaryJson());
            String parentSummary = null;
            if (row.parentRevisionId() != null) {
                parentSummary = revisionRepository
                        .findOwnedById(row.parentRevisionId(), projectId, tenantId)
                        .map(TimelineRevisionRepository.RevisionRow::changeSummaryJson)
                        .orElse(null);
            }
            return new RevisionDetail(info, summary, parentSummary);
        });
    }

    private static TimelineRevisionDiff.ChangeSummary parseSummary(String json) {
        if (json == null || json.isBlank()) {
            return TimelineRevisionDiff.ChangeSummary.unsupported();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(json, TimelineRevisionDiff.ChangeSummary.class);
        } catch (Exception e) {
            return TimelineRevisionDiff.ChangeSummary.unsupported();
        }
    }

    static RevisionInfo toInfo(TimelineRevisionRepository.RevisionRow row) {
        return new RevisionInfo(
                row.id(),
                row.projectId(),
                row.tenantId(),
                row.parentRevisionId(),
                row.revisionNumber(),
                row.snapshotId(),
                row.internalRevision(),
                row.contentHash(),
                row.schemaVersion(),
                row.source(),
                row.authorUserId(),
                row.editSessionId(),
                row.message(),
                TimelineRevisionLabelsJson.parse(row.labelsJson()),
                row.changeSummaryJson(),
                row.patchOpsJson(),
                row.isMerge(),
                row.mergeParentRevisionIds(),
                row.mergeBaseRevisionId(),
                row.createdAt() != null ? row.createdAt().toString() : null);
    }
}
