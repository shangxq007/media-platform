package com.example.platform.config.render;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.app.ArtifactApplicationService.ArtifactAccessException;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.render.domain.renderplan.RenderArtifactReference.SourceArtifact;
import com.example.platform.render.domain.renderplan.RenderComponentKind;
import com.example.platform.render.domain.renderplan.RenderGraph;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.render.domain.renderplan.RenderSampleWindow;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.bmfprovider.BmfProviderPlugin;
import com.example.platform.execution.planning.PictureProcessing;
import java.math.BigInteger;
import java.util.HashMap;

import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineTrack;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Extracts the distinct source {@link ArtifactId}s referenced by a canonical
 * {@link TimelineDocument}'s clips.
 *
 * <p>Read-only projection over the canonical timeline accessors; with immutable facts resolved by exact pin during admission. Deduplication is order-preserving so the result is deterministic.
 */
public final class RenderSourceArtifacts {

    private RenderSourceArtifacts() {
    }

    /** The distinct, order-preserving source artifact ids declared by the document's clips. */
    public static List<ArtifactId> artifactIds(TimelineDocument document) {
        Objects.requireNonNull(document, "document");
        Set<ArtifactId> ids = new LinkedHashSet<>();
        for (TimelineTrack track : document.getTracks()) {
            for (TimelineClip clip : track.clips()) {
                String artifactId = clip.getArtifactId();
                if (artifactId != null && !artifactId.isBlank()) {
                    ids.add(new ArtifactId(artifactId));
                }
            }
        }
        return List.copyOf(ids);
    }

    /** Check the exact clip and kind of each compiled source edge, including routed embedded audio. */
    static void requireExecutableStreams(TimelineDocument document, RenderGraph graph,String tenant,String project,
            ArtifactSourceFactsQuery sourceFacts,long reverseWorkspaceBytes) {
        pictureBindings(document,graph,tenant,project,sourceFacts,reverseWorkspaceBytes,false);
    }

    static java.util.Map<com.example.platform.render.domain.renderplan.RenderNodeId,com.example.platform.execution.planning.PictureProcessing> pictureBindings(TimelineDocument document, RenderGraph graph, String tenant,
            String project, ArtifactSourceFactsQuery sourceFacts, long reverseWorkspaceBytes, boolean sdr) {
        record ClipKey(String track, String clip) {}
        record AuthoredSource(TrackType type, TimelineClip clip) {}
        var clips = new HashMap<ClipKey, AuthoredSource>();
        for (var track : document.getTracks()) {
            for (var clip : track.clips()) {
                clips.put(new ClipKey(track.trackId(), clip.getClipId().value()), new AuthoredSource(track.type(), clip));
            }
        }
        var cache = new HashMap<SourceArtifact, ArtifactSourceFacts>();
        var audioCache = new HashMap<SourceArtifact, ArtifactSourceFacts>();
        var rasterCache = new HashMap<SourceArtifact, ArtifactSourceFacts>();
        var readable = new java.util.HashSet<SourceArtifact>();
        var result = new HashMap<com.example.platform.render.domain.renderplan.RenderNodeId,com.example.platform.execution.planning.PictureProcessing>();
        for (var node : graph.nodes()) {
            if (sdr && ("encode-multitrack".equals(node.operationKey()) || "encode".equals(node.operationKey())))
                result.put(node.id(),new com.example.platform.execution.planning.PictureProcessing(0,null,"limited","bt601",true));
            for (var reference : node.artifactReferences()) {
                if (!(reference instanceof SourceArtifact pin)) continue;
                var path = node.componentPath().segments();
                boolean embedded = path.size() == 3 && path.get(2).equals("embedded-audio");
                if (node.componentPath().kind() != RenderComponentKind.CLIP || (path.size() != 2 && !embedded)) {
                    throw new IllegalArgumentException("Unsupported compiled source path");
                }
                var authored = clips.get(new ClipKey(path.get(0), path.get(1)));
                if (authored == null || !pin.artifactId().value().equals(authored.clip().getArtifactId())
                        || !pin.contentDigest().matches(ContentDigest.sha256(authored.clip().getContentDigest()))) {
                    throw new IllegalArgumentException("Compiled source differs from revision clip pin");
                }
                if (readable.add(pin)) {
                    try { sourceFacts.requireOriginal(tenant,project,pin.artifactId(),pin.contentDigest()); }
                    catch (ArtifactAccessException | IllegalArgumentException | IllegalStateException missing) {
                        throw new RevisionRenderPlanningAndBindingService.SemanticRejection("REQUIRED_MASTER_UNAVAILABLE",
                                "Clip "+path.get(1)+" requires original "+pin.artifactId().value()+" with digest "+pin.contentDigest().canonicalValue()
                                        +". Restore those exact bytes to export this revision.");
                    }
                }
                var kind = switch (authored.type()) {
                    case VIDEO -> embedded ? ArtifactSourceFacts.Kind.AUDIO : ArtifactSourceFacts.Kind.VIDEO;
                    case AUDIO -> ArtifactSourceFacts.Kind.AUDIO;
                    default -> throw new IllegalArgumentException("Unsupported media track kind");
                };
                var reverse = node.requiredSampleWindow().filter(window -> kind == ArtifactSourceFacts.Kind.VIDEO
                        && window.direction() == PlaybackDirection.REVERSE);
                var facts = (embedded ? audioCache : reverse.isPresent() ? rasterCache : cache).computeIfAbsent(pin,
                        key -> verifiedFacts(tenant, project, sourceFacts, key, embedded, reverse.isPresent(), path.get(1)));
                String selectedId = authored.clip().getMediaStreamId();
                if (embedded) {
                    var window = node.requiredSampleWindow().orElseThrow(RenderSourceArtifacts::audioCoverageUnavailable);
                    facts.routedVideoIssue(selectedId, window.start(), window.end()).ifPresent(issue -> {
                        String code = switch (issue.kind()) {
                            case STREAM_SELECTION -> "SOURCE_STREAM_AMBIGUOUS";
                            case COVERAGE -> "SOURCE_AUDIO_COVERAGE_UNAVAILABLE";
                        };
                        throw new RevisionRenderPlanningAndBindingService.SemanticRejection(code, issue.message());
                    });
                } else if (selectedId == null || facts.executableStreamIssue(kind, Optional.of(selectedId)).isPresent()) {
                    throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_STREAM_AMBIGUOUS",
                            "Render requires one unambiguous selected source stream of the requested kind");
                }
                if (!embedded && selectedId!=null && node.requiredSampleWindow().isPresent()) {
                    var span = node.requiredSampleWindow().orElseThrow();
                    var observed = facts.streams().stream().filter(s->s.streamId().equals(selectedId)).findFirst().orElseThrow();
                    var coverage = observed.decodedCoverage();
                    if (!observed.stillImage() && coverage!=null) {
                        boolean gap=span.isFreezePoint() ? coverage.intervals().stream().noneMatch(i->i.start().compareTo(span.start())<=0 && i.end().compareTo(span.start())>0)
                                : coverage.firstMissing(span.start(),span.end()).isPresent();
                        if (gap) throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_COVERAGE_UNAVAILABLE",
                                "Source "+pin.artifactId().value()+" stream "+selectedId+" does not cover ["+span.start()+", "+span.end()+"). Select a covered interval.");
                    }
                }
                if (kind==ArtifactSourceFacts.Kind.VIDEO) {
                    var stream = facts.streams().stream().filter(s->s.streamId().equals(selectedId)).findFirst().orElseThrow();
                    var e = stream.evidence();
                    if (e == null && !stream.stillImage() && (sdr || stream.nativePictureRaster() == null
                            || !Boolean.TRUE.equals(stream.nativePictureRaster().uprightSquarePixels()))) {
                        var detailed = sourceFacts.findForRepresentation(tenant,project,pin.artifactId(),pin.contentDigest());
                        stream = detailed.flatMap(f->f.streams().stream().filter(s->s.streamId().equals(selectedId)).findFirst()).orElse(stream);
                        e = stream.evidence();
                    }
                    if (e!=null && e.conflictingColorSignals())
                        throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_COLOR_CONFLICT",
                                "Clip "+path.get(1)+" has conflicting container and elementary color signals. Correct the source declarations.");
                    boolean transform = e!=null && (e.displayRotationDegrees()!=null && e.displayRotationDegrees()!=0
                            || e.sampleAspectRatio()!=null && !"1:1".equals(e.sampleAspectRatio()));
                    var display = intermediateGrid(stream, transform, path.get(1));
                    if (reverse.isPresent()) {
                        var raster = stream.nativePictureRaster();
                        if (raster == null) throw missingRaster(path.get(1));
                        requireReverseWorkspace(path.get(1), raster, reverse.orElseThrow(), reverseWorkspaceBytes,
                                display != null && display.needsFullChromaIntermediate());
                    }
                    var firstPicture = stream.decodedCoverage()==null || stream.decodedCoverage().intervals().isEmpty()
                            ? com.example.platform.shared.time.MediaTime.ZERO : stream.decodedCoverage().intervals().getFirst().start();
                    if (display != null || sdr || firstPicture.isGreaterThan(com.example.platform.shared.time.MediaTime.ZERO)) {
                        int clockScale = 1;
                        if (firstPicture.isGreaterThan(com.example.platform.shared.time.MediaTime.ZERO)) {
                            if (e==null) {
                                var detail=sourceFacts.findForRepresentation(tenant,project,pin.artifactId(),pin.contentDigest());
                                e=detail.flatMap(f->f.streams().stream().filter(s->s.streamId().equals(selectedId)).findFirst())
                                        .map(ArtifactSourceFacts.Stream::evidence).orElse(null);
                            }
                            if (e==null || e.nativeTimeBase()==null)
                                throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_CLOCK_UNVERIFIED",
                                        "Clip "+path.get(1)+" requires a verified native video clock.");
                            var tick=BigInteger.valueOf(com.example.platform.shared.time.MediaTime.parse(e.nativeTimeBase()).timeScale());
                            var lead=BigInteger.valueOf(firstPicture.timeScale());
                            var scale=tick.divide(tick.gcd(lead)).multiply(lead);
                            if (scale.bitLength()>31) throw new RevisionRenderPlanningAndBindingService.SemanticRejection(
                                    "SOURCE_CLOCK_UNREPRESENTABLE","Clip "+path.get(1)+" requires a finer exact media clock.");
                            clockScale=scale.intValueExact();
                        }
                        var matrix = e==null ? null : e.matrix();
                        var range = e==null ? null : e.colorRange();
                        if (sdr && e!=null && (!supported(e.primaries(),"bt709") || !supported(e.transfer(),"bt709")
                                || !supported(matrix,"bt709","bt470bg","smpte170m") || !supported(range,"tv","pc")))
                            throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_SDR_CONVERSION_UNAVAILABLE",
                                    "Clip "+path.get(1)+" has a color description outside the SDR profile.");
                        String inputMatrix = matrix==null ? "unknown" : matrix.equals("bt709") ? "bt709" : "bt601";
                        String inputRange = range==null ? "unknown" : range.equals("pc") ? "full" : "limited";
                        result.put(node.id(),new com.example.platform.execution.planning.PictureProcessing(transform ? e.displayRotationDegrees() : 0,
                                display,inputRange,inputMatrix,sdr,firstPicture,clockScale));
                    }
                }
            }
        }
        return java.util.Map.copyOf(result);
    }

    static PictureProcessing.DisplayGrid intermediateGrid(ArtifactSourceFacts.Stream stream, boolean transform, String clip) {
        var evidence = stream.evidence();
        var raster = stream.nativePictureRaster();
        boolean nativeOdd = !stream.stillImage() && raster != null && ((raster.width() | raster.height()) & 1) != 0;
        int width;
        int height;
        if (evidence != null && evidence.displayWidth() != null && evidence.displayHeight() != null
                && evidence.displayRotationDegrees() != null && (transform || !stream.stillImage()
                && "1:1".equals(evidence.sampleAspectRatio()))) {
            width = evidence.displayWidth();
            height = evidence.displayHeight();
        } else if (!transform && nativeOdd && Boolean.TRUE.equals(raster.uprightSquarePixels())) {
            // A historical observation can verify native geometry without the detailed display fields.
            width = raster.width();
            height = raster.height();
        } else if (transform || nativeOdd || evidence != null && evidence.displayMatrix() != null
                && !stream.editableDisplayGeometry()) {
            throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_DISPLAY_UNSUPPORTED",
                    "Clip "+clip+" needs a supported quarter turn and verified positive sample aspect.");
        } else {
            return null;
        }
        if (!transform && ((width | height) & 1) == 0) return null;
        try {
            return new PictureProcessing.DisplayGrid(width, height);
        } catch (IllegalArgumentException outsideLimits) {
            throw new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_DISPLAY_UNSUPPORTED",
                    "Clip "+clip+" requires a "+width+"x"+height+" editing grid outside the supported dimensions.");
        }
    }

    private static boolean supported(String value,String... values) {
        return value==null || java.util.Arrays.asList(values).contains(value);
    }

    private static void requireReverseWorkspace(String clip, ArtifactSourceFacts.NativePictureRaster raster,
            RenderSampleWindow sample, long byteLimit, boolean fullChroma) {
        var rate = sample.frameRate();
        var duration = sample.end().subtract(sample.start())
                .multiplyRational(sample.sourceRate().denominator(), sample.sourceRate().numerator());
        if (rate.numerator().compareTo(BigInteger.valueOf(rate.denominator()).multiply(BigInteger.valueOf(120))) > 0) {
            throw new RevisionRenderPlanningAndBindingService.SemanticRejection("REVERSE_PICTURE_RESOURCE_LIMIT",
                    "Clip " + clip + " supports reverse export up to 120 fps. Lower the output frame rate.");
        }
        var numerator = BigInteger.valueOf(duration.ticks()).multiply(rate.numerator());
        var denominator = BigInteger.valueOf(duration.timeScale()).multiply(BigInteger.valueOf(rate.denominator()));
        var pictures = numerator.add(denominator).subtract(BigInteger.ONE).divide(denominator);
        BmfProviderPlugin.reverseWorkspaceIssue(raster.width(), raster.height(), pictures, byteLimit, fullChroma).ifPresent(reason -> {
            throw new RevisionRenderPlanningAndBindingService.SemanticRejection("REVERSE_PICTURE_RESOURCE_LIMIT",
                    "Clip " + clip + ": " + reason);
        });
    }

    private static RevisionRenderPlanningAndBindingService.SemanticRejection missingRaster(String clip) {
        return new RevisionRenderPlanningAndBindingService.SemanticRejection("REVERSE_PICTURE_RASTER_UNAVAILABLE",
                "Clip " + clip + " has no verified source raster for reverse export. Reimport a supported video.");
    }

    private static ArtifactSourceFacts verifiedFacts(String tenant, String project, ArtifactSourceFactsQuery sourceFacts,
            SourceArtifact pin, boolean embedded, boolean reverse, String clip) {
        if (embedded) {
            try {
                return sourceFacts.findForAudioPlayback(tenant, project, pin.artifactId(), pin.contentDigest())
                        .orElseThrow(RenderSourceArtifacts::audioCoverageUnavailable);
            } catch (ArtifactAccessException | IllegalArgumentException | IllegalStateException unavailable) {
                throw audioCoverageUnavailable();
            }
        }
        if (reverse) {
            try {
                return sourceFacts.findForPictureExecution(tenant, project, pin.artifactId(), pin.contentDigest())
                        .orElseThrow(() -> missingRaster(clip));
            } catch (ArtifactAccessException | IllegalArgumentException | IllegalStateException unavailable) {
                throw missingRaster(clip);
            }
        }
        return sourceFacts.findForExecution(tenant, project, pin.artifactId(), pin.contentDigest()).orElseThrow(
                () -> new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_FACTS_UNAVAILABLE",
                        "Verified source stream facts unavailable"));
    }

    private static RevisionRenderPlanningAndBindingService.SemanticRejection audioCoverageUnavailable() {
        return new RevisionRenderPlanningAndBindingService.SemanticRejection("SOURCE_AUDIO_COVERAGE_UNAVAILABLE",
                "Source picture and audio cannot be verified across the whole embedded-audio render window");
    }
}
