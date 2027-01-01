package com.example.platform.timeline.canonical;

import com.example.platform.audio.domain.mix.AudioMasterBus;
import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.audio.domain.mix.AudioMixInput;
import com.example.platform.audio.domain.mix.AudioRoute;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.relationship.GroupId;
import com.example.platform.timeline.semantics.relationship.GroupRelationship;
import com.example.platform.timeline.semantics.relationship.RelationshipCanonicalSemantics;
import com.example.platform.timeline.semantics.relationship.SemanticRelationship;
import com.example.platform.timeline.semantics.relationship.SyncRelationship;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * FIELD/L5-V2 Gate 4 (AC-COMPAT): delegating {@code RELATIONSHIP_ORDER} to
 * {@link RelationshipCanonicalSemantics#canonicalKey} must NOT change the canonical serialization
 * bytes or content hash of any document that contains only the pre-existing relationship kinds
 * (GROUP / SYNC). The expected digests and relationship orderings below were recorded in the intervening transform format after the
 * Gate 4 change in commit 439db023b. The original and g91 omit identity transforms.
 *
 * <p>{@code TimelineContentDigester.digest(doc)} is SHA-256 over
 * {@code TimelineDocumentJsonSerializer.serialize(doc)} bytes, so digest equality is byte equality.
 */
class Gate4RelationshipOrderCompatibilityTest {

    private static final TimelineContentDigester DIGESTER = new TimelineContentDigester();

    // Recorded with explicit V1 identity transforms at 439db023b.
    private static final String SAMPLE_A_DIGEST = "yjuY7bSxHS9DsutH80P7J5MMj2yjL489COSL/bxsqsw=";
    private static final String SAMPLE_B_DIGEST = "JWM38i1Nk7Rir3JBb4COSGKHGcZ1p5XBhx/fNlK2NCc=";
    private static final String SAMPLE_C_DIGEST = "hTI0FoJla+8hq2JalECvIfzalzwlCH+wQAFSOBs+D9o=";

    @Test
    void sampleAGroupAndSyncDigestUnchanged() {
        TimelineDocument doc = sampleA();
        assertCommitments(doc, SAMPLE_A_DIGEST,
                "f1NKItKjrJ2xs6N/cbD68+OpM3Ib1qr9kzG+U1VdDNM=",
                "6BG1zKv+MOFwng9ihO8JjBYgpTasbhw3d/91J490HWU=");
        assertEquals(List.of("group:g1", "sync:c1:c2"), keys(doc), "sample A ordering");
    }

    @Test
    void sampleBMultipleRelationshipsDigestUnchanged() {
        TimelineDocument doc = sampleB();
        assertCommitments(doc, SAMPLE_B_DIGEST,
                "Dev8DLWT2BNmMWiDwznhhrfHIPkmsVOB+gWt78r85jY=",
                "InN0jWuIqEyr1wV3vMvrm19JNRgT/NNS6AiKhkzlij4=");
        assertEquals(List.of("group:g1", "group:g2", "sync:c1:c2", "sync:c1:c3"), keys(doc),
                "sample B ordering");
    }

    @Test
    void sampleCReorderedInputDigestUnchanged() {
        TimelineDocument doc = sampleC();
        assertCommitments(doc, SAMPLE_C_DIGEST,
                "UkSqm779dAjGzBMYtE5MamNqhc2GJhVSxqt4XPUiEDg=",
                "MoC0zJiDI4L6R8W/K1la9gwrmSvp87BD1f4gcLEHrd0=");
    }

    // Pin the exact previous wire format independently of the current writer.
    // These fixtures never had stream or digest pins and cannot be rendered.
    private static void assertCommitments(TimelineDocument doc, String transformV1, String predecessor, String current) {
        assertEquals(current, DIGESTER.digest(doc));
        String old = com.example.platform.timeline.app.TimelineDocumentJsonSerializer.serialize(doc)
                .replace("timeline-2.0", "timeline-1.0")
                .replace("\"mediaStreamId\":null", "\"mediaAssetId\":\"asset-1\",\"mediaStreamId\":null");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> com.example.platform.timeline.app.TimelineDocumentJsonSerializer.deserialize(old));
        assertEquals(predecessor, DIGESTER.predecessorDigest(old));
        String withIdentity = old.replace("\"trimEnd\":", "\"transform\":{\"cropBottom\":1.0,\"cropLeft\":0.0,\"cropRight\":1.0,\"cropTop\":0.0,\"opacity\":1.0,\"positionX\":0.0,\"positionY\":0.0,\"rotationDegrees\":0.0,\"scaleX\":1.0,\"scaleY\":1.0},\"trimEnd\":");
        assertEquals(transformV1, DIGESTER.predecessorDigest(withIdentity));
    }

    private static List<String> keys(TimelineDocument doc) {
        return doc.getSemanticRelationships().stream()
                .map(RelationshipCanonicalSemantics::canonicalKey)
                .toList();
    }

    private static TimelineDocument sampleA() {
        return document(
                List.of(clip("c1", 0, 1000), clip("c2", 1000, 2000)),
                List.of(
                        // deliberately unsorted union / reversed sync endpoints
                        sync("c2", "c1"),
                        group("g1", "c2", "c1")));
    }

    private static TimelineDocument sampleB() {
        return document(
                List.of(clip("c1", 0, 1000), clip("c2", 1000, 2000), clip("c3", 2000, 3000)),
                List.of(
                        sync("c1", "c3"), group("g2", "c2", "c3"),
                        sync("c2", "c1"), group("g1", "c1", "c2")));
    }

    private static TimelineDocument sampleC() {
        return document(
                List.of(clip("cx", 0, 500), clip("cy", 500, 1500)),
                List.of(
                        group("gz", "cy", "cx"),
                        sync("cy", "cx")));
    }

    private static TimelineDocument document(List<TimelineClip> clips,
                                             List<SemanticRelationship> rels) {
        TimelineTrack track = new TimelineTrack("track-1", "Main", TrackType.VIDEO, clips);
        AudioMix audioMix = AudioMix.of(AudioMasterBus.master(),
                List.of(AudioRoute.of(AudioMixInput.of("track-1", clips.getFirst().getClipId().value()))));
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(track),
                new TimelineMetadata("Title", "Desc", Map.of("k", "v")), audioMix, rels);
    }

    private static SyncRelationship sync(String a, String b) {
        return SyncRelationship.of(TimelineClipId.of(a), MediaTime.ZERO, TimelineClipId.of(b), MediaTime.ZERO);
    }

    private static GroupRelationship group(String id, String... members) {
        return GroupRelationship.of(GroupId.of(id),
                java.util.Arrays.stream(members).map(TimelineClipId::of).toList());
    }

    private static TimelineClip clip(String id, long startMillis, long endMillis) {
        return new TimelineClip(id, null, null, null,
                MediaTime.ofMillis(startMillis), MediaTime.ofMillis(endMillis),
                MediaTime.ZERO, MediaTime.ofMillis(endMillis - startMillis), "MEDIA_STREAM");
    }
}
