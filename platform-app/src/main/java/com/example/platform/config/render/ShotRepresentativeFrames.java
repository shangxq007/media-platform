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
                           String presentationTimestamp, String nativePts, String timeBase, String pngSha256) {}
    public record Frame(String requestedSampleTime, String presentationTimestamp, byte[] png, Evidence evidence) {}
    public enum Failure {
        SHOT_NOT_FOUND, REVISION_MISMATCH, SOURCE_UNAVAILABLE, NOT_TIMED_VIDEO, DECODE_UNAVAILABLE, BUSY
    }
    public static final class Unavailable extends RuntimeException {
        public final Failure failure;
        private Unavailable(Failure failure) { this.failure = failure; }
    }

    public Frame read(String tenant, String project, String revision, String hash, String trackId, String clipId) {
        var info = revisions.findById(project, tenant, revision)
                .orElseThrow(() -> new Unavailable(Failure.SHOT_NOT_FOUND));
        if (!info.contentHash().equals(hash)) throw new Unavailable(Failure.REVISION_MISMATCH);
        var snapshot = revisions.getRevisionSnapshotPayload(project, tenant, revision)
                .orElseThrow(() -> new Unavailable(Failure.SHOT_NOT_FOUND));
        if (!hash.equals(sha256(snapshot.canonicalTimelineJson()))) throw new Unavailable(Failure.REVISION_MISMATCH);
        var timeline = TimelineDocumentJsonSerializer.deserialize(snapshot.canonicalTimelineJson());
        var clip = timeline.getTracks().stream()
                .filter(track -> track.type() == TrackType.VIDEO && track.trackId().equals(trackId))
                .flatMap(track -> track.clips().stream()).filter(row -> row.getClipId().value().equals(clipId))
                .findFirst().orElseThrow(() -> new Unavailable(Failure.SHOT_NOT_FOUND));

        var artifact = new ArtifactId(clip.getArtifactId());
        var digest = ContentDigest.sha256(clip.getContentDigest());
        var stream = sourceFacts.find(tenant, project, artifact, digest).stream()
                .flatMap(facts -> facts.streams().stream())
                .filter(item -> item.kind() == Kind.VIDEO && item.streamId().equals(clip.getMediaStreamId()))
                .findFirst().orElseThrow(() -> new Unavailable(Failure.SOURCE_UNAVAILABLE));
        if (stream.stillImage()) throw new Unavailable(Failure.NOT_TIMED_VIDEO);
        String prefix = artifact.value() + ":s";
        String streamId = stream.streamId();
        if (!streamId.startsWith(prefix) || !streamId.substring(prefix.length()).matches("[0-9]{1,9}")) {
            throw new Unavailable(Failure.SOURCE_UNAVAILABLE);
        }
        int streamIndex = Integer.parseInt(streamId.substring(prefix.length()));

        if (!decodes.tryAcquire()) throw new Unavailable(Failure.BUSY);
        try {
            var source = contents.readProjectSourceArtifact(new ArtifactProjectScope(tenant, project), artifact);
            if (!digest.matches(source.digest())) throw new Unavailable(Failure.SOURCE_UNAVAILABLE);
            var frame = SourceFrameDecoder.decode(source.bytes(), streamIndex, clip.getTrimStart(), clip.getTrimEnd());
            var evidence = new Evidence(project, revision, hash, trackId, clipId, clip.getMediaAssetId(),
                    artifact.value(), digest.canonicalValue(), streamId, exact(clip.getTrimStart()),
                    exact(clip.getTrimEnd()), frame.sample(), frame.presentationTimestamp(),
                    Long.toString(frame.nativePts()), frame.timeBase(),
                    HexFormat.of().formatHex(sha256(frame.png())));
            return new Frame(frame.sample(), frame.presentationTimestamp(), frame.png(), evidence);
        } catch (ArtifactAccessException unavailable) {
            throw new Unavailable(Failure.SOURCE_UNAVAILABLE);
        } catch (IOException | IllegalArgumentException | ArithmeticException unavailable) {
            throw new Unavailable(Failure.DECODE_UNAVAILABLE);
        } finally {
            decodes.release();
        }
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
