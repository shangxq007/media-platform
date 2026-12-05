package com.example.platform.config.render;

import com.example.platform.artifact.app.ArtifactApplicationService.ArtifactAccessException;
import com.example.platform.artifact.app.ArtifactContentRead;
import com.example.platform.artifact.app.ArtifactProjectScope;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts.Kind;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TrackType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

/** A read-only query over the saved revision and its verified source bytes. */
@Service
public class ShotRepresentativeFrames {
    private final TimelineRevisionQueries revisions;
    private final ArtifactContentRead contents;
    private final ArtifactSourceFactsQuery sourceFacts;
    private final Semaphore decodes = new Semaphore(2);

    public ShotRepresentativeFrames(TimelineRevisionQueries revisions, ArtifactContentRead contents,
                                    ArtifactSourceFactsQuery sourceFacts) {
        this.revisions = revisions;
        this.contents = contents;
        this.sourceFacts = sourceFacts;
    }

    public record Evidence(String projectId, String revisionId, String contentHash, String trackId, String clipId,
                           String mediaAssetId, String artifactId, String sourceDigest, String streamId,
                           String sourceStart, String sourceEnd, String requestedSampleTime,
                           String presentationTimestamp, String nativePts, String timeBase, String pngSha256, AnalysisMapping mapping) {
        public Evidence(String projectId,String revisionId,String contentHash,String trackId,String clipId,String mediaAssetId,
                String artifactId,String sourceDigest,String streamId,String sourceStart,String sourceEnd,String requestedSampleTime,
                String presentationTimestamp,String nativePts,String timeBase,String pngSha256) {
            this(projectId,revisionId,contentHash,trackId,clipId,mediaAssetId,artifactId,sourceDigest,streamId,sourceStart,
                    sourceEnd,requestedSampleTime,presentationTimestamp,nativePts,timeBase,pngSha256,null);
        }
    }
    public record AnalysisMapping(String profile,String inputRole,int codedWidth,int codedHeight,Integer rotationDegrees,
            String sampleAspectRatio,Integer displayWidth,Integer displayHeight,int observedWidth,int observedHeight) {}
    public record Pin(String projectId, String revisionId, String contentHash, String trackId, String clipId) {}

    record Source(Pin pin, TimelineClip clip, ArtifactId artifact, ContentDigest digest, String streamId, int streamIndex, com.example.platform.artifact.contract.ArtifactSourceFacts.Stream facts) {}

    @FunctionalInterface
    interface Inspection<T> {
        T read(Source source, byte[] bytes) throws IOException;
    }

    public record Frame(String requestedSampleTime, String presentationTimestamp, byte[] png, Evidence evidence) {}
    public enum Failure {
        SHOT_NOT_FOUND, REVISION_MISMATCH, SOURCE_UNAVAILABLE, NOT_TIMED_VIDEO, DECODE_UNAVAILABLE, BUSY
    }
    public static final class Unavailable extends RuntimeException {
        public final Failure failure;
        private Unavailable(Failure failure) { this.failure = failure; }
    }

    public Frame read(String tenant, String project, String revision, String hash, String trackId, String clipId) {
        return read(tenant, project, revision, hash, trackId, clipId, null);
    }

    public Frame read(String tenant, String project, String revision, String hash, String trackId, String clipId,
                      com.example.platform.shared.time.MediaTime sourceTime) {
        return inspect(tenant, new Pin(project, revision, hash, trackId, clipId), (source, bytes) -> {
            var clip = source.clip();
            var frame = SourceFrameDecoder.decode(bytes, source.streamIndex(), sourceTime == null
                    ? SourceFrameDecoder.midpoint(clip.getTrimStart(), clip.getTrimEnd())
                    : com.example.platform.config.media.SourcePlaybackClock.Fraction.of(sourceTime.ticks(), sourceTime.timeScale()));
            var observed=source.facts().evidence();
            var raster=source.facts().nativePictureRaster();
            var png=java.nio.ByteBuffer.wrap(frame.png());
            var mapping=raster==null ? null : new AnalysisMapping("representative-frame-display-v1","PINNED_ORIGINAL",raster.width(),
                    raster.height(),observed==null ? null : observed.displayRotationDegrees(),observed==null ? null : observed.sampleAspectRatio(),
                    observed==null ? null : observed.displayWidth(),observed==null ? null : observed.displayHeight(),png.getInt(16),png.getInt(20));
            var evidence = new Evidence(project, revision, hash, trackId, clipId, clip.getMediaAssetId(),
                    source.artifact().value(), source.digest().canonicalValue(), source.streamId(),
                    exact(clip.getTrimStart()), exact(clip.getTrimEnd()), frame.sample(), frame.presentationTimestamp(),
                    Long.toString(frame.nativePts()), frame.timeBase(), HexFormat.of().formatHex(sha256(frame.png())),mapping);
            return new Frame(frame.sample(), frame.presentationTimestamp(), frame.png(), evidence);
        });
    }

    public record HeldPresentation(com.example.platform.shared.time.MediaTime position, String nativePts,
                                   String timeBase, byte[] png) {}

    /** Resolve the exact frame independently of browser seek precision. */
    public HeldPresentation presentationForHold(String tenant, Pin pin, String timelineTime) {
        var source = resolve(tenant, pin);
        if (source.clip().getTemporalMapping() instanceof
                com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping held) {
            var position = held.sourcePosition();
            var frame = read(tenant, pin.projectId(), pin.revisionId(), pin.contentHash(), pin.trackId(), pin.clipId(), position);
            return new HeldPresentation(position, frame.evidence().nativePts(), frame.evidence().timeBase(), frame.png());
        }
        return inspect(tenant, pin, (resolved, bytes) -> SourceFrameDecoder.fromBytes(bytes, path -> {
            var at = com.example.platform.shared.time.MediaTime.parse(timelineTime);
            var clip = resolved.clip();
            if (!at.isGreaterThan(clip.getStartTime()) || !at.isLessThan(clip.getEndTime())
                    || !(clip.getTemporalMapping() instanceof
                    com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping rate)) {
                throw new IllegalArgumentException("Select an interior point on a timed video placement");
            }
            boolean reverse = rate.direction() == com.example.platform.timeline.semantics.temporal.PlaybackDirection.REVERSE;
            var requested = com.example.platform.timeline.semantics.clip.TimelineSourcePlayback.cursor(pin.trackId(), clip, at);
            var observation = SourceFrameDecoder.observations(path, resolved.streamIndex());
            var position = com.example.platform.config.media.SourcePlaybackClock.Fraction.of(requested);
            var frame = SourceFrameDecoder.select(observation, resolved.streamIndex(), position, reverse);
            var clock = SourceFrameDecoder.clock(observation, resolved.streamIndex());
            var normalized = clock.presentation(frame.pts()).subtract(clock.origin()).mediaTime();
            return new HeldPresentation(normalized, Long.toString(frame.pts()), frame.timeBase(),
                    SourceFrameDecoder.png(path, resolved.streamIndex(), frame));
        }));
    }

    <T> T inspect(String tenant, Pin pin, Inspection<T> inspection) {
        var source = resolve(tenant, pin);
        return inspectOriginal(tenant, pin.projectId(), source.artifact(), source.digest(), bytes -> inspection.read(source,bytes));
    }

    @FunctionalInterface
    interface OriginalInspection<T> { T read(byte[] bytes) throws IOException; }

    <T> T inspectOriginal(String tenant, String project, ArtifactId artifact, ContentDigest digest,
                          OriginalInspection<T> inspection) {
        if (!decodes.tryAcquire()) throw new Unavailable(Failure.BUSY);
        try {
            var media = contents.readProjectSourceArtifact(
                    new ArtifactProjectScope(tenant, project), artifact);
            if (!digest.matches(media.digest())) throw new Unavailable(Failure.SOURCE_UNAVAILABLE);
            return inspection.read(media.bytes());
        } catch (ArtifactAccessException unavailable) {
            throw new Unavailable(Failure.SOURCE_UNAVAILABLE);
        } catch (IOException | IllegalArgumentException | ArithmeticException unavailable) {
            throw new Unavailable(Failure.DECODE_UNAVAILABLE);
        } finally {
            decodes.release();
        }
    }

    private Source resolve(String tenant, Pin pin) {
        var info = revisions.findById(pin.projectId(), tenant, pin.revisionId())
                .orElseThrow(() -> new Unavailable(Failure.SHOT_NOT_FOUND));
        if (!info.contentHash().equals(pin.contentHash())) throw new Unavailable(Failure.REVISION_MISMATCH);
        var snapshot = revisions.getRevisionSnapshotPayload(pin.projectId(), tenant, pin.revisionId())
                .orElseThrow(() -> new Unavailable(Failure.SHOT_NOT_FOUND));
        if (!pin.contentHash().equals(sha256(snapshot.canonicalTimelineJson()))) throw new Unavailable(Failure.REVISION_MISMATCH);
        var timeline = TimelineDocumentJsonSerializer.deserialize(snapshot.canonicalTimelineJson());
        var clip = timeline.getTracks().stream()
                .filter(track -> track.type() == TrackType.VIDEO && track.trackId().equals(pin.trackId()))
                .flatMap(track -> track.clips().stream()).filter(row -> row.getClipId().value().equals(pin.clipId()))
                .findFirst().orElseThrow(() -> new Unavailable(Failure.SHOT_NOT_FOUND));

        var artifact = new ArtifactId(clip.getArtifactId());
        var digest = ContentDigest.sha256(clip.getContentDigest());
        var stream = sourceFacts.find(tenant, pin.projectId(), artifact, digest).stream()
                .flatMap(facts -> facts.streams().stream())
                .filter(item -> item.kind() == Kind.VIDEO && item.streamId().equals(clip.getMediaStreamId()))
                .findFirst().orElseThrow(() -> new Unavailable(Failure.SOURCE_UNAVAILABLE));
        if (stream.stillImage()) throw new Unavailable(Failure.NOT_TIMED_VIDEO);
        String prefix = artifact.value() + ":s";
        String streamId = stream.streamId();
        if (!streamId.startsWith(prefix) || !streamId.substring(prefix.length()).matches("[0-9]{1,9}")) {
            throw new Unavailable(Failure.SOURCE_UNAVAILABLE);
        }
        return new Source(pin, clip, artifact, digest, streamId,
                Integer.parseInt(streamId.substring(prefix.length())),stream);
    }

    private static String exact(com.example.platform.shared.time.MediaTime time) {
        return time.ticks() + "/" + time.timeScale();
    }

    private static String sha256(String value) {
        return Base64.getEncoder().encodeToString(sha256(value.getBytes(StandardCharsets.UTF_8)));
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
