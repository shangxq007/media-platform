package com.example.platform.timeline.app;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import com.example.platform.timeline.api.revision.TimelineMergeOperations;

import com.example.platform.timeline.adapter.RevisionGraphService;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.diff.TimelineChangeOperation;
import com.example.platform.timeline.diff.TimelinePatch;
import com.example.platform.timeline.diff.TimelinePatchId;
import com.example.platform.timeline.diff.application.TimelinePatchApplicationResult;
import com.example.platform.timeline.diff.application.TimelinePatchApplicationStatus;
import com.example.platform.timeline.diff.application.TimelinePatchApplier;
import com.example.platform.timeline.diff.calculation.CanonicalTimelineSnapshot;
import java.util.Objects;
import com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanOperation;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanOperationStatus;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanOperationSource;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanRequest;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanRequestId;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanPolicy;
import com.example.platform.timeline.diff.merge.plan.TimelineMergePlanStatus;
import com.example.platform.timeline.diff.merge.TimelineMergeConflictDetector;
import com.example.platform.timeline.diff.merge.plan.TimelineNonConflictingMergePlan;
import com.example.platform.timeline.diff.merge.plan.TimelineNonConflictingMergePlanner;
import com.example.platform.timeline.diff.merge.EntityRef;
import com.example.platform.timeline.diff.merge.SemanticChange;
import com.example.platform.timeline.diff.merge.SemanticChangeType;
import com.example.platform.timeline.diff.merge.TimelineConflict;
import com.example.platform.timeline.diff.merge.TimelineConflictType;
import com.example.platform.timeline.diff.merge.TimelineMergeRequest;
import com.example.platform.timeline.diff.merge.TimelineMergeResult;
import com.example.platform.timeline.diff.merge.TimelineMergeSummary;
import com.example.platform.timeline.diff.merge.TimelineResolutionIntent;
import com.example.platform.shared.web.ConfigurableErrorCode;
import com.example.platform.shared.web.ErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Canonical Timeline semantic merge engine (C1 convergence).
 *
 * <p>Single production Timeline semantic merge authority. Pipeline:
 * load base/source/target revisions -> canonical snapshots ->
 * {@link TimelineNonConflictingMergePlanner} (including its preview) ->
 * typed-path conflict detection -> {@link TimelinePatchApplier} (non-conflicting
 * operations from BOTH branches are MATERIALIZED) -> canonical Timeline validation ->
 * new immutable dual-parent {@code TimelineRevision}.</p>
 *
 * <p>Replaces the retired entity-level JSON merge (Stack A) while preserving the
 * frozen persistence contract: canonical input gates, idempotency key, stale-current
 * policy, snapshot save, dual-parent revision insert.</p>
 */
@Service
public class TimelineMergeEngine implements TimelineMergeOperations {

    private static final Logger log = LoggerFactory.getLogger(TimelineMergeEngine.class);
    private static final int DEDUP_SCAN_LIMIT = 500;
    private static final ErrorCode PROJECT_MISMATCH_ERROR = new ConfigurableErrorCode(
            "TIMELINE-400-CROSS_PROJECT_MERGE", 400021,
            Map.of("en", "Merge revisions must belong to the request project",
                    "zh", "合并修订必须属于请求项目"),
            "timeline", 400);

    private final TimelineRevisionRepository revisionRepository;
    private final TimelineSnapshotService snapshotService;
    private final TimelineRevisionSaveService revisionSaveService;
    private final TimelineNonConflictingMergePlanner mergePlanner;
    private final TimelinePatchApplier patchApplier;

    /**
     * The single constructor requires the pin boundary. TimelineRevisionSaveService
     * owns the transaction that writes the snapshot, parents, pins and revision head.
     */
    public TimelineMergeEngine(
            TimelineRevisionRepository revisionRepository,
            TimelineSnapshotService snapshotService,
            TimelineRevisionSaveService revisionSaveService,
            TimelineNonConflictingMergePlanner mergePlanner,
            TimelinePatchApplier patchApplier,
            TimelineArtifactPinValidator artifactPinValidator,
            com.example.platform.artifact.app.ArtifactPinService artifactPinService) {
        this.revisionRepository = Objects.requireNonNull(revisionRepository, "revisionRepository");
        this.snapshotService = Objects.requireNonNull(snapshotService, "snapshotService");
        this.revisionSaveService = Objects.requireNonNull(revisionSaveService, "revisionSaveService");
        this.mergePlanner = Objects.requireNonNull(mergePlanner, "mergePlanner");
        this.patchApplier = Objects.requireNonNull(patchApplier, "patchApplier");
        Objects.requireNonNull(artifactPinValidator, "artifactPinValidator");
        Objects.requireNonNull(artifactPinService, "artifactPinService");
    }

    public TimelineMergeResult merge(TimelineMergeRequest request) {
        return merge(request, Map.of());
    }

    /**
     * RCI5 (TIMELINE_MERGE_ENGINE_IS_PURE_SEMANTIC_MERGE_AUTHORITY_V1):
     * compute-only semantic merge — loads BASE/OURS/THEIRS, runs the canonical
     * gate, preview, planner and returns the merged canonical payload or typed
     * conflicts. ZERO persistence: no revision row, no snapshot write, no ref
     * update, no ApplyCommandId, no parent edge, no @Transactional. Graph
     * mechanics (merge-base) are owned by RevisionGraphService, never here.
     */
    public TimelineMergeResult mergeSemantic(TimelineMergeRequest request) {
        var input = prepare(request);
        if (!input.usable()) return failed(request, "Canonical merge planning failed");
        var conflicts = conflicts(input.plan());
        if (!conflicts.isEmpty()) return conflictResult(request, conflicts);
        var operations = input.plan().operations().stream().map(TimelineMergePlanOperation::operation).toList();
        if (operations.isEmpty()) return noOpResult(request);
        var application = apply(request, input.base(), operations);
        if (!applied(application)) return failed(request, "Canonical merge application failed");
        String mergedPayload = TimelineDocumentJsonSerializer.serializeWithCaptions(
                TimelineSnapshotConverter.toDocument(application.patchedSnapshot()));
        return new TimelineMergeResult(TimelineMergeResult.MergeStatus.MERGED,
                request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(),
                null, List.of(), List.of(), TimelineMergeSummary.empty(), null, mergedPayload);
    }

    private record MergeInput(CanonicalTimelineSnapshot base, TimelineNonConflictingMergePlan plan) {
        boolean usable() {
            if (!plan.isReady() && plan.status() != TimelineMergePlanStatus.MANUAL_REVIEW_REQUIRED) return false;
            if (plan.hasConflicts() != (plan.status() == TimelineMergePlanStatus.MANUAL_REVIEW_REQUIRED)) return false;
            return plan.operations().stream().allMatch(op -> op.operation() != null
                    && (op.status() == TimelineMergePlanOperationStatus.SAFE_TO_APPLY_LATER
                        || op.status() == TimelineMergePlanOperationStatus.CONFLICT_REQUIRES_MANUAL_REVIEW));
        }
    }

    private MergeInput prepare(TimelineMergeRequest request) {
        String effectiveTenant = request.tenantId();
        requireNotBlank(effectiveTenant, "tenantId");
        requireNotBlank(request.projectId(), "projectId");
        requireNotBlank(request.baseRevisionId(), "baseRevisionId");
        requireNotBlank(request.sourceRevisionId(), "sourceRevisionId");
        requireNotBlank(request.targetRevisionId(), "targetRevisionId");

        var baseRevision = loadRevision(request.baseRevisionId(), request.projectId(), effectiveTenant);
        var sourceRevision = loadRevision(request.sourceRevisionId(), request.projectId(), effectiveTenant);
        var targetRevision = loadRevision(request.targetRevisionId(), request.projectId(), effectiveTenant);

        assertProjectAndTenant(request.projectId(), effectiveTenant, baseRevision);
        assertProjectAndTenant(request.projectId(), effectiveTenant, sourceRevision);
        assertProjectAndTenant(request.projectId(), effectiveTenant, targetRevision);

        String basePayload = loadPayload(baseRevision, effectiveTenant);
        String sourcePayload = loadPayload(sourceRevision, effectiveTenant);
        String targetPayload = loadPayload(targetRevision, effectiveTenant);

        // H7 V2: all three persisted payloads are decoded by the sole
        // TimelineDocument reader and projected into the semantic merge model.
        CanonicalTimelineSnapshot baseSnapshot =
                canonicalSnapshot(basePayload, request.baseRevisionId());
        CanonicalTimelineSnapshot sourceSnapshot =
                canonicalSnapshot(sourcePayload, request.sourceRevisionId());
        CanonicalTimelineSnapshot targetSnapshot =
                canonicalSnapshot(targetPayload, request.targetRevisionId());

        TimelineNonConflictingMergePlan plan = mergePlanner.plan(new TimelineMergePlanRequest(
                new TimelineMergePlanRequestId("plan-" + request.baseRevisionId()
                        + "-" + request.sourceRevisionId() + "-" + request.targetRevisionId()),
                baseSnapshot, sourceSnapshot, targetSnapshot,
                TimelineMergePlanPolicy.CONSERVATIVE, Map.of()));

        return new MergeInput(baseSnapshot, plan);
    }

    private TimelinePatchApplicationResult apply(TimelineMergeRequest request, CanonicalTimelineSnapshot base,
                                                 List<TimelineChangeOperation> operations) {
        var patch = new TimelinePatch(new TimelinePatchId("patch-" + request.baseRevisionId()),
                request.baseRevisionId(), List.copyOf(operations), null, Map.of());
        return patchApplier.apply(base, patch);
    }

    private static boolean applied(TimelinePatchApplicationResult result) {
        return (result.status() == TimelinePatchApplicationStatus.APPLIED
                || result.status() == TimelinePatchApplicationStatus.NO_OP) && result.patchedSnapshot() != null;
    }

    private static TimelineMergeResult failed(TimelineMergeRequest request, String message) {
        return new TimelineMergeResult(TimelineMergeResult.MergeStatus.FAILED,
                request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(),
                null, List.of(), List.of(), TimelineMergeSummary.empty(), message, null);
    }

    /** Only the canonical revision save service can commit a resolved plan. */
    public TimelineMergeResult merge(
            TimelineMergeRequest request,
            Map<String, TimelineResolutionIntent> resolutions) {
        try {
            var input = prepare(request);
            if (!input.usable()) return failed(request, "Canonical merge planning failed");
            var plan = input.plan();
            var conflicts = conflicts(plan);
            var choices = new java.util.HashMap<String, TimelineMergePlanOperationSource>();
            var unresolved = new ArrayList<TimelineConflict>();
            for (var conflict : conflicts) {
                var choice = choiceFor(resolutions, conflict);
                if (choice == null || !hasBothSides(plan, conflict.entityRef().id())) {
                    unresolved.add(conflict);
                } else {
                    choices.put(conflict.entityRef().id(), choice);
                }
            }
            if (!unresolved.isEmpty()) return conflictResult(request, unresolved);

            List<TimelineChangeOperation> applyOps = new ArrayList<>();
            int sourceApplied = 0;
            for (var op : plan.operations()) {
                if (op.status() == TimelineMergePlanOperationStatus.SAFE_TO_APPLY_LATER
                        || choices.get(op.path()) == op.source()) {
                    applyOps.add(op.operation());
                    if (op.source() == TimelineMergePlanOperationSource.OURS) sourceApplied++;
                }
            }
            if (applyOps.isEmpty()) return noOpResult(request);
            int targetApplied = applyOps.size() - sourceApplied;
            var application = apply(request, input.base(), applyOps);
            if (!applied(application)) return failed(request, "Canonical merge application failed");

            CanonicalTimelineSnapshot mergedSnapshot = application.patchedSnapshot();
            TimelineDocument mergedDocument = TimelineSnapshotConverter.toDocument(mergedSnapshot);
            String mergedPayload = TimelineDocumentJsonSerializer.serializeWithCaptions(mergedDocument);
            String mergedPayloadHash = new TimelineContentDigester().digest(mergedDocument);
            Optional<TimelineRevisionRepository.RevisionRow> existing =
                    findAcceptedDuplicate(request, mergedPayloadHash, request.tenantId());
            if (existing.isPresent()) {
                return duplicateResult(request, existing.get());
            }

            String message = request.message() != null ? request.message()
                    : "Merge " + request.sourceRevisionId() + " into " + request.targetRevisionId();
            com.example.platform.timeline.version.TimelineRevision persisted =
                    revisionSaveService.saveMergeRevision(
                            request.mutationContext(), request.targetRevisionId(),
                            request.sourceRevisionId(), request.baseRevisionId(), mergedDocument);
            List<SemanticChange> autoMerged = applyOps.stream()
                        .map(op -> SemanticChange.of(
                                toSemanticChangeType(op),
                                toEntityRef(op),
                                "canonical merge applied " + op.type() + " on " + op.path().value()))
                        .toList();
            List<String> entityIds = autoMerged.stream()
                        .map(c -> c.entity().key())
                        .distinct()
                        .toList();
            TimelineMergeSummary summary = TimelineMergeSummary.merged(
                    sourceApplied, targetApplied, entityIds);
            return new TimelineMergeResult(TimelineMergeResult.MergeStatus.MERGED,
                    request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(),
                    persisted.revisionId(), autoMerged, List.of(), summary, message, mergedPayload);
        } catch (RuntimeException e) {
            log.error("Merge failed: base={} source={} target={}",
                    request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(), e);
            throw e;
        }
    }
    // ── helpers ───────────────────────────────────────────────────────────────

    private CanonicalTimelineSnapshot canonicalSnapshot(String payload, String revisionId) {
        try {
            TimelineDocument document = TimelineDocumentJsonSerializer.deserialize(payload);
            return TimelineSnapshotConverter.toSnapshot(document, revisionId);
        } catch (Exception failure) {
            throw new IllegalArgumentException(
                    "Revision payload is not canonical TimelineDocument: " + revisionId, failure);
        }
    }

    private TimelineRevisionRepository.RevisionRow loadRevision(
            String revisionId, String projectId, String tenantId) {
        return revisionRepository.findOwnedById(revisionId, projectId, tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Revision not found: " + revisionId));
    }

    private String loadPayload(TimelineRevisionRepository.RevisionRow revision, String contextTenant) {
        // CFRH-I2: ownership-scoped authoritative snapshot read only — no
        // ambient-global findPayload fallback. contextTenant is never null here
        // (TenantGuard.requireTenantId throws when absent); fail closed if it is.
        if (contextTenant == null) {
            throw new IllegalStateException("Ownership context missing for snapshot read: " + revision.snapshotId());
        }
        return snapshotService.findOwnedById(revision.projectId(), contextTenant,
                        revision.snapshotId())
                .map(TimelineSnapshotView::payloadJson)
                .orElseThrow(() -> new IllegalStateException(
                        "Snapshot not found/owned: " + revision.snapshotId()));
    }

    private Optional<TimelineRevisionRepository.RevisionRow> findAcceptedDuplicate(
            TimelineMergeRequest request, String mergedPayloadHash, String contextTenant) {
        String expectedParents = request.targetRevisionId() + "," + request.sourceRevisionId();
        return revisionRepository.listOwnedByProject(
                        request.projectId(), contextTenant, null, null, null, DEDUP_SCAN_LIMIT).stream()
                .filter(TimelineRevisionRepository.RevisionRow::isMerge)
                .filter(row -> expectedParents.equals(row.mergeParentRevisionIds()))
                .filter(row -> request.baseRevisionId().equals(row.mergeBaseRevisionId()))
                .filter(row -> mergedPayloadHash.equals(row.contentHash()))
                .filter(row -> snapshotService.findOwnedById(
                        row.projectId(), contextTenant, row.snapshotId()).isPresent())
                .findFirst();
    }

    private static TimelineMergeResult duplicateResult(
            TimelineMergeRequest request, TimelineRevisionRepository.RevisionRow existing) {
        return new TimelineMergeResult(TimelineMergeResult.MergeStatus.MERGED,
                request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(),
                existing.id(), List.of(), List.of(), TimelineMergeSummary.empty(),
                "Duplicate merge request: existing merge revision returned", null);
    }

    private static void assertProjectAndTenant(
            String projectId, String contextTenant, TimelineRevisionRepository.RevisionRow row) {
        if (!projectId.equals(row.projectId())) {
            throw new PlatformException(PROJECT_MISMATCH_ERROR,
                    "Merge revisions must belong to the request project");
        }
        if (contextTenant != null && !contextTenant.equals(row.tenantId())) {
            TenantGuard.assertSameTenant(row.tenantId());
        }
    }

    private static void requireNotBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private TimelineMergeResult conflictResult(
            TimelineMergeRequest request, List<TimelineConflict> conflicts) {
        List<String> conflicted = conflicts.stream().map(c -> c.entityRef().key()).toList();
        return new TimelineMergeResult(TimelineMergeResult.MergeStatus.CONFLICTS,
                request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(),
                null, List.of(), conflicts,
                TimelineMergeSummary.conflicts(0, 0, List.of(), conflicted),
                conflicts.size() + " conflict(s) require manual resolution", null);
    }

    private TimelineMergeResult noOpResult(TimelineMergeRequest request) {
        return new TimelineMergeResult(TimelineMergeResult.MergeStatus.NO_OP,
                request.baseRevisionId(), request.sourceRevisionId(), request.targetRevisionId(),
                null, List.of(), List.of(), TimelineMergeSummary.empty(),
                "No semantic changes to merge", null);
    }

    private static List<TimelineConflict> conflicts(TimelineNonConflictingMergePlan plan) {
        return plan.operations().stream()
                .filter(op -> op.status() == TimelineMergePlanOperationStatus.CONFLICT_REQUIRES_MANUAL_REVIEW)
                .map(op -> op.relatedConflicts().stream()
                        .filter(c -> c.entityRef() != null && op.path().equals(c.entityRef().id()))
                        .findFirst().orElseGet(() -> TimelineConflict.of(toEntityRef(op.operation()),
                                TimelineConflictType.SAME_ENTITY_MODIFIED, null, null, "Canonical path conflict")))
                .distinct().toList();
    }

    private static EntityRef toEntityRef(TimelineChangeOperation op) {
        return TimelineMergeConflictDetector.entityRefFor(op.path().value());
    }

    private static SemanticChangeType toSemanticChangeType(TimelineChangeOperation op) {
        if (op == null || op.type() == null) {
            return SemanticChangeType.CLIP_RANGE_CHANGED;
        }
        return switch (op.type()) {
            case TRACK_ADDED, CLIP_ADDED -> SemanticChangeType.CLIP_ADDED;
            case TRACK_REMOVED, CLIP_REMOVED -> SemanticChangeType.CLIP_REMOVED;
            case CLIP_MOVED, TRACK_REORDERED -> SemanticChangeType.CLIP_MOVED;
            default -> SemanticChangeType.CLIP_RANGE_CHANGED;
        };
    }

    // A parent removal versus a child edit cannot be resolved by choosing a single path.
    private static boolean hasBothSides(TimelineNonConflictingMergePlan plan, String path) {
        boolean ours = false;
        boolean theirs = false;
        for (var op : plan.operations()) {
            if (op.status() != TimelineMergePlanOperationStatus.CONFLICT_REQUIRES_MANUAL_REVIEW
                    || !path.equals(op.path())) continue;
            ours |= op.source() == TimelineMergePlanOperationSource.OURS;
            theirs |= op.source() == TimelineMergePlanOperationSource.THEIRS;
        }
        return ours && theirs;
    }

    private static TimelineMergePlanOperationSource choiceFor(
            Map<String, TimelineResolutionIntent> resolutions, TimelineConflict conflict) {
        if (resolutions == null || resolutions.isEmpty()) return null;
        var ref = conflict.entityRef();
        var choice = resolutions.get(ref.id());
        var qualified = resolutions.get(ref.key());
        if (choice == null) choice = qualified;
        if (choice == null || (qualified != null && !qualified.equals(choice))
                || !ref.equals(choice.entityRef()) || conflict.conflictType() != choice.conflictType()
                || choice.resolutionMode() == null) return null;
        return switch (choice.resolutionMode()) {
            case USE_SOURCE -> TimelineMergePlanOperationSource.OURS;
            case USE_TARGET -> TimelineMergePlanOperationSource.THEIRS;
            case MANUAL -> null;
        };
    }
}
