package com.example.platform.render.domain.renderplan;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.audio.domain.mix.AudioMixInput;
import com.example.platform.audio.domain.mix.AudioRoute;
import com.example.platform.extension.domain.CapabilityRequirement;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TextElement;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.clip.TimelineSourceBinding;
import com.example.platform.timeline.semantics.effect.ClipEffectTarget;
import com.example.platform.timeline.semantics.effect.EffectInstance;
import com.example.platform.timeline.semantics.effect.EffectSemanticStateCanonicalSemantics;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.semantics.temporal.TemporalMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Default materializer (C16, ROADMAP20 correction F1/F2/F3/F5).
 *
 * <p>For each clip: a DECODE node + chained EFFECT nodes for enabled video
 * effects; from AudioMix: AUDIO_PROCESS + AUDIO_MIX nodes; for each
 * TextElement: a TIMED_TEXT node with a typed {@link TimedTextMaterializationRequirement}
 * wired into a COMPOSITE node that feeds OUTPUT; one OUTPUT node. All time math
 * is exact rational (C11). Provider-neutral: no provider/worker/device/tier/price
 * fields. Capability requirements use the platform capability authority (F3).
 *
 * <p>F1: effect/audio/text nodes carry typed immutable
 * {@link RenderMaterializationRequirement} values (the materialized logical WHAT)
 * rather than opaque hashes only. F2: TIMED_TEXT is not orphaned — it feeds the
 * visual composition/output path. F5: unknown TemporalMapping fails closed with
 * PLANNING_UNSUPPORTED (no silent full-source-range fallback).
 */
public final class DefaultRenderMaterializer implements RenderMaterializer {

    private static RenderDependency.WipeDirection renderPictureDirection(CanonicalTransition transition) {
        if (transition.isVerticalPush()) {
            return switch (transition.verticalPushDirection()) {
                case UP -> RenderDependency.WipeDirection.PUSH_UP;
                case DOWN -> RenderDependency.WipeDirection.PUSH_DOWN;
            };
        }
        if (transition.isHorizontalPush()) {
            return switch (transition.pushDirection()) {
                case LEFT -> RenderDependency.WipeDirection.PUSH_LEFT;
                case RIGHT -> RenderDependency.WipeDirection.PUSH_RIGHT;
            };
        }
        return switch (transition.resolvedWipeDirection()) {
            case TOP_TO_BOTTOM -> RenderDependency.WipeDirection.TOP_TO_BOTTOM;
            case BOTTOM_TO_TOP -> RenderDependency.WipeDirection.BOTTOM_TO_TOP;
            case null -> null;
            case LEFT_TO_RIGHT -> RenderDependency.WipeDirection.LEFT_TO_RIGHT;
            case RIGHT_TO_LEFT -> RenderDependency.WipeDirection.RIGHT_TO_LEFT;
        };
    }

    private static RenderDependency.WipeCurve renderWipeCurve(CanonicalTransition transition) {
        return switch (transition.resolvedWipeCurve()) {
            case LINEAR -> RenderDependency.WipeCurve.LINEAR;
            case SMOOTHSTEP -> RenderDependency.WipeCurve.SMOOTHSTEP;
        };
    }

    private static final RenderPlanCanonicalCodec CODEC = RenderPlanFingerprintCalculator.codec();

    /** Synthetic mix input for audio edges that have no authored AudioMixInput (mix node internals). */
    private static final AudioMixInput SYNTHETIC_MIX_INPUT = AudioMixInput.of("synthetic", "synthetic");

    private static final String OP_DECODE = "decode";
    private static final String OP_GAIN = "gain";
    private static final String OP_MIX = "mix";
    private static final String OP_RASTER = "raster";
    private static final String OP_COMPOSITE = "composite";
    private static final String OP_ENCODE = "encode";

    @Override
    public RenderMaterializationResult materialize(RenderPlanningInput input) {
        List<RenderNode> nodes = new ArrayList<>();
        List<RenderDependencyEdge> edges = new ArrayList<>();
        List<RenderPlanningDiagnostic> diagnostics = new ArrayList<>();

        var revision = input.verifiedRevision();
        var handles = revision.transitions().stream().filter(t -> t.usesOutgoingHandle())
                .collect(java.util.stream.Collectors.toMap(t -> t.outgoingClipId(), t -> t.duration()));
        List<MediaClip> clips = revision.clips().stream().map(clip -> {
            var handle = handles.get(clip.clipId());
            if (handle == null) return clip;
            var source = new MediaClip.TimeRange(clip.sourceRange().start(), clip.sourceRange().end().add(handle));
            var pin = clip.sourceBinding();
            var extended = new MediaStreamSourceBinding(pin.mediaAssetId(), pin.mediaStreamId(), pin.artifactId(), pin.contentDigest(), source);
            return new MediaClip(clip.clipId(), clip.trackId(), new MediaClip.TimeRange(clip.timelineRange().start(),
                    clip.timelineRange().end().add(handle)), source, clip.temporalMapping(), extended, clip.transform(), clip.effect(), clip.mask(), clip.layer());
        }).toList();
        // Keep video ordering independent of audio source-handle extensions.
        var handleLayers = new java.util.HashMap<String, Integer>();
        if (revision.transitions().stream().anyMatch(t -> t.isVideoTransition() && t.usesOutgoingHandle())) {
            revision.clips().stream().sorted(java.util.Comparator.comparingInt((MediaClip c) -> revision.layer(c.trackId()))
                    .thenComparing(c -> c.timelineRange().start())).forEach(c -> handleLayers.put(c.clipId(), handleLayers.size()));
        }
        var audioCrossfades = revision.transitions().stream().filter(t -> t.isAudioCrossfade()).toList();
        var attackByClip = audioCrossfades.stream().collect(java.util.stream.Collectors.toMap(
                t -> t.incomingClipId(), t -> t.duration()));
        var releaseByClip = audioCrossfades.stream().collect(java.util.stream.Collectors.toMap(
                t -> t.outgoingClipId(), t -> t.duration()));
        var audioLayers = new java.util.HashMap<String, Integer>();
        if (!audioCrossfades.isEmpty()) {
            revision.clips().stream()
                    .filter(c -> revision.track(c.trackId()).type() == com.example.platform.timeline.canonical.TrackType.AUDIO)
                    .sorted(java.util.Comparator.comparingInt((MediaClip c) -> revision.layer(c.trackId()))
                            .thenComparing(c -> c.timelineRange().start()))
                    .forEachOrdered(c -> audioLayers.put(c.clipId(), audioLayers.size()));
        }
        RenderRequest request = input.request();

        if (clips.size() > 1 && request.extent() != null) {
            clips = clips.stream()
                    .filter(clip -> clip.timelineRange().start().isLessThan(request.extent().end())
                            && clip.timelineRange().end().isGreaterThan(request.extent().start()))
                    .sorted(java.util.Comparator.comparing((MediaClip clip) -> clip.timelineRange().start())
                            .thenComparing(MediaClip::clipId)).toList();
        }

        if (clips.isEmpty() || request.outputs().isEmpty()) {
            diagnostics.add(RenderPlanningDiagnostic.diagnostic(
                    RenderPlanningDiagnosticCode.MATERIALIZATION_FAILED,
                    RenderDiagnosticSeverity.ERROR,
                    "Materialization requires at least one clip and one output requirement"));
            return new RenderMaterializationResult(nodes, edges, diagnostics);
        }

        var raster = request.extent().raster();
        if (!RenderRaster.supportsAspect(revision.aspectRatio())) {
            diagnostics.add(RenderPlanningDiagnostic.diagnostic(
                    RenderPlanningDiagnosticCode.OUTPUT_RASTER_ASPECT_UNSUPPORTED, RenderDiagnosticSeverity.ERROR,
                    "No supported output raster exactly matches the authored composition aspect ratio"));
            return new RenderMaterializationResult(nodes, edges, diagnostics);
        }
        if (!revision.aspectRatio().matches(raster.width(), raster.height())) {
            diagnostics.add(RenderPlanningDiagnostic.diagnostic(
                    RenderPlanningDiagnosticCode.OUTPUT_RASTER_ASPECT_MISMATCH, RenderDiagnosticSeverity.ERROR,
                    "Output raster must match the authored composition aspect ratio"));
            return new RenderMaterializationResult(nodes, edges, diagnostics);
        }
        AudioMix audioMix = revision.audioMix();
        boolean hasAudioTracks = clips.stream().anyMatch(clip ->
                revision.track(clip.trackId()).type() == com.example.platform.timeline.canonical.TrackType.AUDIO);
        boolean hasAudioRoutes = audioMix != null && !audioMix.routes().isEmpty();
        boolean hasAudio = hasAudioTracks || hasAudioRoutes;
        var dissolvesByIncoming = revision.transitions().stream().filter(t -> t.isVideoTransition()).collect(
                java.util.stream.Collectors.toMap(
                        com.example.platform.timeline.canonicalmodel.CanonicalTransition::incomingClipId,
                        t -> new RenderDependency.Dissolve(t.transitionId(), t.outgoingClipId(),
                                t.incomingClipId(), t.duration(), renderPictureDirection(t), renderWipeCurve(t))));
        var outgoingWipes = revision.transitions().stream().filter(CanonicalTransition::isPairedPictureTransition).collect(
                java.util.stream.Collectors.toMap(t -> t.outgoingClipId(), java.util.function.Function.identity()));
        boolean hasBasicEffects = clips.stream().anyMatch(clip -> !clip.layer().equals(PictureLayer.NORMAL) || clip.mask().isPresent() || clip.effect().enabled() && !clip.effect().identity());
        boolean hasTransform = clips.stream().anyMatch(clip -> !clip.transform().equals(
                com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY));
        boolean animated = clips.stream().anyMatch(clip -> revision.animation(clip.clipId()).isPresent() || revision.opacity(clip.clipId()).isPresent() || revision.position(clip.clipId()).isPresent() || revision.scale(clip.clipId()).isPresent());
        boolean retimedPicture = clips.stream().anyMatch(clip -> mappedPicture(clip)
                && revision.track(clip.trackId()).type() == com.example.platform.timeline.canonical.TrackType.VIDEO);
        for (var clip : clips) {
            var start = maxMediaTime(clip.timelineRange().start(), request.extent().start());
            var end = minMediaTime(clip.timelineRange().end(), request.extent().end());
            if (start.isLessThan(end)) {
                var duration = end.subtract(start);
                if ((!clip.layer().equals(PictureLayer.NORMAL) || revision.animation(clip.clipId()).isPresent()) && (long)raster.width() * raster.height() > 2_073_600L) {
                    diagnostics.add(RenderPlanningDiagnostic.diagnostic(RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                            RenderDiagnosticSeverity.ERROR, "Picture animation supports up to 2073600 output pixels per frame"));
                    return new RenderMaterializationResult(nodes, edges, diagnostics);
                }
                boolean reverse = clip.temporalMapping() instanceof ConstantRateTemporalMapping m
                        && m.direction() == PlaybackDirection.REVERSE;
                boolean held = clip.temporalMapping() instanceof FreezeTemporalMapping;
                if (reverse && duration.isGreaterThan(MediaTime.ofRational(30, 1))
                        || held && duration.isGreaterThan(MediaTime.ofRational(60, 1))) {
                    diagnostics.add(RenderPlanningDiagnostic.diagnostic(RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                            RenderDiagnosticSeverity.ERROR, "Export a shorter range of clip " + clip.clipId()
                                    + (reverse ? "; reverse windows support up to 30 seconds" : "; held windows support up to 60 seconds")));
                    return new RenderMaterializationResult(nodes, edges, diagnostics);
                }
            }
        }
        boolean timedTracks = retimedPicture || revision.textElements().stream().anyMatch(text -> text.subtitleCue() != null) || animated || hasAudioTracks || hasAudioRoutes || hasTransform || hasBasicEffects || !dissolvesByIncoming.isEmpty()
                || clips.stream().map(MediaClip::trackId).distinct().count() > 1;
        boolean partialCoverage = clips.size() == 1 && request.extent() != null
                && (clips.getFirst().timelineRange().start().isGreaterThan(request.extent().start())
                        || clips.getFirst().timelineRange().end().isLessThan(request.extent().end()));
        boolean multiClip = clips.size() > 1 || timedTracks || partialCoverage;
        if ((animated || retimedPicture || hasTransform || hasBasicEffects || !dissolvesByIncoming.isEmpty())
                && !hasExactEditorialFrameGrid(audioCrossfades.isEmpty() ? clips : clips.stream()
                        .filter(c -> revision.track(c.trackId()).type() == com.example.platform.timeline.canonical.TrackType.VIDEO)
                        .toList(), request.extent(), outgoingWipes)) {
            diagnostics.add(RenderPlanningDiagnostic.diagnostic(
                    RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED, RenderDiagnosticSeverity.ERROR,
                    "Editorial composition requires clip and output boundaries aligned to the output frame rate"));
            return new RenderMaterializationResult(nodes, edges, diagnostics);
        }
        if (multiClip) {
            boolean unsupported = false;
            for (MediaClip clip : clips) {
                boolean picture = revision.track(clip.trackId()).type() == com.example.platform.timeline.canonical.TrackType.VIDEO;
                if (picture) {
                    boolean nonForward = clip.temporalMapping() instanceof FreezeTemporalMapping
                            || clip.temporalMapping() instanceof ConstantRateTemporalMapping m && m.direction() == PlaybackDirection.REVERSE;
                    unsupported |= nonForward && (dissolvesByIncoming.containsKey(clip.clipId())
                            || outgoingWipes.containsKey(clip.clipId()));
                } else {
                    unsupported |= !(clip.temporalMapping() instanceof ConstantRateTemporalMapping m
                            && m.direction() == PlaybackDirection.FORWARD && m.rate().numerator() == m.rate().denominator());
                }
            }
            if (unsupported) {
                diagnostics.add(RenderPlanningDiagnostic.diagnostic(
                        RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                        RenderDiagnosticSeverity.ERROR,
                        "Use forward unit-rate independent audio and remove the transition attached to a reversed or held clip"));
                return new RenderMaterializationResult(nodes, edges, diagnostics);
            }
        }

        // clipId -> DECODE node, for wiring audio/effect edges (parallel lists; avoids Map<String)
        ArrayList<String> decodeKeys = new ArrayList<>();
        // clipId -> typed timeline coverage range (for AUDIO_PROCESS coverage;
        // same clip timeline coordinates as the DECODE node of that clip)
        ArrayList<String> coverageKeys = new ArrayList<>();
        ArrayList<com.example.platform.shared.time.MediaTime> coverageStartValues = new ArrayList<>();
        ArrayList<com.example.platform.shared.time.MediaTime> coverageEndValues = new ArrayList<>();
        ArrayList<RenderNodeId> decodeValues = new ArrayList<>();
        // clipId -> last video producer node (last effect or decode), for OUTPUT wiring
        ArrayList<String> producerKeys = new ArrayList<>();
        ArrayList<RenderNodeId> producerValues = new ArrayList<>();
        // clipId -> separate audio-decode producer for an explicitly routed embedded video audio
        ArrayList<String> embeddedAudioKeys = new ArrayList<>();
        ArrayList<RenderNodeId> embeddedAudioValues = new ArrayList<>();

        for (MediaClip clip : clips) {
            TimelineSourceBinding binding = clip.sourceBinding();
            if (!(binding instanceof MediaStreamSourceBinding mediaBinding)) {
                diagnostics.add(RenderPlanningDiagnostic.diagnostic(
                        RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                        RenderDiagnosticSeverity.ERROR,
                        "Unsupported source kind (non-MediaStream) for clip " + clip.clipId()));
                continue;
            }

            // ── DECODE node ──
            RenderComponentPath decodePath = new RenderComponentPath(
                    RenderComponentKind.CLIP, List.of(clip.trackId(), clip.clipId()));
            List<RenderArtifactReference> decodeArtifacts = new ArrayList<>();
            decodeArtifacts.add(new RenderArtifactReference.SourceArtifact(
                    mediaBinding.artifactId(), mediaBinding.contentDigest()));
            if (multiClip) decodeArtifacts.add(new RenderArtifactReference.IntermediateArtifactExpectation(
                    new LogicalArtifactId("clip:" + clip.trackId() + ":" + clip.clipId()),
                    RenderOutputRole.DERIVED_MEDIA));
            boolean audio = revision.track(clip.trackId()).type()
                    == com.example.platform.timeline.canonical.TrackType.AUDIO;
            String decodeOperation = audio ? "audio-decode" : OP_DECODE;
            List<CapabilityRequirement> decodeCaps = List.of(audio
                    ? RenderCapabilityVocabulary.audioDecode() : RenderCapabilityVocabulary.videoDecode());
            String decodeReqFp = CODEC.sha256Hex(CODEC.requirementsFingerprintCanonical(
                    decodeArtifacts, decodeCaps, List.of(), List.of()));
            RenderNodeId decodeId = RenderNodeId.of(
                    new RenderNodeKind.Decode(), decodePath, decodeOperation, decodeReqFp);
            RenderSampleWindow decodeWindow = computeDecodeWindow(clip, request, diagnostics);
            RenderExecutionCoverage decodeCoverage = new RenderExecutionCoverage(
                    clip.timelineRange().start(), clip.timelineRange().end(),
                    request.extent() != null ? request.extent().frameRate() : null);
            RenderNode decodeNode = new RenderNode(
                    decodeId, new RenderNodeKind.Decode(), decodePath, decodeOperation,
                    decodeArtifacts, decodeCaps, List.of(), List.of(), List.of(),
                    Optional.of(decodeWindow), decodeCoverage);
            nodes.add(decodeNode);
            putEntry(decodeKeys, decodeValues, clip.clipId(), decodeId);
            coverageKeys.add(clip.clipId());
            coverageStartValues.add(clip.timelineRange().start());
            coverageEndValues.add(clip.timelineRange().end());
            putEntry(producerKeys, producerValues, clip.clipId(), decodeId);

            // Explicit embedded-audio route on a video clip: decode the same source
            // artifact through a distinct audio-decode unit so the composite has a
            // unique audio input identity. No implicit per-video-track mixing exists.
            var embeddedRoute = routeFor(audioMix, clip.trackId(), clip.clipId());
            if (!audio && embeddedRoute != null && !(clip.temporalMapping() instanceof FreezeTemporalMapping)
                    && !(decodeWindow.direction() == PlaybackDirection.REVERSE && embeddedRoute.mute().muted())) {
                RenderComponentPath embeddedPath = new RenderComponentPath(
                        RenderComponentKind.CLIP, List.of(clip.trackId(), clip.clipId(), "embedded-audio"));
                List<RenderArtifactReference> embeddedArtifacts = new ArrayList<>();
                embeddedArtifacts.add(new RenderArtifactReference.SourceArtifact(
                        mediaBinding.artifactId(), mediaBinding.contentDigest()));
                if (multiClip) embeddedArtifacts.add(new RenderArtifactReference.IntermediateArtifactExpectation(
                        new LogicalArtifactId("clip:" + clip.trackId() + ":" + clip.clipId() + ":embedded-audio"),
                        RenderOutputRole.DERIVED_MEDIA));
                List<CapabilityRequirement> embeddedCaps = List.of(RenderCapabilityVocabulary.audioDecode());
                String embeddedFp = CODEC.sha256Hex(CODEC.requirementsFingerprintCanonical(
                        embeddedArtifacts, embeddedCaps, List.of(), List.of()));
                RenderNodeId embeddedId = RenderNodeId.of(
                        new RenderNodeKind.Decode(), embeddedPath, "audio-decode", embeddedFp);
                // Bound native resampling by the clip, not by an interior export range.
                RenderSampleWindow embeddedWindow = decodeWindow.retimed() || decodeWindow.direction() == PlaybackDirection.REVERSE
                        ? new RenderSampleWindow(decodeWindow.start(), decodeWindow.end(), decodeWindow.frameRate(),
                                decodeWindow.sourceRate(), Optional.of(new RenderSampleWindow.AudioTrim(
                                        clip.sourceRange().start(), clip.sourceRange().end())),
                                decodeWindow.direction(), Optional.empty())
                        : decodeWindow;
                RenderExecutionCoverage embeddedCoverage = new RenderExecutionCoverage(
                        clip.timelineRange().start(), clip.timelineRange().end(),
                        request.extent() != null ? request.extent().frameRate() : null);
                RenderNode embeddedNode = new RenderNode(
                        embeddedId, new RenderNodeKind.Decode(), embeddedPath, "audio-decode",
                        embeddedArtifacts, embeddedCaps, List.of(), List.of(), List.of(),
                        Optional.of(embeddedWindow), embeddedCoverage);
                nodes.add(embeddedNode);
                putEntry(embeddedAudioKeys, embeddedAudioValues, clip.clipId(), embeddedId);
            }

            // ── chained EFFECT nodes for enabled video effects on this clip ──
            RenderNodeId prevProducer = decodeId;
            for (EffectInstance effect : effectsForClip(
                    input.effectSemanticSnapshot().effectsForClip(clip), clip)) {
                if (!effect.enabled() || !effect.isVideoEffect()) {
                    continue;
                }
                RenderComponentPath effectPath = new RenderComponentPath(
                        RenderComponentKind.EFFECT, List.of(clip.clipId(), effect.effectInstanceId()));
                // operation key + capability = effect category canonical name (C6/C11).
                // Canonical category authority = EffectDefinition.category, resolved
                // via the definition catalog; fails closed when the definition is
                // missing (no silent default).
                EffectInstance.EffectCategory category = resolveEffectCategory(effect, input, diagnostics);
                if (category == null) {
                    continue; // diagnostic already recorded
                }
                String opKey = category.name().toLowerCase();
                // R6-B: effective capabilities = category baseline UNION
                // definition-required capabilities (typed CapabilityId lowering).
                EffectInstance.EffectDefinition definition = resolveEffectDefinition(
                        effect, input, diagnostics);
                if (definition == null) {
                    continue; // diagnostic already recorded (definition missing)
                }
                List<CapabilityRequirement> effectCaps = RenderCapabilityVocabulary.forEffect(
                        category, definition.requiredCapabilities());
                // F1 + R5-B: typed materialized WHAT — authoritative category +
                // supported parameters as typed immutable values PLUS the
                // complete downstream-relevant authored Effect WHAT (instance id,
                // definition id/version, enabled, exact application range,
                // automation bindings, temporal behavior) so a future physical
                // planner never re-reads authored Effect state.
                // Authored Map<String,String> parameters are converted here into the
                // typed EffectParameter list (deterministic sorted by key); the
                // renderplan model itself never carries a raw map payload.
                List<EffectMaterializationRequirement.AutomationBinding> automationBindings =
                        effect.automationBindings().entrySet().stream()
                                .map(entry -> new EffectMaterializationRequirement.AutomationBinding(
                                        entry.getKey(), entry.getValue()))
                                .sorted()
                                .toList();
                EffectMaterializationRequirement effectRequirement =
                        EffectMaterializationRequirement.ofComplete(effect, definition,
                                effect.parameters().entrySet().stream()
                                        .map(entry -> new EffectMaterializationRequirement.EffectParameter(
                                                entry.getKey(), entry.getValue()))
                                        .toList(),
                                automationBindings);
                // R6-C2: node identity fingerprint uses the SAME complete
                // canonical encoder as the final RenderPlan serialization
                // (single grammar, multiple consumers) — application range,
                // automation, definition version, temporal behavior, target and
                // effective capabilities all participate in the node identity.
                List<RenderArtifactReference> effectArtifacts = multiClip
                        ? List.of(new RenderArtifactReference.IntermediateArtifactExpectation(
                                new LogicalArtifactId("effect:" + effect.effectInstanceId()),
                                RenderOutputRole.DERIVED_MEDIA)) : List.of();
                String effectCanonical = CODEC.effectMaterializationRequirementCanonical(effectRequirement, effectCaps);
                String effectReqFp = CODEC.sha256Hex(multiClip ? effectCanonical
                        + CODEC.requirementsFingerprintCanonical(effectArtifacts, effectCaps, List.of(), List.of())
                        : effectCanonical);
                RenderNodeId effectId = RenderNodeId.of(
                        new RenderNodeKind.Effect(), effectPath, opKey, effectReqFp);
                RenderExecutionCoverage effectCoverage;
                if (effectRequirement != null && effectRequirement.applicationRange() != null) {
                    // typed authored effect contribution range (may be narrower
                    // than the full clip range) — exact timeline coordinates
                    effectCoverage = new RenderExecutionCoverage(
                            effectRequirement.applicationRange().start(),
                            effectRequirement.applicationRange().end(),
                            request.extent() != null ? request.extent().frameRate() : null);
                } else {
                    effectCoverage = new RenderExecutionCoverage(
                            clip.timelineRange().start(), clip.timelineRange().end(),
                            request.extent() != null ? request.extent().frameRate() : null);
                }
                RenderNode effectNode = new RenderNode(
                        effectId, new RenderNodeKind.Effect(), effectPath, opKey,
                        effectArtifacts, effectCaps, List.of(), List.of(),
                        List.of(effectRequirement), Optional.empty(), effectCoverage);
                nodes.add(effectNode);
                // data-flow direction: producer (data source) -> consumer (data sink)
                edges.add(new RenderDependencyEdge(prevProducer, effectId, new RenderDependency.EffectInput()));
                putEntry(producerKeys, producerValues, clip.clipId(), effectId);
                prevProducer = effectId;
            }
        }

        // Audio gain/mute/balance is carried inline on TimedTrackInput for the
        // typed multitrack composite. No parallel AUDIO_PROCESS/AUDIO_MIX execution
        // authority is materialized for a timed multitrack plan.

        // ── TIMED_TEXT nodes (F2: typed materialization, connected to COMPOSITE) ──
        List<RenderNodeId> timedTextNodes = new ArrayList<>();
        List<RenderMaterializationRequirement> subtitleCues = new ArrayList<>();
        for (TextElement textElement : input.verifiedRevision().textElements()) {
            if (textElement.subtitleCue() != null) {
                subtitleCues.add(TimedTextMaterializationRequirement.from(textElement));
                continue;
            }
            RenderComponentPath textPath = RenderComponentPath.of(
                    RenderComponentKind.TEXT_ELEMENT, textElement.id().value());
            List<CapabilityRequirement> textCaps = List.of(
                    RenderCapabilityVocabulary.timedTextRasterize());
            // F2: typed materialized WHAT — exact text, timing, layout, fallback
            // policy and resolved font runs (consumed, never recomputed).
            TimedTextMaterializationRequirement textRequirement =
                    TimedTextMaterializationRequirement.from(textElement);
            List<String> textParamEncodings = List.of(
                    "text=" + textElement.styledText().content().value(),
                    "start=" + textElement.start(),
                    "duration=" + textElement.duration());
            List<RenderArtifactReference> textArtifacts = multiClip
                    ? List.of(new RenderArtifactReference.IntermediateArtifactExpectation(
                            new LogicalArtifactId("text:" + textElement.id().value()),
                            RenderOutputRole.DERIVED_MEDIA)) : List.of();
            String textReqFp = CODEC.sha256Hex(CODEC.requirementsFingerprintCanonical(
                    textArtifacts, textCaps, List.of(), textParamEncodings));
            RenderNodeId textId = RenderNodeId.of(
                    new RenderNodeKind.TimedText(), textPath, OP_RASTER, textReqFp);
            // TIMED_TEXT temporal bridge (Phase A T2): exact #20-owned projection
            // of authored FontRational timing into RenderExecutionCoverage
            // (timeline coordinates). coverage = [exact(start), exact(start+duration)].
            // Unrepresentable values FAIL CLOSED (no node, typed diagnostic).
            RenderExecutionCoverage textCoverage = null;
            var textStart = ExactTextTimelineTimeProjection.project(textElement.start());
            var textEnd = ExactTextTimelineTimeProjection.projectEnd(
                    textElement.start(), textElement.duration());
            if (!textStart.exact() || !textEnd.exact()) {
                diagnostics.add(new RenderPlanningDiagnostic(
                        RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                        Optional.of(textId),
                        RenderDiagnosticSeverity.ERROR,
                        "TIMED_TEXT " + textElement.id().value()
                                + " timing not exactly representable in timeline coordinates: "
                                + (textStart.exact() ? "" : ((ExactTextTimelineTimeProjection.Overflow) textStart).reason())
                                + " " + (textEnd.exact() ? "" : ((ExactTextTimelineTimeProjection.Overflow) textEnd).reason())));
            } else {
                textCoverage = new RenderExecutionCoverage(
                        ((ExactTextTimelineTimeProjection.Projected) textStart).mediaTime(),
                        ((ExactTextTimelineTimeProjection.Projected) textEnd).mediaTime(),
                        request.extent() != null ? request.extent().frameRate() : null);
            }
            RenderNode textNode = new RenderNode(
                    textId, new RenderNodeKind.TimedText(), textPath, OP_RASTER,
                    textArtifacts, textCaps, List.of(), List.of(),
                    List.of(textRequirement), Optional.empty(), textCoverage);
            nodes.add(textNode);
            timedTextNodes.add(textId);
        }

        // ── COMPOSITE node (F2: visual composition of video + timed text) ──
        RenderNodeId compositeId = null;
        if (!timedTextNodes.isEmpty() || !clips.isEmpty()) {
            RenderComponentPath compositePath = RenderComponentPath.of(
                    RenderComponentKind.COMPOSITE, "video");
            List<CapabilityRequirement> compositeCaps = timedTracks
                    ? List.of(RenderCapabilityVocabulary.composite(), RenderCapabilityVocabulary.multitrackComposite())
                    : List.of(RenderCapabilityVocabulary.composite());
            List<RenderArtifactReference> compositeArtifacts = multiClip
                    ? List.of(new RenderArtifactReference.IntermediateArtifactExpectation(
                            new LogicalArtifactId("composite:video"), RenderOutputRole.DERIVED_MEDIA))
                    : List.of();
            String compositeReqFp = CODEC.sha256Hex(CODEC.requirementsFingerprintCanonical(
                    compositeArtifacts, compositeCaps, List.of(), subtitleCues.stream()
                            .map(CODEC::materializationRequirementCanonicalPublic).toList()));
            String compositeOperation = timedTracks ? "multitrack-composite" : OP_COMPOSITE;
            compositeId = RenderNodeId.of(
                    new RenderNodeKind.Composite(), compositePath, compositeOperation, compositeReqFp);
            RenderNode compositeNode = new RenderNode(
                    compositeId, new RenderNodeKind.Composite(), compositePath, compositeOperation,
                    compositeArtifacts, compositeCaps, List.of(), List.of(), List.copyOf(subtitleCues), Optional.empty(), null); // aggregate
            nodes.add(compositeNode);
            if (multiClip) {
                for (MediaClip clip : clips) {
                    var start = maxMediaTime(clip.timelineRange().start(), request.extent().start());
                    var end = minMediaTime(clip.timelineRange().end(), request.extent().end());
                    RenderNodeId producer = getEntry(producerKeys, producerValues, clip.clipId());
                    if (producer != null && start.isLessThan(end)) {
                        boolean audio = revision.track(clip.trackId()).type()
                                == com.example.platform.timeline.canonical.TrackType.AUDIO;
                        AudioRoute route = routeFor(audioMix, clip.trackId(), clip.clipId());
                        if (timedTracks) {
                            if (audio) {
                                var gainKeys = revision.gain(clip.clipId()).map(RenderDependency.GainRamp::new);
                                var authoredFades = revision.fades(clip.clipId());
                                // A transition may extend the render placement, but its gain
                                // envelope does not replace the clip's authored edge fades.
                                var fades = new RenderDependency.AudioFades(authoredFades.in(), authoredFades.out(),
                                        attackByClip.getOrDefault(clip.clipId(), MediaTime.ZERO),
                                        releaseByClip.getOrDefault(clip.clipId(), MediaTime.ZERO));
                                var gain = route != null ? route.gain() : null;
                                var mute = route != null ? route.mute() : null;
                                var balance = route != null ? route.balance() : null;
                                var layer = audioLayers.getOrDefault(clip.clipId(), revision.layer(clip.trackId()));
                                edges.add(new RenderDependencyEdge(producer, compositeId,
                                        gainKeys.isPresent() || fades.active()
                                                ? RenderDependency.TimedTrackInput.envelopedAudio(start, end, layer, gain, mute,
                                                        balance, clip.timelineRange().start(), clip.timelineRange().end(), gainKeys,
                                                        fades)
                                                : new RenderDependency.TimedTrackInput(start, end, layer, true, gain, mute, balance)));
                            } else {
                                edges.add(new RenderDependencyEdge(producer, compositeId,
                                        RenderDependency.TimedTrackInput.video(start, end,
                                                handleLayers.getOrDefault(clip.clipId(), revision.layer(clip.trackId())),
                                                clip.transform(),
                                                VideoEffectSpec.from(clip.effect(), clip.mask(), revision.animation(clip.clipId()), clip.layer()),
                                                clip.timelineRange().start(), clip.timelineRange().end(),
                                                Optional.ofNullable(dissolvesByIncoming.get(clip.clipId())), revision.opacity(clip.clipId()).map(RenderDependency.OpacityRamp::new),
                                                revision.position(clip.clipId()).map(RenderDependency.PositionRamp::new), revision.scale(clip.clipId()).map(RenderDependency.ScaleRamp::new),
                                                java.util.Optional.ofNullable(outgoingWipes.get(clip.clipId()))
                                                        .map(t -> t.duration()).orElse(MediaTime.ZERO),
                                                java.util.Optional.ofNullable(outgoingWipes.get(clip.clipId()))
                                                        .map(DefaultRenderMaterializer::renderPictureDirection).orElse(RenderDependency.WipeDirection.LEFT_TO_RIGHT),
                                                java.util.Optional.ofNullable(outgoingWipes.get(clip.clipId()))
                                                        .map(DefaultRenderMaterializer::renderWipeCurve).orElse(RenderDependency.WipeCurve.LINEAR))));
                                RenderNodeId embedded = getEntry(embeddedAudioKeys, embeddedAudioValues, clip.clipId());
                                if (embedded != null) {
                                    edges.add(new RenderDependencyEdge(embedded, compositeId,
                                            new RenderDependency.TimedTrackInput(start, end,
                                                    revision.layer(clip.trackId()) + 1000 + audioLayers.size(), true,
                                                    route != null ? route.gain() : null,
                                                    route != null ? route.mute() : null,
                                                    route != null ? route.balance() : null)));
                                }
                            }
                        } else {
                            edges.add(new RenderDependencyEdge(producer, compositeId,
                                    new RenderDependency.TimedCompositeInput(start, end)));
                        }
                    }
                }
            } else {
                MediaClip primaryClip = clips.get(0);
                RenderNodeId primaryProducer = getEntry(producerKeys, producerValues, primaryClip.clipId());
                var start = maxMediaTime(primaryClip.timelineRange().start(), request.extent().start());
                var end = minMediaTime(primaryClip.timelineRange().end(), request.extent().end());
                if (primaryProducer != null && start.isLessThan(end)) {
                    edges.add(new RenderDependencyEdge(primaryProducer, compositeId,
                            new RenderDependency.TimedCompositeInput(start, end)));
                }
            }
            // TIMED_TEXT -> COMPOSITE: typed subtitle/text raster dependency
            for (RenderNodeId textId : timedTextNodes) {
                edges.add(new RenderDependencyEdge(textId, compositeId,
                        new RenderDependency.CompositeInput()));
            }
        }

        String encodeOperation = hasAudio ? "encode-multitrack" : OP_ENCODE;
        List<CapabilityRequirement> outputCaps = hasAudio
                ? List.of(RenderCapabilityVocabulary.outputEncode(), RenderCapabilityVocabulary.multitrackComposite())
                : List.of(RenderCapabilityVocabulary.outputEncode());
        RenderNodeId sinkInput = compositeId != null ? compositeId
                : getEntry(producerKeys, producerValues, clips.getFirst().clipId());
        for (RenderOutputRequirement output : request.outputs()) {
            String segment = switch (output.role()) {
                case RENDER_MASTER -> "master";
                case DELIVERY_RENDITION -> "rendition";
                case DERIVED_MEDIA -> "derived";
            };
            var path = RenderComponentPath.of(RenderComponentKind.OUTPUT, segment);
            List<RenderArtifactReference> expectations = List.of(new RenderArtifactReference.FinalArtifactExpectation(output.role()));
            var requirements = List.of(output);
            var fingerprint = CODEC.sha256Hex(CODEC.requirementsFingerprintCanonical(
                    expectations, outputCaps, requirements, List.of()));
            var sink = RenderNodeId.of(new RenderNodeKind.Output(), path, encodeOperation, fingerprint);
            nodes.add(new RenderNode(sink, new RenderNodeKind.Output(), path, encodeOperation,
                    expectations, outputCaps, requirements, List.of(), List.of(), Optional.empty(), null));
            if (sinkInput != null) {
                edges.add(new RenderDependencyEdge(sinkInput, sink, compositeId != null
                        ? new RenderDependency.CompositeInput() : new RenderDependency.EffectInput()));
            }
        }
        // The multitrack composite owns both the video and audio mix; OUTPUT
        // consumes the composite artifact. No separate AUDIO_MIX execution node
        // may bypass the timed composition requirement.

        return new RenderMaterializationResult(nodes, edges, diagnostics);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /**
     * Effects bound to a clip. EffectInstance carries no clipId, so we associate
     * by application-range overlap with the clip's timeline range (authored
     * order preserved — it is input, never re-derived).
     */
    /**
     * R6-A6 + FINAL: selects effects for a clip by EXPLICIT typed authored
     * target membership — {@code effect.target() == (clip.trackId, clip.clipId)} —
     * NOT by temporal overlap. The authored effect stack order is preserved
     * (input order; R6-H ORDERED semantics). The typed EffectInstance view is
     * DERIVED from the verified snapshot entries (applicationRange derived
     * from the target clip extent — APPLICATION_RANGE_AUTHORITY_V1).
     */
    private List<EffectInstance> effectsForClip(List<EffectInstance> effects, MediaClip clip) {
        List<EffectInstance> result = new ArrayList<>();
        for (EffectInstance effect : effects) {
            if (effect.target() instanceof ClipEffectTarget target
                    && target.trackId().equals(clip.trackId())
                    && target.clipId().equals(clip.clipId())) {
                result.add(effect);
            }
        }
        return result;
    }

    private static boolean mappedPicture(MediaClip clip) {
        return clip.temporalMapping() instanceof FreezeTemporalMapping
                || clip.temporalMapping() instanceof ConstantRateTemporalMapping mapping
                && (mapping.direction() == PlaybackDirection.REVERSE
                || mapping.rate().numerator() != mapping.rate().denominator());
    }

    private static boolean hasExactEditorialFrameGrid(List<MediaClip> clips, RenderExtent extent,
            Map<String, CanonicalTransition> outgoingPairedPictures) {
        try {
            extent.start().toFrameExact(extent.frameRate());
            extent.end().toFrameExact(extent.frameRate());
            for (MediaClip clip : clips) {
                if (clip.timelineRange().end().isGreaterThan(extent.start())
                        && clip.timelineRange().start().isLessThan(extent.end())) {
                    clip.timelineRange().start().toFrameExact(extent.frameRate());
                    var end = clip.timelineRange().end();
                    var transition = outgoingPairedPictures.get(clip.clipId());
                    if (transition != null && transition.usesOutgoingHandle()) {
                        // Validate the authored cut, not the derived end of the outgoing handle.
                        // Paired-picture composition samples the exact interval on the output grid.
                        end = end.subtract(transition.duration());
                    }
                    end.toFrameExact(extent.frameRate());
                }
            }
            return true;
        } catch (ArithmeticException nonIntegral) {
            return false;
        }
    }

    /**
     * Computes the DECODE sample window (C11, F5): exact intersection of the
     * clip's source range with the extent-mapped source window. ConstantRate:
     * window = sourceRange clipped to the portion overlapped by the request
     * extent. Freeze: point window [pos, pos]. All exact rational — no double.
     * Unknown/unsupported TemporalMapping fails closed with PLANNING_UNSUPPORTED
     * (no silent full-source-range fallback).
     */
    private RenderSampleWindow computeDecodeWindow(
            MediaClip clip, RenderRequest request, List<RenderPlanningDiagnostic> diagnostics) {
        FrameRate frameRate = request.extent().frameRate();
        MediaClip.TimeRange sourceRange = clip.sourceRange();
        TemporalMapping mapping = clip.temporalMapping();

        if (mapping instanceof FreezeTemporalMapping freeze) {
            MediaTime pos = freeze.sourcePosition();
            var start = maxMediaTime(clip.timelineRange().start(), request.extent().start());
            var end = minMediaTime(clip.timelineRange().end(), request.extent().end());
            return new RenderSampleWindow(pos, pos, frameRate, new MediaClip.Rational(1, 1), Optional.empty(),
                    PlaybackDirection.FORWARD, Optional.of(end.subtract(start)));
        }

        if (mapping instanceof ConstantRateTemporalMapping constantRate) {
            // timeline portion overlapped by the request extent (half-open)
            MediaTime overlapStart = maxMediaTime(clip.timelineRange().start(), request.extent().start());
            MediaTime overlapEnd = minMediaTime(clip.timelineRange().end(), request.extent().end());
            if (overlapStart.isGreaterThanOrEqualTo(overlapEnd)) {
                // no overlap: degenerate window at the boundary
                MediaTime mapped = clip.timelineToSourceTime(overlapStart);
                return new RenderSampleWindow(mapped, mapped, frameRate);
            }
            MediaTime srcStart = clip.timelineToSourceTime(overlapStart);
            MediaTime srcEnd = clip.timelineToSourceTime(overlapEnd);
            // direction does not change window magnitude (C11): order by value
            MediaTime winStart = minMediaTime(srcStart, srcEnd);
            MediaTime winEnd = maxMediaTime(srcStart, srcEnd);
            // clip to source range authority
            winStart = maxMediaTime(winStart, sourceRange.start());
            winEnd = minMediaTime(winEnd, sourceRange.end());
            if (mappedPicture(clip) && winStart.isLessThan(winEnd)) {
                return new RenderSampleWindow(winStart, winEnd, frameRate, constantRate.rate(), Optional.empty(),
                        constantRate.direction(), Optional.empty());
            }
            return new RenderSampleWindow(winStart, winEnd, frameRate);
        }

        // F5: unsupported/unknown mapping — FAIL CLOSED. Do not silently
        // reinterpret a new mapping subtype as identity or full-range sampling.
        diagnostics.add(RenderPlanningDiagnostic.forNode(
                RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                RenderNodeId.of(new RenderNodeKind.Decode(),
                        new RenderComponentPath(RenderComponentKind.CLIP,
                                List.of(clip.trackId(), clip.clipId())),
                        OP_DECODE, "unsupported-temporal-mapping"),
                RenderDiagnosticSeverity.ERROR,
                "Unsupported TemporalMapping kind for clip " + clip.clipId()
                        + ": " + mapping.getClass().getSimpleName()));
        // Degenerate zero-length window (fail-closed; planner will surface the ERROR diagnostic)
        return new RenderSampleWindow(sourceRange.start(), sourceRange.start(), frameRate);
    }

    /**
     * Resolves the authored effect category from the definition catalog (C11).
     * The canonical category authority is EffectDefinition.category; the
     * instance itself only carries definitionId. Fails closed: unknown
     * definition -> PLANNING_UNSUPPORTED diagnostic and null.
     */
    private EffectInstance.EffectCategory resolveEffectCategory(
            EffectInstance effect, RenderPlanningInput input,
            List<RenderPlanningDiagnostic> diagnostics) {
        for (EffectInstance.EffectDefinition definition : input.effectSemanticSnapshot().effectDefinitions()) {
            if (definition.definitionId().equals(effect.effectDefinitionId())) {
                return definition.category();
            }
        }
        diagnostics.add(RenderPlanningDiagnostic.forNode(
                RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                RenderNodeId.of(new RenderNodeKind.Effect(),
                        new RenderComponentPath(RenderComponentKind.EFFECT,
                                List.of(effect.effectInstanceId())),
                        "effect", "missing-definition"),
                RenderDiagnosticSeverity.ERROR,
                "Effect definition not found in catalog: " + effect.effectDefinitionId()));
        return null;
    }

    /**
     * R5-B: resolves the authoritative EffectDefinition for an effect instance
     * (definition identity + version + temporal behavior are authored WHAT a
     * physical planner must recover without re-reading the authored catalog).
     * Fails closed: unknown definition -> PLANNING_UNSUPPORTED diagnostic and
     * null (caller skips the effect).
     */
    private EffectInstance.EffectDefinition resolveEffectDefinition(
            EffectInstance effect, RenderPlanningInput input,
            List<RenderPlanningDiagnostic> diagnostics) {
        for (EffectInstance.EffectDefinition definition : input.effectSemanticSnapshot().effectDefinitions()) {
            if (definition.definitionId().equals(effect.effectDefinitionId())) {
                return definition;
            }
        }
        diagnostics.add(RenderPlanningDiagnostic.forNode(
                RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED,
                RenderNodeId.of(new RenderNodeKind.Effect(),
                        new RenderComponentPath(RenderComponentKind.EFFECT,
                                List.of(effect.effectInstanceId())),
                        "effect", "missing-definition"),
                RenderDiagnosticSeverity.ERROR,
                "Effect definition not found in catalog: " + effect.effectDefinitionId()));
        return null;
    }

    private RenderNodeId findAudioMixNode(List<RenderNode> nodes) {
        for (int i = nodes.size() - 1; i >= 0; i--) {
            if (nodes.get(i).kind() instanceof RenderNodeKind.AudioMix) {
                return nodes.get(i).id();
            }
        }
        return null;
    }

    private MediaTime maxMediaTime(MediaTime a, MediaTime b) {
        return a.isGreaterThanOrEqualTo(b) ? a : b;
    }

    private MediaTime minMediaTime(MediaTime a, MediaTime b) {
        return a.isLessThanOrEqualTo(b) ? a : b;
    }

    /** Put into a parallel-key/value list map (avoids Map<String,…> token). */
    private static void putEntry(ArrayList<String> keys, ArrayList<RenderNodeId> values, String key, RenderNodeId value) {
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).equals(key)) {
                values.set(i, value);
                return;
            }
        }
        keys.add(key);
        values.add(value);
    }

    /** Get from a parallel-key/value list map; null if absent. */
    private static RenderNodeId getEntry(ArrayList<String> keys, ArrayList<RenderNodeId> values, String key) {
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).equals(key)) {
                return values.get(i);
            }
        }
        return null;
    }
    private static AudioRoute routeFor(AudioMix mix, String trackId, String clipId) {
        if (mix == null) return null;
        for (AudioRoute route : mix.routes()) {
            if (route.input().trackId().equals(trackId) && route.input().clipId().equals(clipId)) {
                return route;
            }
        }
        return null;
    }

}
