package com.example.platform.operation.application;

import com.example.platform.operation.batch.BatchCommitResult;
import com.example.platform.operation.batch.BatchErrorCode;
import com.example.platform.operation.batch.BatchException;
import com.example.platform.operation.batch.BatchStepOutcome;
import com.example.platform.operation.batch.BatchTargetDomain;
import com.example.platform.operation.batch.OperationBatchContext;
import com.example.platform.operation.batch.OperationBatchDigest;
import com.example.platform.operation.batch.OperationBatchPlan;
import com.example.platform.operation.batch.OperationBatchPlanner;
import com.example.platform.operation.batch.OperationBatchRequest;
import com.example.platform.operation.batch.VersionedAggregateRef;
import com.example.platform.operation.operation.OperationInstance;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.operation.operation.OperationDefinitionId;
import com.example.platform.operation.operation.OperationParameters;
import com.example.platform.operation.operation.OperationRequest;
import com.example.platform.operation.operation.OperationRequestResolver;
import com.example.platform.operation.operation.OperationResolutionException;
import com.example.platform.operation.operation.OperationTarget;
import com.example.platform.operation.operation.OperationTargetRequest;
import com.example.platform.operation.plan.AuthorizationDecision;
import com.example.platform.operation.plan.OperationPlan;
import com.example.platform.operation.plan.OperationPlanner;
import com.example.platform.operation.plan.OperationPlanDigest;
import com.example.platform.operation.plan.PlannedChange;
import com.example.platform.operation.plan.PlanErrorCode;
import com.example.platform.operation.plan.PlanException;
import com.example.platform.timeline.api.composition.TimelineCanonicalRejectionException;
import com.example.platform.timeline.api.composition.TimelineSourceValidation;
import com.example.platform.timeline.api.composition.TimelineValidation;
import com.example.platform.timeline.api.revision.RevisionProvenance;
import com.example.platform.timeline.api.revision.TimelineMutationContext;
import com.example.platform.timeline.api.revision.TimelineRevisionCommandConflictException;
import com.example.platform.timeline.api.revision.TimelineShotLabelVersionConflictException;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineClipId;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TextElement;
import com.example.platform.timeline.canonical.SubtitleCueMotion;
import com.example.platform.timeline.canonical.SubtitleCueAnimation;
import com.example.platform.fonttext.typography.FontRational;
import com.example.platform.fonttext.typography.SubtitleFontRun;
import com.example.platform.fonttext.typography.SubtitleTextRange;
import com.example.platform.fonttext.text.TextRange;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import com.example.platform.timeline.canonicalmodel.TimelineDiagnostic;
import com.example.platform.timeline.canonicalmodel.TimelineValidationResult;
import com.example.platform.timeline.revisioncommand.RevisionRef;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.version.TimelineConflictException;
import com.example.platform.timeline.version.TimelineRevision;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Timeline implementation of the generic batch domain seam.
 *
 * <p>It reuses the existing Operation resolver/planner, the Timeline canonical
 * validator/source validator and the Timeline revision authority. It creates no
 * second commit path: every successful batch ends in exactly one
 * {@link TimelineRevisionCommands} command execution.
 */
@Service
public final class TimelineBatchTargetDomain implements BatchTargetDomain<TimelineDocument> {

    public static final String AGGREGATE_KIND = "TIMELINE";
    public static final String BATCH_COMMAND_DOMAIN = "OPERATION_BATCH";

    private final TimelineRevisionCommands revisions;
    private final TimelineRevisionQueries revisionQueries;
    private final TimelineSourceValidation sourceValidator;
    private final TimelineValidation timelineValidator;
    private final TimelineContentDigester digester = new TimelineContentDigester();
    private final OperationPlanner planner = new OperationPlanner();
    private final OperationBatchPlanner batchPlanner = new OperationBatchPlanner();

    private final com.example.platform.operation.operation.TextOperationPlanner.FontResolutionInput fonts;
    private final com.example.platform.artifact.app.ArtifactSourceFactsQuery sourceFacts;

    private final ShotDeliveryReview deliveries;

    public TimelineBatchTargetDomain(TimelineRevisionCommands revisions,
                                     TimelineRevisionQueries revisionQueries,
                                     TimelineSourceValidation sourceValidator,
                                     TimelineValidation timelineValidator,
                                     com.example.platform.operation.operation.TextOperationPlanner.FontResolutionInput fonts,
                                     com.example.platform.artifact.app.ArtifactSourceFactsQuery sourceFacts,
                                     ShotDeliveryReview deliveries) {
        this.deliveries = Objects.requireNonNull(deliveries, "deliveries");
        this.fonts = fonts;
        this.sourceFacts = sourceFacts;
        this.revisions = Objects.requireNonNull(revisions, "revisions");
        this.revisionQueries = Objects.requireNonNull(revisionQueries, "revisionQueries");
        this.sourceValidator = Objects.requireNonNull(sourceValidator, "sourceValidator");
        this.timelineValidator = Objects.requireNonNull(timelineValidator, "timelineValidator");
    }

    @Override
    public String aggregateKind() {
        return AGGREGATE_KIND;
    }

    @Override
    public TimelineDocument resolveBase(VersionedAggregateRef target, String baseRevisionId,
                                        String baseContentHash) {
        if (!AGGREGATE_KIND.equals(target.aggregateKind()) || !target.aggregateId().equals(target.projectId())) {
            throw new BatchException(BatchErrorCode.CROSS_AGGREGATE_BATCH_UNSUPPORTED, null,
                    "Timeline batch target must bind the project's timeline aggregate");
        }
        if (!RevisionRef.MAIN_REF.equals(target.refId())
                && revisions.findEditingRefHead(new RevisionRef(target.tenantId(), target.projectId(), target.refId())) == null) {
            throw new BatchException(BatchErrorCode.BASE_REVISION_NOT_FOUND, null,
                    "Editing branch not found in the target Timeline");
        }
        TimelineRevision revision = revisions.findById(target.tenantId(), baseRevisionId);
        if (revision == null || !target.projectId().equals(revision.productId())) {
            throw new BatchException(BatchErrorCode.BASE_REVISION_NOT_FOUND, null,
                    "base revision not found in the target Timeline");
        }
        String authoritativeHash = revision.semanticContext().timelineContentDigest();
        if (!authoritativeHash.equals(baseContentHash)) {
            throw new BatchException(BatchErrorCode.STALE_BASE_REVISION, null,
                    "base Timeline content hash mismatch");
        }
        return revisions.findPayloadDocument(target.tenantId(), baseRevisionId)
                .orElseThrow(() -> new BatchException(BatchErrorCode.BASE_REVISION_NOT_FOUND, null,
                        "base revision canonical payload unavailable"));
    }

    @Override
    public String digest(TimelineDocument state) {
        return digester.digest(state);
    }

    @Override
    public StepPlan<TimelineDocument> planStep(OperationBatchRequest batch, OperationRequest operation,
                                               TimelineDocument currentCandidate) {
        String projectId = batch.target().projectId();
        requireSameAggregate(operation, projectId);
        OperationInstance instance;
        try {
            instance = OperationRequestResolver.resolve(operation,
                    new OperationRequestResolver.OperationBaseContext(
                            batch.baseRevisionId(), batch.baseContentHash(), currentCandidate, projectId));
        } catch (OperationResolutionException resolution) {
            BatchErrorCode code = resolution.code()
                    == com.example.platform.operation.operation.OperationErrorCode.STALE_BASE_REVISION
                    ? BatchErrorCode.STALE_BASE_REVISION : BatchErrorCode.STEP_RESOLUTION_FAILED;
            throw new BatchException(code, null, resolution.getMessage(), resolution);
        } catch (IllegalArgumentException invalid) {
            throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                    invalid.getMessage(), invalid);
        }
        if (instance.parameters() instanceof OperationParameters.VideoTransformParameters transform
                && transform.transform().pivot() != null || instance.parameters() instanceof OperationParameters.PictureChannelsParameters
                || instance.parameters() instanceof OperationParameters.PictureLayerParameters) {
            var id = explicitClip(operation);
            boolean supported = currentCandidate.getTracks().stream()
                    .filter(track -> track.type() == com.example.platform.timeline.canonical.TrackType.VIDEO)
                    .flatMap(track -> track.clips().stream()).filter(clip -> clip.getClipId().equals(id))
                    .filter(clip -> "MEDIA_STREAM".equals(clip.getSourceKind()))
                    .flatMap(clip -> sourceFacts.findForSpatialEditing(batch.target().tenantId(), projectId,
                            new com.example.platform.shared.identity.ArtifactId(clip.getArtifactId()),
                            com.example.platform.shared.digest.ContentDigest.sha256(clip.getContentDigest())).stream()
                            .flatMap(facts -> facts.streams().stream()).filter(stream -> stream.streamId().equals(clip.getMediaStreamId())))
                    .anyMatch(com.example.platform.artifact.contract.ArtifactSourceFacts.Stream::editableDisplayGeometry);
            if (!supported) throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                    "Select a picture placement with verified display rotation and sample aspect. Import an upright master if the metadata is unsupported.");
        }
        if ((instance.parameters() instanceof OperationParameters.PictureChannelsParameters || instance.parameters() instanceof OperationParameters.PictureLayerParameters)
                && (!RevisionRef.MAIN_REF.equals(batch.target().refId()) || batch.operations().size() != 1 && !orderedPictureEdits(batch.operations()))) {
            throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null,
                    "On main, select explicit picture placements and order each placement’s transform, layer and channels once");
        }
        if (instance.parameters() instanceof OperationParameters.PasteClipsParameters paste) {
            validatePaste(batch, paste, currentCandidate);
        }
        if (instance.parameters() instanceof OperationParameters.RollCutParameters
                || instance.parameters() instanceof OperationParameters.SlideParameters) {
            String edit = instance.parameters() instanceof OperationParameters.SlideParameters ? "Slide" : "Roll";
            if (!RevisionRef.MAIN_REF.equals(batch.target().refId())) {
                throw new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null, edit + " requires the default editing branch");
            }
            if (batch.operations().size() != 1 && !validCutAnimation(batch.operations(), currentCandidate)) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null, edit + " cannot be combined with these steps");
            }
        }
        if (rippleDelete(operation) || instance.parameters() instanceof OperationParameters.OpacityParameters
                || instance.parameters() instanceof OperationParameters.PositionParameters
                || instance.parameters() instanceof OperationParameters.GainParameters
                || instance.parameters() instanceof OperationParameters.AudioFadeParameters
                || instance.parameters() instanceof OperationParameters.ScaleParameters
                || instance.parameters() instanceof OperationParameters.SlipParameters) {
            String edit = switch (instance.parameters()) {
                case OperationParameters.PositionParameters ignored -> "Position";
                case OperationParameters.GainParameters ignored -> "Gain keys";
                case OperationParameters.AudioFadeParameters ignored -> "Audio fades";
                case OperationParameters.ScaleParameters ignored -> "Scale";
                case OperationParameters.OpacityParameters ignored -> "Opacity";
                default -> rippleDelete(operation) ? "Ripple Delete" : "Slip";
            };
            if (!RevisionRef.MAIN_REF.equals(batch.target().refId())) {
                throw new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null,
                        edit + " is only available on the default editing branch");
            }
            if ((batch.operations().size() != 1 && !spatialPositionBatch(batch.operations()) && !validStillPhotoFraming(batch, currentCandidate)
                    && !validCutAnimation(batch.operations(), currentCandidate)
                    && !validMaskedCutAnimation(batch.operations(), currentCandidate))
                    || !(operation.target() instanceof com.example.platform.operation.operation.OperationTargetRequest.ClipSelectionTargetRequest request)
                    || !(request.selectionSpec() instanceof com.example.platform.timeline.semantics.selection.SelectionSpec.ExplicitObjectSelection selection)
                    || selection.clipIds().size() != 1) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null,
                        edit + " requires one explicitly selected clip and must be the only operation in its batch");
            }
        }
        boolean easedPhotoKeys = switch (instance.parameters()) {
            case OperationParameters.PositionParameters p -> p.keys().hasEasing();
            case OperationParameters.ScaleParameters p -> p.keys().hasEasing();
            default -> false;
        };
        if (easedPhotoKeys && !verifiedStillPhoto(batch, currentCandidate, explicitClip(operation))) {
            throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                    "Smoothstep position and scale intervals require a verified still photo");
        }
        if (instance.parameters() instanceof OperationParameters.MoveParameters
                && instance.target() instanceof OperationTarget.ResolvedClipScopeTarget clips
                && clips.resolvedScope().resolvedClipIds().size() > 1) {
            if (!multiMove(operation)) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null, "Multi-clip move requires an explicit selection");
            }
            if (!RevisionRef.MAIN_REF.equals(batch.target().refId())) {
                throw new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null, "Multi-clip move is only available on the default editing branch");
            }
            if (batch.operations().size() != 1) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null, "Multi-clip move must be the only operation in its batch");
            }
        }
        TextElement namedCue = null;
        if (operation.parameters() instanceof OperationParameters.SubtitleCueParameters
                || operation.parameters() instanceof OperationParameters.RemoveSubtitleCueParameters) {
            if (batch.operations().size() != 1) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null, "Submit the complete subtitle edit as one operation");
            }
            if (!RevisionRef.MAIN_REF.equals(batch.target().refId())) {
                if (!(instance.parameters() instanceof OperationParameters.SubtitleCueParameters set)) {
                    throw namedSubtitleScope();
                }
                namedCue = requireNamedSubtitleText(currentCandidate, set);
            }
        }
        var crossfadeDefinitions = List.of(
                com.example.platform.operation.operation.OperationDefinition.V3.CREATE_AUDIO_CROSSFADE.definitionId(),
                com.example.platform.operation.operation.OperationDefinition.V3.UPDATE_AUDIO_CROSSFADE.definitionId(),
                com.example.platform.operation.operation.OperationDefinition.V3.DELETE_AUDIO_CROSSFADE.definitionId());
        if (crossfadeDefinitions.contains(instance.definitionId())) {
            if (!RevisionRef.MAIN_REF.equals(batch.target().refId())) {
                throw new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null,
                        "Audio crossfade is only available on the default editing branch");
            }
            if (batch.operations().size() != 1) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null,
                        "Edit one audio crossfade per confirmation");
            }
        }
        if (instance.parameters() instanceof OperationParameters.ReplaceShotRenditionParameters shot) {
            if (!(operation.target() instanceof com.example.platform.operation.operation.OperationTargetRequest.ClipSelectionTargetRequest selection)
                    || !(selection.selectionSpec() instanceof com.example.platform.timeline.semantics.selection.SelectionSpec.ExplicitObjectSelection clips)
                    || clips.clipIds().size() != 1 || selection.expansionPolicy() != com.example.platform.timeline.semantics.selection.SelectionSpec.ExpansionPolicy.EXACT) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Select one exact shot placement");
            }
            var id = clips.clipIds().getFirst();
            var clip = currentCandidate.getTracks().stream().flatMap(track -> track.clips().stream())
                    .filter(c -> c.getClipId().equals(id)).findFirst().orElseThrow(() ->
                            new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Shot placement is unavailable"));
            var tenant = batch.target().tenantId();
            if (shot.deliveryRunId() != null && !deliveries.matches(tenant, projectId, id.value(), shot)) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "The delivery does not propose this placement and these picture pins");
            }
            var from = new com.example.platform.shared.identity.ArtifactId(shot.fromArtifactId());
            var to = new com.example.platform.shared.identity.ArtifactId(shot.artifactId());
            var fromDigest = com.example.platform.shared.digest.ContentDigest.sha256(shot.fromContentDigest());
            var toDigest = com.example.platform.shared.digest.ContentDigest.sha256(shot.contentDigest());
            if ((clip.getTransform().pivot() != null || com.example.platform.timeline.semantics.effect.PictureAnimation
                    .forClip(currentCandidate.getAutomations(), clip).isPresent())
                    && sourceFacts.findForSpatialEditing(tenant, projectId, to, toDigest).stream().flatMap(f -> f.streams().stream())
                    .filter(stream -> stream.streamId().equals(shot.mediaStreamId())).noneMatch(com.example.platform.artifact.contract.ArtifactSourceFacts.Stream::editableDisplayGeometry)) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Animated picture replacement requires a verified upright square-pixel source");
            }
            var origin = shot.sourceOrigin() == null ? com.example.platform.shared.time.MediaTime.ZERO
                    : com.example.platform.shared.time.MediaTime.parse(shot.sourceOrigin());
            var picture = PictureSourceRequirement.resolve(currentCandidate, clip).required();
            var start = picture.start();
            var end = picture.end();
            if (start.compareTo(origin) < 0) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Placement starts before the delivered source interval");
            }
            if (shot.sourceOrigin() == null) {
                var rendition = sourceFacts.shotRendition(tenant, projectId, to, toDigest);
                var targetVersion = shot.targetShotVersion() == null ? shot.shotVersion() : shot.targetShotVersion();
                if (rendition.isEmpty() || !rendition.get().shotVersion().equals(targetVersion)
                        || sourceFacts.shotRendition(tenant, projectId, from, fromDigest)
                                .filter(r -> r.shotVersion().equals(shot.shotVersion())
                                        && r.shotId().equals(rendition.get().shotId())).isEmpty()) {
                    throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Both versions must match the same shot and their source pins");
                }
                if (end.compareTo(com.example.platform.shared.time.MediaTime.parse(rendition.get().duration())) > 0) {
                    throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Placement exceeds the shot-local interval");
                }
            }
            var facts = sourceFacts.findForVideoPlayback(tenant, projectId, to, toDigest).orElseThrow(() ->
                    new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Picture source unavailable"));
            facts.videoIssue(shot.mediaStreamId(), start.subtract(origin), end.subtract(origin), false).ifPresent(issue -> {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, issue.message());
            });
        }
        if (instance.parameters() instanceof OperationParameters.ReplaceVoiceoverParameters replacement) {
            if (batch.operations().size() != 1) {
                throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null,
                        "Replace one voiceover per confirmation");
            }
            var source = sourceFacts.find(batch.target().tenantId(), projectId, replacement.artifactId(), replacement.contentDigest());
            var audio = source.stream().flatMap(facts -> facts.streams().stream())
                    .filter(stream -> stream.kind() == com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.AUDIO)
                    .toList();
            if (audio.size() != 1 || !audio.getFirst().streamId().equals(replacement.streamId().value())) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "Select the single supported audio stream from an authorized source version in this project");
            }
        }
        validateSource(instance, batch, currentCandidate, projectId);
        OperationPlan plan;
        try {
            if (instance.parameters() instanceof OperationParameters.SubtitleCueParameters cue && cue.motion().animation() != null) {
                var saved = requireSubtitleAnimationTarget(batch.target().refId(), currentCandidate, cue);
                var animation = cue.motion().animation();
                plan = subtitleAnimationPlan(instance, currentCandidate, currentCandidate, saved, animation.active() ? animation : null);
            } else if (instance.parameters() instanceof OperationParameters.RestoreRevisionParameters restore) {
                if (batch.operations().size() != 1) {
                    throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null,
                            "Restore requires a single-operation batch");
                }
                if (!RevisionRef.MAIN_REF.equals(batch.target().refId())) {
                    requireEditingBranchHistory(batch, restore.sourceRevisionId());
                }
                var base = requireRestoreRevision(batch, batch.baseRevisionId());
                var source = requireRestoreRevision(batch, restore.sourceRevisionId());
                plan = planner.planRestore(instance, source.document(), base.semanticDigest(), source.semanticDigest());
            } else if (namedCue != null && instance.parameters() instanceof OperationParameters.SubtitleCueParameters set) {
                var span = SubtitleTextEditSpan.between(namedCue.styledText().content().value(), set.text());
                plan = planner.planNamedSubtitleText(instance, currentCandidate, namedCue,
                        TextRange.of(span.prefix(), span.suffixStart()));
            } else if (instance.parameters() instanceof OperationParameters.AddMediaClipParameters add) {
                var fit=SourcePlacementGeometry.initial(sourceFacts,batch.target().tenantId(),projectId,add,currentCandidate);
                plan=planner.planWithInitialTransform(instance,batch.baseRevisionId(),currentCandidate,fit);
            } else {
                plan = planner.plan(instance, batch.baseRevisionId(), currentCandidate, fonts);
            }
            if (instance.parameters() instanceof OperationParameters.SubtitleCueParameters cue && cue.motion().animation() == null) {
                // Existing cue edits omit the new field. Keep it pinned, including after a text-only edit.
                var oldAnimation = currentCandidate.getTextElements().stream()
                        .filter(e -> e.id().value().equals(cue.cueId()) && e.subtitleCue() != null)
                        .map(e -> e.subtitleCue().animation()).filter(Objects::nonNull).findFirst().orElse(null);
                if (oldAnimation != null) {
                    var edited = findSubtitle(plan.candidateTimeline(), cue.cueId());
                    if (!oldAnimation.equals(edited.subtitleCue().animation())) {
                        plan = subtitleAnimationPlan(instance, currentCandidate, plan.candidateTimeline(), edited, oldAnimation);
                    }
                }
            }
        } catch (PlanException failure) {
            throw new BatchException(BatchErrorCode.STEP_PLAN_FAILED, null,
                    failure.getMessage(), failure);
        }
        if (instance.parameters() instanceof OperationParameters.ReplacePictureSourceParameters edit) {
            var id = explicitClip(operation);
            var doc = plan.candidateTimeline();
            var clip = doc.getTracks().stream().flatMap(t -> t.clips().stream()).filter(c -> c.getClipId().equals(id)).findFirst().orElseThrow();
            var pin = edit.picture();
            var artifact = new com.example.platform.shared.identity.ArtifactId(pin.artifactId());
            var digest = com.example.platform.shared.digest.ContentDigest.sha256(pin.contentDigest());
            var facts = sourceFacts.findForVideoPlayback(batch.target().tenantId(),projectId,artifact,digest)
                    .orElseThrow(() -> new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED,null,"Pinned source unavailable"));
            var picture = facts.streams().stream().filter(s -> s.streamId().equals(pin.mediaStreamId()) && s.kind() == com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.VIDEO).findFirst()
                    .orElseThrow(() -> new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED,null,"Choose a verified picture"));
            if ((clip.getTransform().pivot()!=null || com.example.platform.timeline.semantics.effect.PictureAnimation.forClip(doc.getAutomations(),clip).isPresent())
                    && !picture.editableDisplayGeometry()) throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED,null,"Replacement lacks verified display geometry");
            // Verified stills use the platform holding interval. Never seek into a synthetic source clock.
            if (picture.stillImage() && clip.getTrimStart().compareTo(MediaTime.ZERO) != 0)
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED,null,"Start a still hold at zero");
            var range = PictureSourceRequirement.resolve(doc,clip).required();
            facts.videoIssue(picture.streamId(),range.start(),range.end(),false).ifPresent(issue -> {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED,null,issue.message());
            });
        }
        validateReviewedSplit(batch, operation, currentCandidate, plan);
        if (namedCue != null) {
            var edited = findSubtitle(plan.candidateTimeline(), namedCue.id().value());
            if (!namedCue.frame().equals(edited.frame()) || !namedCue.fallbackPolicy().equals(edited.fallbackPolicy())
                    || !namedCue.resolvedFontRuns().equals(edited.resolvedFontRuns())
                    || !namedCue.styledText().paragraphStyle().equals(edited.styledText().paragraphStyle())
                    || !namedCue.styledText().semanticRuns().equals(edited.styledText().semanticRuns())) {
                throw namedSubtitleScope();
            }
        }
        if (instance.parameters() instanceof OperationParameters.SlideParameters slide) {
            validateMediaRanges(batch, plan.candidateTimeline(), slide.trackId(),
                    List.of(slide.leftClipId(), slide.middleClipId(), slide.rightClipId()), "Slide", true);
        }
        if (instance.parameters() instanceof OperationParameters.RollCutParameters roll) {
            validateMediaRanges(batch, plan.candidateTimeline(), roll.trackId(), List.of(roll.leftClipId(), roll.rightClipId()), "Roll", false);
        }
        if (instance.parameters() instanceof OperationParameters.SlipParameters
                && instance.target() instanceof OperationTarget.ResolvedClipScopeTarget scope) {
            var ids = scope.resolvedScope().resolvedClipIds();
            var track = plan.candidateTimeline().getTracks().stream()
                    .filter(t -> t.clips().stream().anyMatch(c -> c.getClipId().equals(ids.getFirst())))
                    .findFirst().orElseThrow();
            validateMediaRanges(batch, plan.candidateTimeline(), track.trackId(), ids, "Slip", true);
        }
        if (instance.parameters() instanceof OperationParameters.ReplaceVoiceoverParameters
                && instance.target() instanceof OperationTarget.ResolvedClipScopeTarget scope) {
            var ids = scope.resolvedScope().resolvedClipIds();
            var track = plan.candidateTimeline().getTracks().stream()
                    .filter(t -> t.clips().stream().anyMatch(c -> c.getClipId().equals(ids.getFirst())))
                    .findFirst().orElseThrow();
            validateMediaRanges(batch, plan.candidateTimeline(), track.trackId(), ids, "Replace voiceover", false);
            // The final validator also checks the extended range of any existing outgoing crossfade.
        }
        return new StepPlan<>(plan.candidateTimeline(), instance.parameterDigest(),
                targetIdentity(plan.sourceInstance().target()), plan.planDigest(), plan.plannedChanges().stream()
                        .map(change -> new com.example.platform.operation.batch.BatchStepDescriptor.Change(
                                com.example.platform.operation.plan.OperationPlanDigest.changeKey(change), change.primary()))
                        .toList(), instance.parameters() instanceof OperationParameters.RestoreRevisionParameters
                                ? plan.noOp() : null);
    }

    java.util.Optional<TimelineDocument> completedBatchDocument(OperationBatchRequest request, OperationBatchContext context) {
        var target = request.target();
        var ref = new RevisionRef(target.tenantId(), target.projectId(), target.refId());
        return revisions.completedCommand(ref, context.applyCommandId(), BATCH_COMMAND_DOMAIN,
                        request.baseRevisionId(), context.expectedBatchDigest())
                .map(receipt -> {
                    // Only a scoped completed NO_OP can reuse the unchanged base for old defaults.
                    String id = receipt.revisionId() == null ? receipt.parentRevisionId() : receipt.revisionId();
                    return requireRestoreRevision(request, id).document();
                });
    }

    private void requireEditingBranchHistory(OperationBatchRequest batch, String sourceRevisionId) {
        // Verify every traversed edge from the immutable CAS base. A prior restore
        // is not itself proof of a supported edit: also verify the edges it traversed.
        // This includes restores saved before this guard and keeps exact replay deterministic.
        var seen = new HashSet<String>();
        var required = new HashSet<String>();
        required.add(sourceRevisionId);
        var target = batch.target();
        var ref = new RevisionRef(target.tenantId(), target.projectId(), target.refId());
        for (String id = batch.baseRevisionId(); id != null && seen.add(id);) {
            required.remove(id);
            if (required.isEmpty() && !id.equals(batch.baseRevisionId())) return;
            if (required.isEmpty()) break; // No confirmed action to undo or redo.
            var revision = revisionQueries.findById(target.projectId(), target.tenantId(), id).orElse(null);
            if (revision == null) break;
            var step = BatchCommitProvenance.readSingleStep(revision.changeSummaryJson()).orElse(null);
            if (step == null || !step.baseRevisionId().equals(revision.parentRevisionId())
                    || !step.finalCandidateHash().equals(revision.contentHash())
                    || !id.equals(revisions.completedCommand(ref, step.batchId(), BATCH_COMMAND_DOMAIN,
                            step.baseRevisionId(), step.batchDigest())
                            .map(TimelineRevisionCommands.RevisionWriteResult::revisionId).orElse(null))) break;
            var restore = OperationDefinition.V3.RESTORE_REVISION;
            if (step.restoredFrom() == null && (matches(step, OperationDefinition.V3.REPLACE_VOICEOVER)
                    || matches(step, OperationDefinition.V3.SET_SUBTITLE_CUE))) {
                id = revision.parentRevisionId();
                continue;
            }
            if (!matches(step, restore)
                    || step.restoredFrom() == null || seen.contains(step.restoredFrom())) break;
            required.add(step.restoredFrom());
            id = revision.parentRevisionId();
        }
        throw new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null,
                "Named-branch Undo/Redo can only traverse confirmed voiceover and subtitle text edits on that branch");
    }

    private static boolean matches(BatchCommitProvenance.CommittedStep step, OperationDefinition definition) {
        return step.definitionId().equals(definition.definitionId().value())
                && step.version().equals(definition.version().toString());
    }

    private static BatchException namedSubtitleScope() {
        return new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null,
                "On a named branch, only the text of one existing subtitle cue can be changed");
    }

    static TextElement requireSubtitleAnimationTarget(String ref, TimelineDocument base,
            OperationParameters.SubtitleCueParameters cue) {
        if (!RevisionRef.MAIN_REF.equals(ref)) throw namedSubtitleScope();
        var saved = base.getTextElements().stream().filter(e -> e.id().value().equals(cue.cueId()) && e.subtitleCue() != null)
                .findFirst().orElseThrow(() -> new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "Select a saved subtitle cue to animate"));
        var old = saved.subtitleCue();
        var input = cue.motion();
        var start = fontTime(saved.start());
        if (!start.equals(cue.start()) || !start.add(fontTime(saved.duration())).equals(cue.end())
                || !saved.styledText().content().value().equals(cue.text())
                || !saved.frame().widthConstraint().equals(FontRational.whole(cue.width()))
                || !saved.styledText().styleRuns().getFirst().style().fontSize().value().equals(FontRational.whole(cue.fontSize()))
                || (!cue.useDefault() && !old.effectiveFontProfile().equals(input.effectiveFontProfile()))
                || !old.keys().equals(input.keys())
                || (cue.fontRunsSupplied() && !old.fontRuns().equals(input.fontRuns()))
                || (cue.decorationSupplied() && !Objects.equals(old.decoration(), input.decoration()))
                || (cue.fadeIntent() != OperationParameters.SubtitleCueParameters.FadeIntent.PRESERVE
                    && !Objects.equals(old.selectedTextFade(), input.selectedTextFade()))) {
            throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                    "Save other subtitle changes separately before editing entrance or exit animation");
        }
        return saved;
    }

    private static MediaTime fontTime(FontRational time) {
        return MediaTime.ofRational(time.numerator().longValueExact(), time.denominator().longValueExact());
    }

    private OperationPlan subtitleAnimationPlan(OperationInstance instance, TimelineDocument base,
            TimelineDocument document, TextElement cue, SubtitleCueAnimation animation) {
        try {
            if (animation != null) animation.requireInside(fontTime(cue.duration()));
        } catch (IllegalArgumentException invalid) {
            throw new PlanException(PlanErrorCode.INVALID_PLAN, invalid.getMessage());
        }
        var updated = new TextElement(cue.id(), cue.start(), cue.duration(), cue.styledText(), cue.frame(),
                cue.fallbackPolicy(), cue.resolvedFontRuns(), cue.subtitleCue().withAnimation(animation));
        var elements = document.getTextElements().stream().map(e -> e.id().equals(cue.id()) ? updated : e).toList();
        var candidate = new TimelineDocument(document.getSchemaVersion(), document.getTracks(), document.getMetadata(),
                document.getAudioMix(), document.getSemanticRelationships(), elements, document.getTransitions(), document.getAutomations());
        var candidateHash = digester.digest(candidate);
        boolean noOp = candidateHash.equals(digester.digest(base));
        List<PlannedChange> changes = noOp ? List.of() : List.of(new PlannedChange.TextElementReplaced(cue.id()));
        var digest = OperationPlanDigest.compute(instance.baseRevisionId(), instance.baseContentHash(), instance.definitionId().value(),
                instance.version().toString(), instance.parameterDigest(), List.of(targetIdentity(instance.target())),
                OperationPlanDigest.changeKeys(changes), candidateHash);
        return new OperationPlan(OperationPlan.FORMAT_VERSION, instance.baseRevisionId(), instance.baseContentHash(), instance,
                changes, candidate, candidateHash, true, digest, noOp, false);
    }

    private static TextElement findSubtitle(TimelineDocument base, String cue) {
        return base.getTextElements().stream().filter(e -> cue.equals(e.id().value()) && e.subtitleCue() != null)
                .findFirst().orElseThrow(TimelineBatchTargetDomain::namedSubtitleScope);
    }

    static TextElement requireNamedSubtitleText(TimelineDocument base, OperationParameters.SubtitleCueParameters set) {
        var saved = findSubtitle(base, set.cueId());
        var motion = saved.subtitleCue();
        var submitted = set.motion();
        var start = MediaTime.ofRational(saved.start().numerator().longValueExact(), saved.start().denominator().longValueExact());
        var duration = MediaTime.ofRational(saved.duration().numerator().longValueExact(), saved.duration().denominator().longValueExact());
        if (!start.equals(set.start()) || !start.add(duration).equals(set.end())
                || !FontRational.whole(set.width()).equals(saved.frame().widthConstraint())
                || saved.styledText().styleRuns().isEmpty()
                || !FontRational.whole(set.fontSize()).equals(saved.styledText().styleRuns().getFirst().style().fontSize().value())
                || (!set.useDefault() && !motion.effectiveFontProfile().equals(submitted.effectiveFontProfile()))
                || !motion.keys().equals(submitted.keys())
                || (set.decorationSupplied() && !Objects.equals(motion.decoration(), submitted.decoration()))) {
            throw namedSubtitleScope();
        }
        var before = saved.styledText().content().value();
        var change = SubtitleTextEditSpan.between(before, set.text());
        var fonts = new ArrayList<SubtitleFontRun>();
        for (var run : motion.fontRuns()) {
            var mapped = change.retain(run.start(), run.end());
            fonts.add(new SubtitleFontRun(mapped.start(), mapped.end(), run.fontProfile()));
        }
        var fade = motion.selectedTextFade();
        SubtitleCueMotion.SelectedTextFade expectedFade = null;
        if (fade != null) {
            var mapped = change.retain(fade.start(), fade.end());
            expectedFade = new SubtitleCueMotion.SelectedTextFade(mapped.start(), mapped.end(), fade.time(), fade.duration());
        }
        boolean implicitSavedFade = before.equals(set.text())
                && set.fadeIntent() == OperationParameters.SubtitleCueParameters.FadeIntent.PRESERVE;
        if (!fonts.equals(submitted.fontRuns())
                || (!implicitSavedFade && !Objects.equals(expectedFade, submitted.selectedTextFade()))) {
            throw SubtitleTextEditSpan.styledConflict();
        }
        return saved;
    }

    /** The same contiguous grapheme edit as the editor fallback, without trusting an input span. */
    private record SubtitleTextEditSpan(int prefix, int suffixStart, int delta) {
        private static final Pattern GRAPHEME = Pattern.compile("\\X");

        static SubtitleTextEditSpan between(String before, String after) {
            var old = GRAPHEME.matcher(before).results().map(MatchResult::group).toList();
            var next = GRAPHEME.matcher(after).results().map(MatchResult::group).toList();
            int first = 0, last = 0;
            int shared = Math.min(old.size(), next.size());
            while (first < shared && old.get(first).equals(next.get(first))) first++;
            while (last < shared && old.get(old.size() - last - 1).equals(next.get(next.size() - last - 1))) last++;
            // If repeated text permits multiple equally small replacements, only the
            // prefix and suffix shared by all such replacements have proven identity.
            int retained = Math.min(shared, first + last);
            int left = old.subList(0, retained - last).stream().mapToInt(g -> g.codePointCount(0, g.length())).sum();
            int right = old.subList(old.size() - (retained - first), old.size()).stream()
                    .mapToInt(g -> g.codePointCount(0, g.length())).sum();
            int oldLength = before.codePointCount(0, before.length());
            if (before.equals(after)) return new SubtitleTextEditSpan(oldLength, oldLength, 0);
            return new SubtitleTextEditSpan(left, oldLength - right, after.codePointCount(0, after.length()) - oldLength);
        }

        SubtitleTextRange retain(int start, int end) {
            if (end <= prefix) return new SubtitleTextRange(start, end);
            if (start >= suffixStart) return new SubtitleTextRange(start + delta, end + delta);
            throw styledConflict();
        }

        private static BatchException styledConflict() {
            return new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null,
                    "Translation would change an inline font range or selected-text fade. Keep that styled text intact.");
        }
    }

    private TimelineRevisionCommands.RestoreSource requireRestoreRevision(OperationBatchRequest batch, String revisionId) {
        return revisions.findRestoreSource(batch.target().projectId(), batch.target().tenantId(), revisionId)
                .orElseThrow(() -> new BatchException(BatchErrorCode.BASE_REVISION_NOT_FOUND, null,
                        "Revision not found in the target Timeline"));
    }

    @Override
    public void validateStep(int index, TimelineDocument candidate, OperationBatchRequest batch) {
        TimelineValidationResult result = timelineValidator.validateDocument(
                batch.target().projectId(), candidate);
        if (result.hasFatalErrors()) {
            throw new BatchException(BatchErrorCode.STEP_VALIDATION_FAILED, index,
                    "candidate rejected at step " + index + ": " + diagnostics(result));
        }
    }

    private static boolean multiMove(OperationRequest operation) {
        return operation.parameters() instanceof OperationParameters.MoveParameters
                && operation.target() instanceof com.example.platform.operation.operation.OperationTargetRequest.ClipSelectionTargetRequest request
                && request.selectionSpec() instanceof com.example.platform.timeline.semantics.selection.SelectionSpec.ExplicitObjectSelection selection
                && selection.clipIds().size() > 1;
    }

    private static boolean rippleDelete(OperationRequest operation) {
        return operation.definitionId().equals(
                com.example.platform.operation.operation.OperationDefinition.V3.RIPPLE_DELETE.definitionId());
    }

    private static String videoTransitionCreateId(OperationRequest operation) {
        return switch (operation.parameters()) {
            case OperationParameters.TransitionCreateParameters p ->
                    operation.definitionId().equals(OperationDefinition.V3.CREATE_CROSS_DISSOLVE.definitionId())
                            || operation.definitionId().equals(OperationDefinition.V3.CREATE_WIPE.definitionId())
                            ? p.transitionId() : null;
            case OperationParameters.HorizontalWipeCreateParameters p -> p.transitionId();
            case OperationParameters.VerticalWipeCreateParameters p -> p.transitionId();
            case OperationParameters.EasingWipeCreateParameters p -> p.transitionId();
            case OperationParameters.HorizontalPushCreateParameters p -> p.transitionId();
            case OperationParameters.VerticalPushCreateParameters p -> p.transitionId();
            default -> null;
        };
    }

    private record ReplacementAnchor(CanonicalTransition transition, SharedCut cut) {}
    private record TransitionIntent(Map<String, ReplacementAnchor> replacements,
                                    List<OperationRequest> effectPolicyOperations) {}

    // Classify lifetimes on the pinned base, in submitted order. The reduced list
    // is only for deciding whether to preserve the base Effect reference. Every
    // submitted operation still runs through the planner, validation and digest.
    private TransitionIntent transitionIntent(OperationBatchRequest batch, TimelineDocument candidate) {
        var operations = batch.operations();
        if (operations.stream().noneMatch(op -> op.parameters() instanceof OperationParameters.TransitionDeleteParameters)
                || operations.stream().noneMatch(op -> videoTransitionCreateId(op) != null)) {
            return new TransitionIntent(Map.of(), operations);
        }
        var base = resolveBase(batch.target(), batch.baseRevisionId(), batch.baseContentHash());
        var baseIds = new HashSet<String>();
        base.getTransitions().forEach(t -> baseIds.add(t.transitionId()));
        var lastBaselineDelete = new HashMap<String, Integer>();
        var recreatedBaseline = new LinkedHashSet<String>();
        var temporaryLifetimes = new HashMap<String, List<Integer>>();
        var closedLifetimeSteps = new BitSet(operations.size());
        for (int index = 0; index < operations.size(); index++) {
            var operation = operations.get(index);
            String createId = videoTransitionCreateId(operation);
            if (operation.parameters() instanceof OperationParameters.TransitionDeleteParameters delete) {
                String id = delete.transitionId();
                if (baseIds.contains(id)) {
                    lastBaselineDelete.put(id, index);
                } else {
                    var lifetime = temporaryLifetimes.remove(id);
                    if (lifetime != null) {
                        lifetime.forEach(closedLifetimeSteps::set);
                        closedLifetimeSteps.set(index);
                    }
                }
            } else if (createId != null) {
                String id = createId;
                if (lastBaselineDelete.containsKey(id)) {
                    recreatedBaseline.add(id);
                } else if (!baseIds.contains(id)) {
                    temporaryLifetimes.put(id, new ArrayList<>(List.of(index)));
                }
            } else if (operation.target() instanceof com.example.platform.operation.operation.OperationTargetRequest.TransitionTargetRequest target) {
                var lifetime = temporaryLifetimes.get(target.transitionId());
                if (lifetime != null) lifetime.add(index);
            }
        }
        var finalIds = new HashSet<String>();
        candidate.getTransitions().forEach(t -> finalIds.add(t.transitionId()));
        var replacements = new LinkedHashMap<String, ReplacementAnchor>();
        var terminalDeletes = new HashMap<String, Integer>();
        for (String id : recreatedBaseline) {
            if (finalIds.contains(id)) {
                var prior = sharedVideoTransition(base, id);
                replacements.put(id, new ReplacementAnchor(prior, sharedCut(base, prior)));
            } else {
                // For effect preservation this lifecycle is just a deletion,
                // regardless of how often the baseline ID was recreated.
                terminalDeletes.put(id, lastBaselineDelete.get(id));
            }
        }
        var remaining = new ArrayList<OperationRequest>(operations.size());
        for (int index = 0; index < operations.size(); index++) {
            var operation = operations.get(index);
            String id = operation.target() instanceof com.example.platform.operation.operation.OperationTargetRequest.TransitionTargetRequest target
                    ? target.transitionId() : videoTransitionCreateId(operation);
            Integer terminalDelete = terminalDeletes.get(id);
            if (!closedLifetimeSteps.get(index) && (terminalDelete == null || terminalDelete == index)) {
                remaining.add(operation);
            }
        }
        return new TransitionIntent(replacements, remaining);
    }

    private static boolean transitionPasteBatch(TransitionIntent intent) {
        var operations = intent.effectPolicyOperations();
        return !operations.isEmpty() && operations.stream().allMatch(operation -> videoTransitionCreateId(operation) != null
                || operation.parameters() instanceof OperationParameters.TransitionDeleteParameters delete
                        && intent.replacements().containsKey(delete.transitionId()));
    }

    private static CanonicalTransition sharedVideoTransition(TimelineDocument timeline, String id) {
        return timeline.getTransitions().stream()
                .filter(t -> t.transitionId().equals(id) && t.isVideoTransition() && t.usesOutgoingHandle())
                .findFirst().orElseThrow(TimelineBatchTargetDomain::replacementScope);
    }

    private record SharedCut(String track, MediaTime time) {}

    private static SharedCut sharedCut(TimelineDocument timeline, CanonicalTransition transition) {
        for (var track : timeline.getTracks()) {
            for (var clip : track.clips()) {
                if (clip.getClipId().value().equals(transition.outgoingClipId())) {
                    return new SharedCut(track.trackId(), clip.getEndTime());
                }
            }
        }
        throw replacementScope();
    }

    private static BatchException replacementScope() {
        return new BatchException(BatchErrorCode.FINAL_VALIDATION_FAILED, null,
                "A video transition replacement must stay on its original shared cut");
    }

    private static final Set<OperationDefinitionId> VIDEO_TRANSITION_DELETES = Set.of(
            OperationDefinition.V3.DELETE_CROSS_DISSOLVE.definitionId(), OperationDefinition.V3.DELETE_WIPE.definitionId(),
            OperationDefinition.V3.DELETE_HORIZONTAL_WIPE.definitionId(), OperationDefinition.V3.DELETE_VERTICAL_WIPE.definitionId(),
            OperationDefinition.V3.DELETE_EASING_WIPE.definitionId(), OperationDefinition.V3.DELETE_HORIZONTAL_PUSH.definitionId(),
            OperationDefinition.V3.DELETE_VERTICAL_PUSH.definitionId());

    private static boolean videoTransitionRemovalBatch(List<OperationRequest> operations) {
        return !operations.isEmpty() && operations.stream().allMatch(operation ->
                operation.parameters() instanceof OperationParameters.TransitionDeleteParameters
                        && VIDEO_TRANSITION_DELETES.contains(operation.definitionId()));
    }

    private static boolean preservesParentEffects(TransitionIntent intent) {
        var operations = intent.effectPolicyOperations();
        return transitionPasteBatch(intent) || videoTransitionRemovalBatch(operations)
                || cutAnimationTarget(operations) != null || maskedCutAnimation(operations) != null
                || pictureWithFraming(operations) || orderedPictureEdits(operations) || spatialPositionBatch(operations) || photoFramingTarget(operations) != null || operations.size() == 1 && (operations.getFirst().parameters()
                instanceof OperationParameters.TrimParameters
                || operations.getFirst().parameters() instanceof OperationParameters.VideoTransformParameters
                || operations.getFirst().parameters() instanceof OperationParameters.TransitionCreateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.TransitionUpdateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.HorizontalWipeCreateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.HorizontalWipeUpdateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.VerticalWipeCreateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.VerticalWipeUpdateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.EasingWipeCreateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.EasingWipeUpdateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.HorizontalPushCreateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.HorizontalPushUpdateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.VerticalPushCreateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.VerticalPushUpdateParameters
                || operations.getFirst().parameters() instanceof OperationParameters.TransitionDeleteParameters
                || operations.getFirst().parameters() instanceof OperationParameters.PasteClipsParameters
                || operations.getFirst().parameters() instanceof OperationParameters.SlideParameters
                || operations.getFirst().parameters() instanceof OperationParameters.OpacityParameters
                || operations.getFirst().parameters() instanceof OperationParameters.SubtitleCueParameters
                || operations.getFirst().parameters() instanceof OperationParameters.RemoveSubtitleCueParameters
                || operations.getFirst().parameters() instanceof OperationParameters.PositionParameters
                || operations.getFirst().parameters() instanceof OperationParameters.GainParameters
                || operations.getFirst().parameters() instanceof OperationParameters.AudioFadeParameters
                || operations.getFirst().parameters() instanceof OperationParameters.PictureLayerParameters
                || operations.getFirst().parameters() instanceof OperationParameters.PictureChannelsParameters
                || operations.getFirst().parameters() instanceof OperationParameters.ScaleParameters
                || operations.getFirst().parameters() instanceof OperationParameters.ReplacePictureSourceParameters
                || operations.getFirst().parameters() instanceof OperationParameters.ReplaceShotRenditionParameters
                || operations.getFirst().parameters() instanceof OperationParameters.ReplaceVoiceoverParameters
                || operations.getFirst().parameters() instanceof OperationParameters.SlipParameters
                || operations.getFirst().parameters() instanceof OperationParameters.RollCutParameters
                || multiMove(operations.getFirst()) || rippleDelete(operations.getFirst()));
    }

    private void validatePaste(OperationBatchRequest batch, OperationParameters.PasteClipsParameters paste,
                               TimelineDocument candidate) {
        var target = batch.target();
        if (!RevisionRef.MAIN_REF.equals(target.refId())) {
            throw new BatchException(BatchErrorCode.REF_NOT_SUPPORTED, null, "Paste is only available on the default editing branch");
        }
        if (batch.operations().size() != 1) {
            throw new BatchException(BatchErrorCode.UNSUPPORTED_BATCH_OPERATION, null, "Paste must be the only operation in its batch");
        }
        try {
            revisions.validatePasteSources(new RevisionRef(target.tenantId(), target.projectId(), target.refId()),
                    batch.baseRevisionId(), paste.sourceClipIds());
        } catch (IllegalArgumentException invalid) {
            throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, invalid.getMessage(), invalid);
        }
        validateMediaRanges(batch, candidate, paste.trackId(), paste.sourceClipIds(), "Paste", false);
    }

    private void validateMediaRanges(OperationBatchRequest batch, TimelineDocument candidate, String trackId,
                                     List<TimelineClipId> ids, String operation, boolean checkEmbeddedAudio) {
        validateMediaRanges(batch, candidate, trackId, ids, operation, checkEmbeddedAudio, null);
    }

    private void validateMediaRanges(OperationBatchRequest batch, TimelineDocument candidate, String trackId,
            List<TimelineClipId> ids, String operation, boolean checkEmbeddedAudio,
            com.example.platform.timeline.canonicalmodel.CanonicalTransition transition) {
        var target = batch.target();
        try {
            var track = candidate.getTracks().stream().filter(t -> t.trackId().equals(trackId)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(operation + " track not found"));
            var clips = track.clips().stream().collect(java.util.stream.Collectors.toMap(
                    com.example.platform.timeline.canonical.TimelineClip::getClipId, clip -> clip));
            for (TimelineClipId id : ids) {
                var clip = clips.get(id);
                if (clip == null) throw new IllegalArgumentException(operation + " source is not on the copied track: " + id.value());
                if (!"MEDIA_STREAM".equals(clip.getSourceKind())) {
                    throw new IllegalArgumentException(operation + " requires a media-stream source: " + id.value());
                }
                var binding = new com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding(
                        com.example.platform.media.domain.stream.MediaStreamId.of(clip.getMediaStreamId()),
                        new com.example.platform.shared.identity.ArtifactId(clip.getArtifactId()),
                        com.example.platform.shared.digest.ContentDigest.sha256(clip.getContentDigest()),
                        new com.example.platform.timeline.semantics.clip.MediaClip.TimeRange(clip.getTrimStart(),
                                transition != null && transition.outgoingClipId().equals(id.value())
                                        ? clip.getTrimEnd().add(transition.duration()) : clip.getTrimEnd()));
                boolean routedEmbeddedAudio = checkEmbeddedAudio && track.type() == com.example.platform.timeline.canonical.TrackType.VIDEO
                        && candidate.getAudioMix().routes().stream().anyMatch(route -> route.input().trackId().equals(trackId)
                                && route.input().clipId().equals(id.value())
                                && !(clip.getTemporalMapping() instanceof com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping)
                                && !(route.mute().muted() && reversePicture(clip)));
                var validation = routedEmbeddedAudio
                        ? sourceValidator.validateRoutedVideo(binding, target.tenantId(), target.projectId())
                        : sourceValidator.validate(binding, target.tenantId(), target.projectId(), track.type());
                if (!validation.valid()) {
                    String side = transition != null && transition.isPairedPictureTransition()
                            ? (transition.outgoingClipId().equals(id.value()) ? "Outgoing source handle" : "Incoming source handle")
                            : operation + " source";
                    throw new IllegalArgumentException(side + " " + id.value() + " is invalid: " + validation.violations());
                }
            }
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, invalid.getMessage(), invalid);
        }
    }

    @Override
    public void validateFinal(TimelineDocument candidate, OperationBatchRequest batch) {
        var intent = transitionIntent(batch, candidate);
        for (var entry : intent.replacements().entrySet()) {
            var previous = entry.getValue().transition();
            var destination = sharedVideoTransition(candidate, entry.getKey());
            if (!previous.outgoingClipId().equals(destination.outgoingClipId())
                    || !previous.incomingClipId().equals(destination.incomingClipId())
                    || !entry.getValue().cut().equals(sharedCut(candidate, destination))) {
                throw replacementScope();
            }
        }
        TimelineValidationResult result = timelineValidator.validateDocument(
                batch.target().projectId(), candidate);
        if (result.hasFatalErrors()) {
            throw new BatchException(BatchErrorCode.FINAL_VALIDATION_FAILED, null,
                    "final candidate rejected: " + diagnostics(result));
        }
        validateNewRoutedVideo(candidate, batch);
        for (var transition : candidate.getTransitions()) {
            if (!transition.usesOutgoingHandle()) continue;
            var outgoing = TimelineClipId.of(transition.outgoingClipId());
            var incoming = TimelineClipId.of(transition.incomingClipId());
            var track = candidate.getTracks().stream().filter(t -> t.clips().stream()
                    .anyMatch(c -> c.getClipId().equals(outgoing))).findFirst().orElseThrow();
            try {
                validateMediaRanges(batch, candidate, track.trackId(), List.of(outgoing, incoming),
                        transition.isAudioCrossfade() ? "Audio crossfade source coverage" : "Cross dissolve", false, transition);
            } catch (BatchException failure) {
                throw new BatchException(failure.code(), failure.stepIndex(),
                        "Track " + track.trackId() + " · " + outgoing.value() + " → " + incoming.value()
                                + ": " + failure.getMessage(), failure);
            }
        }
        if (!RevisionRef.MAIN_REF.equals(batch.target().refId()) || preservesParentEffects(intent)) {
            try {
                revisions.validateEditingBranchCandidate(new RevisionRef(batch.target().tenantId(),
                        batch.target().projectId(), batch.target().refId()), batch.baseRevisionId(), candidate);
            } catch (TimelineCanonicalRejectionException rejection) {
                throw new BatchException(BatchErrorCode.FINAL_VALIDATION_FAILED, null, rejection.getMessage(), rejection);
            }
        }
    }

    private void validateNewRoutedVideo(TimelineDocument candidate, OperationBatchRequest batch) {
        // Unchanged source ranges and restoration of historical revisions do not make
        // new coverage promises. Other work on a legacy timeline remains possible.
        if (batch.operations().getFirst().parameters() instanceof OperationParameters.RestoreRevisionParameters) return;
        TimelineDocument base = null;
        for (var track : candidate.getTracks()) {
            if (track.type() != TrackType.VIDEO) continue;
            var inputs = candidate.getAudioMix().routes().stream().map(route -> route.input())
                    .filter(input -> input.trackId().equals(track.trackId())).toList();
            if (inputs.isEmpty()) continue;
            if (base == null) base = resolveBase(batch.target(), batch.baseRevisionId(), batch.baseContentHash());
            var previousRoutes = base.getAudioMix().routes().stream()
                    .collect(java.util.stream.Collectors.toMap(route -> route.input(), route -> route));
            var previousClips = base.getTracks().stream().filter(t -> t.trackId().equals(track.trackId()))
                    .flatMap(t -> t.clips().stream())
                    .collect(java.util.stream.Collectors.toMap(TimelineClip::getClipId, clip -> clip));
            var changed = track.clips().stream().filter(clip -> inputs.stream().anyMatch(input ->
                    input.clipId().equals(clip.getClipId().value()) && (!previousRoutes.containsKey(input)
                            || previousRoutes.get(input).mute().muted() && candidate.getAudioMix().routes().stream()
                                    .anyMatch(route -> route.input().equals(input) && !route.mute().muted())
                            || !sameSourceWindow(previousClips.get(clip.getClipId()), clip)
                            || reversePicture(clip) && !reversePicture(previousClips.get(clip.getClipId())))))
                    .map(TimelineClip::getClipId).toList();
            if (!changed.isEmpty()) validateMediaRanges(batch, candidate, track.trackId(), changed,
                    "Embedded audio coverage", true);
        }
    }

    private static boolean reversePicture(TimelineClip clip) {
        return clip != null && clip.getTemporalMapping() instanceof ConstantRateTemporalMapping rate
                && rate.direction() == PlaybackDirection.REVERSE;
    }

    private static boolean sameSourceWindow(TimelineClip previous, TimelineClip current) {
        return previous != null && Objects.equals(previous.getSourceKind(), current.getSourceKind())
                && Objects.equals(previous.getMediaStreamId(), current.getMediaStreamId())
                && Objects.equals(previous.getArtifactId(), current.getArtifactId())
                && Objects.equals(previous.getContentDigest(), current.getContentDigest())
                && Objects.equals(previous.getTrimStart(), current.getTrimStart())
                && Objects.equals(previous.getTrimEnd(), current.getTrimEnd());
    }

    BatchCommitResult replayCompleted(OperationBatchRequest batch, OperationBatchPlan<TimelineDocument> plan,
                                      OperationBatchContext context) {
        var target = batch.target();
        var ref = new RevisionRef(target.tenantId(), target.projectId(), target.refId());
        var completed = revisions.completedCommand(ref, context.applyCommandId(), BATCH_COMMAND_DOMAIN,
                plan.baseRevisionId(), plan.batchDigest()).orElseThrow(() ->
                new BatchException(BatchErrorCode.COMMAND_ID_CONFLICT, null, "No completed command for this confirmation"));
        // A completed command is immutable. The canonical writer's existing replay branch also
        // checks the full actor-bound fingerprint before returning its stored result.
        var result = commit(batch, plan, context);
        if (!result.replayed() || !Objects.equals(completed.revisionId(), result.newRevisionId())
                || !completed.timelineContentHash().equals(plan.finalCandidateHash())) {
            throw new BatchException(BatchErrorCode.PERSISTENCE_FAILURE, null, "Completed command receipt changed");
        }
        return result;
    }

    @Override
    public BatchCommitResult commit(OperationBatchRequest batch, OperationBatchPlan<TimelineDocument> plan,
                                    OperationBatchContext context) {
        String tenantId = batch.target().tenantId();
        String projectId = batch.target().projectId();
        verifyAuthorization(plan, context, projectId, tenantId);
        if (!plan.baseRevisionId().equals(batch.expectedHeadRevisionId())) {
            throw new BatchException(BatchErrorCode.STALE_BASE_REVISION, null,
                    "expected head must equal the batch base revision");
        }
        if (!digester.digest(plan.finalCandidate()).equals(plan.finalCandidateHash())) {
            throw new BatchException(BatchErrorCode.PLAN_CHANGED, null,
                    "batch plan candidate changed after preview");
        }
        // Plan reproducibility immediately before the single write: any drift in
        // steps, base or final candidate fails closed.
        OperationBatchPlan<TimelineDocument> verified = batchPlanner.plan(batch, this);
        if (!verified.batchDigest().equals(plan.batchDigest())
                || !verified.finalCandidateHash().equals(plan.finalCandidateHash())) {
            throw new BatchException(BatchErrorCode.PLAN_CHANGED, null,
                    "batch plan is not reproducible from the exact base");
        }

        TimelineRevisionCommands.RevisionWriteCommand command = new TimelineRevisionCommands.RevisionWriteCommand(
                context.applyCommandId(), plan.batchDigest(),
                OperationBatchDigest.fingerprint(plan, context),
                BATCH_COMMAND_DOMAIN, tenantId, preservesParentEffects(transitionIntent(batch, verified.finalCandidate())),
                batch.expectedShotLabelVersion());
        TimelineMutationContext mutationContext =
                new TimelineMutationContext(tenantId, projectId, context.actor());
        RevisionRef targetRef = new RevisionRef(tenantId, projectId, batch.target().refId());
        try {
            if (plan.noOp()) {
                TimelineRevisionCommands.RevisionWriteResult result = revisions.recordNoOpCommand(mutationContext, targetRef,
                        plan.baseRevisionId(), plan.baseContentHash(), command);
                return BatchCommitResult.noOp(batch.batchId(), plan.batchDigest(),
                        plan.baseRevisionId(), result.timelineContentHash(),
                        batch.target().refId(), plan.outcomes(), result.replayed());
            }
            RevisionProvenance provenance = BatchCommitProvenance.of(plan, batch.message(), batch.operations(), batch.proposalBasis());
            TimelineRevisionCommands.RevisionWriteResult result =
                    batch.operations().getFirst().parameters() instanceof OperationParameters.RestoreRevisionParameters restore
                    ? revisions.saveRestoreForCommand(mutationContext, targetRef, plan.baseRevisionId(),
                            restore.sourceRevisionId(), plan.finalCandidateHash(), command, provenance)
                    : revisions.saveRevisionForCommand(mutationContext, targetRef, plan.baseRevisionId(),
                            plan.finalCandidate(), command, provenance);
            if (!plan.finalCandidateHash().equals(result.timelineContentHash())) {
                throw new BatchException(BatchErrorCode.PERSISTENCE_FAILURE, null,
                        "canonical writer committed a different Timeline digest");
            }
            return BatchCommitResult.applied(batch.batchId(), plan.batchDigest(),
                    plan.baseRevisionId(), result.revisionId(), result.timelineContentHash(),
                    result.parentRevisionId(), batch.target().refId(), plan.outcomes(),
                    result.replayed());
        } catch (TimelineConflictException conflict) {
            throw new BatchException(BatchErrorCode.STALE_BASE_REVISION, null,
                    conflict.getMessage(), conflict);
        } catch (TimelineShotLabelVersionConflictException conflict) {
            throw new BatchException(BatchErrorCode.SHOT_LABEL_VERSION_CHANGED, null, conflict.getMessage(), conflict);
        } catch (TimelineRevisionCommandConflictException conflict) {
            throw new BatchException(BatchErrorCode.COMMAND_ID_CONFLICT, null,
                    conflict.getMessage(), conflict);
        } catch (TimelineCanonicalRejectionException rejection) {
            throw new BatchException(BatchErrorCode.FINAL_VALIDATION_FAILED, null,
                    "canonical writer rejected the final candidate: "
                            + rejection.diagnostics().stream()
                                    .map(TimelineDiagnostic::message).toList(),
                    rejection);
        }
    }

    private void verifyAuthorization(OperationBatchPlan<TimelineDocument> plan,
                                     OperationBatchContext context, String projectId, String tenantId) {
        AuthorizationDecision authorization = context.authorization();
        if (authorization == null) {
            throw new BatchException(BatchErrorCode.AUTHORIZATION_CONTEXT_MISMATCH, null,
                    "authorized batch context required for commit");
        }
        if (!authorization.planDigest().equals(plan.batchDigest())) {
            throw new BatchException(BatchErrorCode.PLAN_CHANGED, null,
                    "authorization does not bind the exact batch digest");
        }
        if (!authorization.projectId().equals(projectId)
                || !authorization.tenantId().equals(tenantId)
                || !authorization.targetRefId().equals(plan.target().refId())
                || !authorization.principalRef().equals(context.principalRef())) {
            throw new BatchException(BatchErrorCode.AUTHORIZATION_CONTEXT_MISMATCH, null,
                    "authorization context does not match the batch apply context");
        }
        if (!authorization.allowed()) {
            throw new BatchException(BatchErrorCode.AUTHORIZATION_DENIED, null,
                    "authorization denied");
        }
    }

    private static void requireSameAggregate(OperationRequest operation, String projectId) {
        switch (operation.target()) {
            case OperationTargetRequest.TimelineTargetRequest target -> {
                if (!projectId.equals(target.timelineId())) {
                    throw new BatchException(BatchErrorCode.CROSS_AGGREGATE_BATCH_UNSUPPORTED, null,
                            "operation target is outside the batch aggregate");
                }
            }
            case OperationTargetRequest.ClipSelectionTargetRequest target -> {
                if (target.timelineId() != null && !projectId.equals(target.timelineId())) {
                    throw new BatchException(BatchErrorCode.CROSS_AGGREGATE_BATCH_UNSUPPORTED, null,
                            "operation target is outside the batch aggregate");
                }
            }
            // Group/Sync/Audio identities live inside the batch aggregate; only the batch
            // target selects the aggregate, so there is no second aggregate to compare.
            case OperationTargetRequest.GroupTargetRequest ignored -> {
            }
            case OperationTargetRequest.SyncTargetRequest ignored -> {
            }
            case OperationTargetRequest.AudioTargetRequest ignored -> {
            }
            case OperationTargetRequest.TransitionTargetRequest ignored -> {}
            case OperationTargetRequest.TextElementTargetRequest ignored -> {
            }
        }
    }

    private void validateSource(OperationInstance instance, OperationBatchRequest batch,
                                TimelineDocument currentCandidate, String projectId) {
        if (instance.parameters() instanceof OperationParameters.CompositionAspectParameters aspect && aspect.input() != null) {
            var pin = aspect.input();
            var observed = sourceFacts.find(batch.target().tenantId(), projectId,
                    new com.example.platform.shared.identity.ArtifactId(pin.artifactId()),
                    com.example.platform.shared.digest.ContentDigest.sha256(pin.contentDigest()))
                    .stream().flatMap(facts -> facts.streams().stream())
                    .filter(stream -> stream.kind() == com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.VIDEO
                            && stream.streamId().equals(pin.streamId()))
                    .map(com.example.platform.artifact.contract.ArtifactSourceFacts.Stream::displayAspectRatio)
                    .filter(Objects::nonNull)
                    .map(com.example.platform.timeline.canonical.CompositionAspectRatio::fromKey)
                    .limit(2).toList();
            if (observed.size() != 1 || !observed.getFirst().equals(aspect.aspectRatio())) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null, "Source display aspect unavailable or mismatched");
            }
        }
        if (!(instance.parameters() instanceof OperationParameters.AddMediaClipParameters add)) {
            return;
        }
        TimelineTrack track = currentCandidate.getTracks().stream()
                .filter(candidate -> candidate.trackId().equals(add.trackId()))
                .findFirst()
                .orElseThrow(() -> new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "target track does not exist: " + add.trackId()));
        TimelineSourceValidation.ValidationResult validation = sourceValidator.validate(
                add.sourceBinding(), batch.target().tenantId(), projectId, track.type());
        if (!validation.valid()) {
            throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                    "source reference invalid: " + String.join("; ", validation.violations()));
        }
    }

    private static void validateReviewedSplit(OperationBatchRequest batch, OperationRequest operation,
                                               TimelineDocument candidate, OperationPlan plan) {
        for (var basis : batch.proposalBasis()) {
            var pair = basis.framePair();
            if (pair == null || batch.operations().get(basis.stepIndex()) != operation) continue;
            var id = explicitClip(operation);
            boolean matches = id != null && candidate.getTracks().stream()
                    .filter(track -> track.type() == TrackType.VIDEO)
                    .flatMap(track -> track.clips().stream())
                    .anyMatch(clip -> id.equals(clip.getClipId()) && "MEDIA_STREAM".equals(clip.getSourceKind())
                            && pair.artifactId().equals(clip.getArtifactId()) && pair.contentDigest().equals(clip.getContentDigest())
                            && pair.streamId().equals(clip.getMediaStreamId())
                            && pair.sourceStart().equals(exactTime(clip.getTrimStart()))
                            && pair.sourceEnd().equals(exactTime(clip.getTrimEnd())));
            if (!matches) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "Reviewed frames must describe the split clip's pinned video stream and trim");
            }

            // The split planner already mapped the requested time through the current clip.
            // Its planned left clip carries the exact boundary that would be committed.
            var left = plan.plannedChanges().stream().filter(PlannedChange.ClipReplaced.class::isInstance)
                    .map(PlannedChange.ClipReplaced.class::cast).filter(change -> id.equals(change.clipId()))
                    .map(PlannedChange.ClipReplaced::newClip).findFirst().orElse(null);
            if (left == null || !(left.getTemporalMapping() instanceof ConstantRateTemporalMapping mapping)) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "Reviewed frames require a planned constant-rate video split");
            }
            boolean reverse = mapping.direction() == PlaybackDirection.REVERSE;
            var sourceBoundary = reverse ? left.getTrimStart() : left.getTrimEnd();
            if (!pair.matchesSourceBoundary(sourceBoundary, reverse)) {
                throw new BatchException(BatchErrorCode.STEP_RESOLUTION_FAILED, null,
                        "Reviewed frame boundary does not match the requested split time");
            }
        }
    }

    private static String exactTime(MediaTime value) {
        return value.ticks() + "/" + value.timeScale();
    }

    /** Layer settings establish the mask owner before local channels can address it. */
    private static boolean pictureWithFraming(List<OperationRequest> steps) {
        if (steps.size() != 2 ||
                !(steps.getFirst().parameters() instanceof OperationParameters.ReplacePictureSourceParameters) ||
                !(steps.getLast().parameters() instanceof OperationParameters.VideoTransformParameters)) return false;
        var id = explicitClip(steps.getFirst());
        return id != null && id.equals(explicitClip(steps.getLast())) &&
                steps.stream().allMatch(step -> step.target() instanceof OperationTargetRequest.ClipSelectionTargetRequest selection
                        && selection.expansionPolicy() == com.example.platform.timeline.semantics.selection.SelectionSpec.ExpansionPolicy.EXACT);
    }

    private static boolean orderedPictureEdits(List<OperationRequest> steps) {
        if (steps.size() < 2) return false;
        var ranks = new java.util.HashMap<TimelineClipId, Integer>();
        for (var step : steps) {
            int rank = switch (step.parameters()) {
                case OperationParameters.VideoTransformParameters p when p.transform().pivot() != null -> 1;
                case OperationParameters.PictureLayerParameters ignored -> 2;
                case OperationParameters.PictureChannelsParameters ignored -> 3;
                default -> 0;
            };
            var clip = explicitClip(step);
            if (clip == null || rank <= ranks.getOrDefault(clip, 0)
                    || !(step.target() instanceof OperationTargetRequest.ClipSelectionTargetRequest selected)
                    || selected.expansionPolicy() != com.example.platform.timeline.semantics.selection.SelectionSpec.ExpansionPolicy.EXACT) {
                return false;
            }
            ranks.put(clip, rank);
        }
        return true;
    }

    /** One pivot/position edit may translate the same placement's absolute position curve atomically. */
    private static boolean spatialPositionBatch(List<OperationRequest> steps) {
        if (steps.size() != 2 || !(steps.getFirst().parameters() instanceof OperationParameters.VideoTransformParameters t)
                || t.transform().pivot() == null || !(steps.get(1).parameters() instanceof OperationParameters.PositionParameters)) {
            return false;
        }
        var id = explicitClip(steps.getFirst());
        return id != null && id.equals(explicitClip(steps.get(1)));
    }

    private static TimelineClipId explicitClip(OperationRequest operation) {
        if (operation.target() instanceof OperationTargetRequest.ClipSelectionTargetRequest request
                && request.selectionSpec() instanceof com.example.platform.timeline.semantics.selection.SelectionSpec.ExplicitObjectSelection selection
                && selection.clipIds().size() == 1) {
            return selection.clipIds().getFirst();
        }
        return null;
    }

    /** One optional leading roll followed by distinct picture channels on the incoming placement. */
    private static TimelineClipId cutAnimationTarget(List<OperationRequest> steps) {
        if (steps.size() < 2 || steps.size() > 4) return null;
        var roll = steps.getFirst().parameters() instanceof OperationParameters.RollCutParameters r ? r : null;
        var id = roll == null ? explicitClip(steps.getFirst()) : roll.rightClipId();
        if (id == null) return null;
        var properties = new java.util.HashSet<OperationDefinitionId>();
        for (var step : steps.subList(roll == null ? 0 : 1, steps.size())) {
            if (!id.equals(explicitClip(step)) || !properties.add(step.definitionId())
                    || !(step.parameters() instanceof OperationParameters.PositionParameters
                    || step.parameters() instanceof OperationParameters.ScaleParameters
                    || step.parameters() instanceof OperationParameters.OpacityParameters)) return null;
        }
        return id;
    }

    private static boolean validCutAnimation(List<OperationRequest> steps, TimelineDocument candidate) {
        var id = cutAnimationTarget(steps);
        if (id == null) return false;
        for (var track : candidate.getTracks()) {
            if (track.type() != com.example.platform.timeline.canonical.TrackType.VIDEO) continue;
            var incoming = track.clips().stream().filter(c -> c.getClipId().equals(id)).findFirst();
            if (incoming.isEmpty()) continue;
            var start = incoming.get().getStartTime();
            if (track.clips().stream().noneMatch(c -> c.getEndTime().equals(start))) return false;
            var cut = steps.getFirst().parameters() instanceof OperationParameters.RollCutParameters r ? r.cutTime() : start;
            return steps.stream().allMatch(step -> switch (step.parameters()) {
                case OperationParameters.RollCutParameters r -> true;
                case OperationParameters.PositionParameters p -> !p.keys().keys().isEmpty() && cut.equals(p.keys().keys().getFirst().time());
                case OperationParameters.ScaleParameters s -> !s.keys().keys().isEmpty() && cut.equals(s.keys().keys().getFirst().time());
                case OperationParameters.OpacityParameters o -> cut.equals(o.keys().firstTime());
                default -> false;
            });
        }
        return false;
    }

    private record MaskedCutAnimation(String transitionId, TimelineClipId outgoing, TimelineClipId incoming,
            com.example.platform.shared.time.MediaTime duration, OperationParameters.PositionParameters position,
            OperationParameters.ScaleParameters scale) {}

    /** One existing cut transition plus three channel edits on its one incoming clip. */
    private static MaskedCutAnimation maskedCutAnimation(List<OperationRequest> steps) {
        if (steps.size() != 4 || !steps.getFirst().definitionId().equals(OperationDefinition.V3.CREATE_CROSS_DISSOLVE.definitionId())
                || !(steps.getFirst().parameters() instanceof OperationParameters.TransitionCreateParameters transition)
                || !(steps.get(1).parameters() instanceof OperationParameters.SourceMaskParameters source)
                || !(steps.get(2).parameters() instanceof OperationParameters.PositionParameters position)
                || !(steps.get(3).parameters() instanceof OperationParameters.ScaleParameters scale)) return null;
        var outgoing = explicitClip(steps.getFirst());
        var incoming = TimelineClipId.of(transition.incomingClipId());
        if (outgoing == null || outgoing.equals(incoming)
                || steps.subList(1, 4).stream().anyMatch(step -> !incoming.equals(explicitClip(step)))
                || !source.mask().firstTime().equals(com.example.platform.shared.time.MediaTime.ZERO)
                || !source.mask().lastTime().equals(transition.duration())
                || position.keys().keys().size() != 2 || scale.keys().keys().size() != 2) return null;
        return new MaskedCutAnimation(transition.transitionId(), outgoing, incoming, transition.duration(), position, scale);
    }

    private static boolean validMaskedCutAnimation(List<OperationRequest> steps, TimelineDocument candidate) {
        var channel = maskedCutAnimation(steps);
        if (channel == null) return false;
        var saved = candidate.getTransitions().stream()
                .filter(t -> t.transitionId().equals(channel.transitionId()) && t.supportsCrossDissolve()
                        && t.outgoingClipId().equals(channel.outgoing().value()) && t.incomingClipId().equals(channel.incoming().value()))
                .findFirst().orElse(null);
        var cut = saved == null ? null : sharedCut(candidate, saved);
        if (cut == null) return false;
        var start = cut.time();
        var end = start.add(channel.duration());
        var position = channel.position().keys().keys();
        var scale = channel.scale().keys().keys();
        return start.equals(position.getFirst().time()) && end.equals(position.getLast().time())
                && start.equals(scale.getFirst().time()) && end.equals(scale.getLast().time());
    }

    /** Two paired endpoints for one explicitly selected still photo. */
    private static TimelineClipId photoFramingTarget(List<OperationRequest> steps) {
        if (steps.size() != 2
                || !(steps.getFirst().parameters() instanceof OperationParameters.PositionParameters position)
                || !(steps.getLast().parameters() instanceof OperationParameters.ScaleParameters scale)
                || position.keys().keys().size() != 2 || scale.keys().keys().size() != 2
                || java.util.stream.IntStream.range(0,2).anyMatch(i ->
                        !position.keys().keys().get(i).time().equals(scale.keys().keys().get(i).time()))) return null;
        var selected = explicitClip(steps.getFirst());
        return selected != null && selected.equals(explicitClip(steps.getLast())) ? selected : null;
    }

    private boolean validStillPhotoFraming(OperationBatchRequest batch, TimelineDocument candidate) {
        return verifiedStillPhoto(batch, candidate, photoFramingTarget(batch.operations()));
    }

    private boolean verifiedStillPhoto(OperationBatchRequest batch, TimelineDocument candidate, TimelineClipId id) {
        if (id == null) return false;
        return candidate.getTracks().stream()
                .filter(track -> track.type() == com.example.platform.timeline.canonical.TrackType.VIDEO)
                .flatMap(track -> track.clips().stream()).filter(clip -> id.equals(clip.getClipId()))
                .filter(clip -> "MEDIA_STREAM".equals(clip.getSourceKind()))
                .anyMatch(clip -> sourceFacts.find(batch.target().tenantId(), batch.target().projectId(),
                        new com.example.platform.shared.identity.ArtifactId(clip.getArtifactId()),
                        com.example.platform.shared.digest.ContentDigest.sha256(clip.getContentDigest()))
                        .stream().flatMap(facts -> facts.streams().stream())
                        .anyMatch(stream -> stream.stillImage() && stream.streamId().equals(clip.getMediaStreamId())));
    }

    private static String targetIdentity(OperationTarget target) {
        return switch (target) {
            case OperationTarget.TimelineTarget timeline -> "timeline:" + timeline.timelineId();
            case OperationTarget.ResolvedClipScopeTarget scope ->
                    "clips:" + scope.resolvedScope().resolvedClipIds().stream()
                            .map(TimelineClipId::value).toList();
            case OperationTarget.GroupTarget group -> "group:" + group.groupId().value();
            case OperationTarget.SyncTarget sync -> "sync:" + sync.syncIdentityKey();
            case OperationTarget.TransitionTarget t -> "transition:" + t.transitionId();
            case OperationTarget.TextElementTarget text -> "text:" + text.id().value();
            case OperationTarget.AudioTarget audio -> "audio:" + audio.audioMixInput();
        };
    }

    private static String diagnostics(TimelineValidationResult result) {
        List<String> messages = result.diagnostics().stream()
                .map(diagnostic -> diagnostic.code().name() + ":" + diagnostic.message())
                .toList();
        return String.join("; ", messages);
    }
}
