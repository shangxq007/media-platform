package com.example.platform.operation.operation;

import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.semantics.relationship.GroupRelationship;
import com.example.platform.timeline.semantics.relationship.SemanticRelationship;
import com.example.platform.timeline.semantics.relationship.SyncRelationship;
import com.example.platform.timeline.semantics.selection.ScopeResolver;
import com.example.platform.timeline.semantics.selection.SelectionSpec;

import java.util.Objects;

/**
 * OPERATION_MODEL_FOUNDATION_V1 (§3/§33): bounded REQUEST->RESOLVE->INSTANCE.
 * NOT OperationPlan: never generates TimelinePatch, never applies mutations,
 * never builds candidate state, never performs authorization.
 *
 * <p>Hard consistency rule: resolution uses the EXACT immutable base
 * (baseRevisionId + baseContentHash + Timeline state) carried in the request;
 * mismatch between requested base and handed base FAILS CLOSED
 * (STALE_BASE_REVISION). No mutable-latest fallback.
 */
@org.springframework.modulith.NamedInterface("operation")
public final class OperationRequestResolver {

    private OperationRequestResolver() {
    }

    /** Exact immutable base context for resolution. */
    public record OperationBaseContext(
            String baseRevisionId,
            String baseContentHash,
            TimelineDocument timeline,
            String timelineId) {
        public OperationBaseContext {
            Objects.requireNonNull(baseRevisionId, "baseRevisionId");
            Objects.requireNonNull(timeline, "timeline");
            if (timelineId == null || timelineId.isBlank()) {
                throw new IllegalArgumentException("timelineId required");
            }
        }

        public OperationBaseContext(String baseRevisionId, String baseContentHash,
                                    TimelineDocument timeline) {
            this(baseRevisionId, baseContentHash, timeline, baseRevisionId);
        }
    }

    public static OperationInstance resolve(OperationRequest request, OperationBaseContext base)
            throws OperationResolutionException {
        // 1. definition known
        OperationDefinition def = findDefinition(request.definitionId());
        // 2. version supported
        if (!def.version().equals(request.version())) {
            throw new OperationResolutionException(OperationErrorCode.UNSUPPORTED_OPERATION,
                    "definition " + request.definitionId() + " version " + request.version()
                            + " not supported (expected " + def.version() + ")");
        }
        // 3. lifecycle active
        if (def.lifecycle() != OperationDefinition.Lifecycle.ACTIVE) {
            throw new OperationResolutionException(OperationErrorCode.UNSUPPORTED_OPERATION,
                    "definition " + request.definitionId() + " is " + def.lifecycle());
        }
        // 4. exact base binding (fail closed on mismatch)
        if (!base.baseRevisionId().equals(request.baseRevisionId())) {
            throw new OperationResolutionException(OperationErrorCode.STALE_BASE_REVISION,
                    "request base " + request.baseRevisionId() + " != resolver base " + base.baseRevisionId());
        }
        if (request.baseContentHash() != null && !request.baseContentHash().equals(base.baseContentHash())) {
            throw new OperationResolutionException(OperationErrorCode.STALE_BASE_REVISION,
                    "request base content hash mismatch");
        }
        // 5. target type matches definition contract
        OperationTarget resolved = resolveTarget(def, request, base);
        // 6. parameter type matches definition contract
        if (!def.parameterType().isInstance(request.parameters())) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_PARAMETER,
                    "definition " + request.definitionId() + " expects " + def.parameterType().getSimpleName()
                            + " but got " + request.parameters().getClass().getSimpleName());
        }
        // 7. cardinality
        enforceCardinality(def, resolved);
        // 8. operation-level semantic preconditions
        validateSemanticPreconditions(request.definitionId(), request.parameters());
        // 9. digest
        String digest = ParameterDigest.compute(request.definitionId(), request.version(), request.parameters());
        return new OperationInstance(request.definitionId(), request.version(),
                base.baseRevisionId(), base.baseContentHash(), resolved,
                request.parameters(), digest, null);
    }

    static OperationDefinition findDefinition(OperationDefinitionId id) throws OperationResolutionException {
        for (OperationDefinition def : OperationDefinition.V3.ALL) {
            if (def.definitionId().equals(id)) {
                return def;
            }
        }
        throw new OperationResolutionException(OperationErrorCode.UNSUPPORTED_OPERATION,
                "unknown operation definition: " + id);
    }

    private static OperationTarget resolveTarget(OperationDefinition def, OperationRequest request,
                                                 OperationBaseContext base)
            throws OperationResolutionException {
        OperationTargetRequest target = request.target();
        switch (def.targetKind()) {
            case TIMELINE -> {
                if (!(target instanceof OperationTargetRequest.TimelineTargetRequest timelineReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires Timeline target");
                }
                if (!timelineReq.timelineId().equals(base.timelineId())) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "target Timeline " + timelineReq.timelineId()
                                    + " != resolved Timeline " + base.timelineId());
                }
                return new OperationTarget.TimelineTarget(base.timelineId());
            }
            case CLIP_SCOPE -> {
                if (!(target instanceof OperationTargetRequest.ClipSelectionTargetRequest clipReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires clip-scope target");
                }
                if (clipReq.timelineId() != null
                        && !clipReq.timelineId().equals(base.timelineId())) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "clip target Timeline does not match resolved Timeline");
                }
                var scope = ScopeResolver.resolve(base.timeline(), base.baseRevisionId(), base.baseContentHash(),
                        clipReq.selectionSpec(), clipReq.expansionPolicy());
                return new OperationTarget.ResolvedClipScopeTarget(scope);
            }
            case GROUP -> {
                if (!(target instanceof OperationTargetRequest.GroupTargetRequest groupReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires group target");
                }
                if (!groupExists(base.timeline(), groupReq.groupId())) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "group " + groupReq.groupId() + " does not exist in base revision");
                }
                return new OperationTarget.GroupTarget(groupReq.groupId());
            }
            case SYNC -> {
                if (!(target instanceof OperationTargetRequest.SyncTargetRequest syncReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires sync target");
                }
                boolean needsExisting = !def.definitionId().value().equals("timeline.sync.create");
                if (needsExisting && !syncExists(base.timeline(), syncReq.syncIdentityKey())) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "sync " + syncReq.syncIdentityKey() + " does not exist in base revision");
                }
                return new OperationTarget.SyncTarget(syncReq.syncIdentityKey());
            }
            case AUDIO -> {
                if (!(target instanceof OperationTargetRequest.AudioTargetRequest audioReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires audio target");
                }
                return new OperationTarget.AudioTarget(audioReq.audioMixInput());
            }
            case TRANSITION -> {
                boolean audio = def.equals(OperationDefinition.V3.UPDATE_AUDIO_CROSSFADE)
                        || def.equals(OperationDefinition.V3.DELETE_AUDIO_CROSSFADE);
                boolean horizontalWipe = def.equals(OperationDefinition.V3.UPDATE_HORIZONTAL_WIPE)
                        || def.equals(OperationDefinition.V3.DELETE_HORIZONTAL_WIPE);
                boolean verticalWipe = def.equals(OperationDefinition.V3.UPDATE_VERTICAL_WIPE)
                        || def.equals(OperationDefinition.V3.DELETE_VERTICAL_WIPE);
                boolean easingWipe = def.equals(OperationDefinition.V3.UPDATE_EASING_WIPE)
                        || def.equals(OperationDefinition.V3.DELETE_EASING_WIPE);
                boolean push = def.equals(OperationDefinition.V3.UPDATE_HORIZONTAL_PUSH)
                        || def.equals(OperationDefinition.V3.DELETE_HORIZONTAL_PUSH);
                boolean verticalPush = def.equals(OperationDefinition.V3.UPDATE_VERTICAL_PUSH)
                        || def.equals(OperationDefinition.V3.DELETE_VERTICAL_PUSH);
                if (!(target instanceof OperationTargetRequest.TransitionTargetRequest t)
                        || base.timeline().getTransitions().stream().filter(x -> x.transitionId().equals(t.transitionId())
                            && (audio ? x.isAudioCrossfade()
                                : (def.equals(OperationDefinition.V3.UPDATE_WIPE) || def.equals(OperationDefinition.V3.DELETE_WIPE))
                                    ? x.isWipeLeftToRight() : horizontalWipe ? x.isHorizontalWipe()
                                    : verticalWipe ? x.isVerticalWipe() : easingWipe ? x.isWipe() : push ? x.isHorizontalPush()
                                    : verticalPush ? x.isVerticalPush() : x.isCrossDissolve())).count() != 1) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE, "Transition unavailable");
                }
                return new OperationTarget.TransitionTarget(t.transitionId());
            }
            case TEXT -> {
                if (request.parameters() instanceof OperationParameters.TextElementEdit edit) {
                    if (!(target instanceof OperationTargetRequest.TextElementTargetRequest text)
                            || (text.timelineId() != null && !text.timelineId().equals(base.timelineId()))
                            || !text.textElementId().equals(edit.textElementId())
                            || base.timeline().getTextElements().stream().noneMatch(e -> e.id().equals(text.textElementId()))) {
                        throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE, "Text element unavailable");
                    }
                    return new OperationTarget.TextElementTarget(text.textElementId());
                }
                if (!(target instanceof OperationTargetRequest.TimelineTargetRequest timelineReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires Timeline target");
                }
                if (!timelineReq.timelineId().equals(base.timelineId())) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "target Timeline " + timelineReq.timelineId()
                                    + " != resolved Timeline " + base.timelineId());
                }
                return new OperationTarget.TimelineTarget(base.timelineId());
            }
            case ALIGNMENT -> {
                // L5 lineage: an alignment operation targets the Timeline aggregate; the
                // AlignmentId + endpoint sets are carried in the typed parameters, not the target
                // (mirrors TEXT; no new OperationTarget type — owner decision G3).
                if (!(target instanceof OperationTargetRequest.TimelineTargetRequest timelineReq)) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "definition " + def.definitionId() + " requires Timeline target");
                }
                if (!timelineReq.timelineId().equals(base.timelineId())) {
                    throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                            "target Timeline " + timelineReq.timelineId()
                                    + " != resolved Timeline " + base.timelineId());
                }
                return new OperationTarget.TimelineTarget(base.timelineId());
            }
        }
        throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE, "unresolved target kind");
    }

    static boolean groupExists(TimelineDocument doc, com.example.platform.timeline.semantics.relationship.GroupId gid) {
        for (SemanticRelationship rel : doc.getSemanticRelationships()) {
            if (rel instanceof GroupRelationship g && g.groupId().equals(gid)) {
                return true;
            }
        }
        return false;
    }

    static boolean syncExists(TimelineDocument doc, String identityKey) {
        for (SemanticRelationship rel : doc.getSemanticRelationships()) {
            if (rel instanceof SyncRelationship s && s.identityKey().equals(identityKey)) {
                return true;
            }
        }
        return false;
    }

    private static void enforceCardinality(OperationDefinition def, OperationTarget target)
            throws OperationResolutionException {
        int size = switch (target) {
            case OperationTarget.TimelineTarget t -> 1;
            case OperationTarget.ResolvedClipScopeTarget r -> r.resolvedScope().resolvedClipIds().size();
            case OperationTarget.GroupTarget g -> 1;
            case OperationTarget.SyncTarget s -> 1;
            case OperationTarget.TransitionTarget t -> 1;
            case OperationTarget.AudioTarget a -> 1;
            case OperationTarget.TextElementTarget t -> 1;
        };
        if (size < def.minCardinality() || size > def.maxCardinality()) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_SCOPE,
                    "definition " + def.definitionId() + " cardinality " + size
                            + " outside [" + def.minCardinality() + "," + def.maxCardinality() + "]");
        }
    }

    private static void validateSemanticPreconditions(OperationDefinitionId id, OperationParameters p)
            throws OperationResolutionException {
        if (id.value().equals("timeline.temporal.set-rate") && !(p instanceof OperationParameters.SetTemporalRateParameters)) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_PARAMETER, "set-rate requires rate parameter");
        }
        if (id.value().equals("timeline.temporal.set-direction") && !(p instanceof OperationParameters.SetTemporalDirectionParameters)) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_PARAMETER, "set-direction requires direction parameter");
        }
        if (id.value().equals("timeline.temporal.freeze") && !(p instanceof OperationParameters.FreezeParameters)) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_PARAMETER, "freeze requires sourcePosition parameter");
        }
        if (id.value().equals("timeline.group.create")
                && p instanceof OperationParameters.CreateGroupParameters cg
                && cg.members().size() < 2) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_PARAMETER, "group requires >=2 members");
        }
        if (id.value().equals("timeline.sync.create")
                && p instanceof OperationParameters.CreateSyncParameters cs
                && cs.endpointA().equals(cs.endpointB())) {
            throw new OperationResolutionException(OperationErrorCode.INVALID_PARAMETER, "sync endpoints must be distinct");
        }
    }
}
