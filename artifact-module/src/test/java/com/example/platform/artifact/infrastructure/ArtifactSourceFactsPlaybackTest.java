package com.example.platform.artifact.infrastructure;

import com.example.platform.artifact.app.ArtifactContentRead;
import com.example.platform.artifact.app.ArtifactProjectScope;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.ArtifactSourceFacts.Kind;
import com.example.platform.artifact.contract.ArtifactSourceFacts.PlaybackInterval;
import com.example.platform.artifact.contract.ArtifactSourceFacts.Stream;
import com.example.platform.artifact.contract.ArtifactSourceFacts.StreamCounts;
import com.example.platform.artifact.contract.ArtifactSourceProbePort;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ArtifactSourceFactsPlaybackTest {
    private static final ArtifactId ASSET = new ArtifactId("legacy-media");
    private static final String TENANT = "test-tenant";
    private static final String PROJECT = "test-project";
    private static final byte[] BYTES = {1, 2, 3, 4};
    private static final MediaTime TOTAL = MediaTime.ofTicks(30, 1);
    private static final MediaTime LENGTH = MediaTime.ofTicks(1_153_024, 48_000);
    private static final Stream PICTURE = new Stream("video", Kind.VIDEO, TOTAL, "4:3");
    private static final PlaybackInterval COVERAGE = new PlaybackInterval(MediaTime.ofTicks(5, 1),
            MediaTime.ofTicks(1_393_024, 48_000));

    private final DSLContext dsl = mock(DSLContext.class);
    private final ArtifactContentRead content = mock(ArtifactContentRead.class);
    private final ArtifactSourceProbePort probe = mock(ArtifactSourceProbePort.class);

    @Test void reprobesLegacyTimingFromExactPinnedBytesWithoutChangingTheSavedObservation() throws Exception {
        var digest = digest();
        var legacy = facts(null);
        var store = store(legacy, digest);
        when(content.readProjectSourceArtifact(new ArtifactProjectScope(TENANT, PROJECT), ASSET))
                .thenReturn(new ArtifactContentRead.Content(BYTES, "video/mp4", "example", digest));
        Path[] temp = {null};
        when(probe.probe(eq(ASSET), any(Path.class), eq("video/mp4"))).thenAnswer(invocation -> {
            temp[0] = invocation.getArgument(1);
            assertArrayEquals(BYTES, Files.readAllBytes(temp[0]));
            return facts(COVERAGE);
        });

        assertSame(legacy, store.findForExecution(TENANT, PROJECT, ASSET, digest).orElseThrow());
        var actual = store.findForAudioPlayback(TENANT, PROJECT, ASSET, digest).orElseThrow();
        assertEquals(COVERAGE, actual.streams().getLast().playbackInterval());
        assertEquals(LENGTH, actual.streams().getLast().duration());
        assertEquals(PICTURE, actual.streams().getFirst());
        assertNull(legacy.streams().getLast().playbackInterval());
        assertSame(legacy, store.find(TENANT, PROJECT, ASSET, digest).orElseThrow());
        verify(content, times(1)).readProjectSourceArtifact(new ArtifactProjectScope(TENANT, PROJECT), ASSET);
        assertNotNull(temp[0]);
        assertFalse(Files.exists(temp[0]));
        verifyNoInteractions(dsl);
    }

    @Test void alreadyAttestedAudioDoesNotReprobeOrWrite() throws Exception {
        var digest = digest();
        var attested = facts(COVERAGE);
        assertSame(attested, store(attested, digest).findForAudioPlayback(TENANT, PROJECT, ASSET, digest).orElseThrow());
        verifyNoInteractions(content, probe, dsl);
    }

    @Test void neverUsesBytesWithAnotherDigestToFillMissingCoverage() throws Exception {
        var digest = digest();
        var wrong = new ArtifactContentRead.Content(new byte[]{0}, "video/mp4", "wrong",
                ContentDigest.sha256("1".repeat(64)));
        when(content.readProjectSourceArtifact(new ArtifactProjectScope(TENANT, PROJECT), ASSET)).thenReturn(wrong);
        var store = store(facts(null), digest);
        assertThrows(IllegalArgumentException.class, () -> store.findForAudioPlayback(TENANT, PROJECT, ASSET, digest));
        verifyNoInteractions(probe, dsl);
    }

    private ArtifactSourceFactsStore store(ArtifactSourceFacts facts, ContentDigest digest) {
        @SuppressWarnings("unchecked")
        ObjectProvider<ArtifactSourceProbePort> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(probe);
        var store = spy(new ArtifactSourceFactsStore(dsl, content, provider));
        doReturn(Optional.of(facts)).when(store).find(TENANT, PROJECT, ASSET, digest);
        return store;
    }

    private static ContentDigest digest() throws Exception {
        return ContentDigest.sha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(BYTES)));
    }

    private static ArtifactSourceFacts facts(PlaybackInterval coverage) {
        return new ArtifactSourceFacts(TOTAL,
                List.of(PICTURE, new Stream("audio", Kind.AUDIO, LENGTH, null, false, coverage)), new StreamCounts(1, 1));
    }
}
