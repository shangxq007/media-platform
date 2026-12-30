package com.example.platform.timeline.otio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TimelineOtioExportServiceTest {

    @Test
    void readsThePersistedCanonicalSnapshotAndDoesNotUseAWriteSurface() throws Exception {
        TimelineRevisionQueries queries = mock(TimelineRevisionQueries.class);
        when(queries.getRevisionSnapshotPayload("project", "tenant", "revision"))
                .thenReturn(Optional.of(new TimelineRevisionQueries.RevisionSnapshotPayload(
                        "snap", canonicalJson(), "timeline-1.0")));

        String otio = new TimelineOtioExportService(queries)
                .export("tenant", "project", "revision");

        JsonNode root = new ObjectMapper().readTree(otio);
        assertThat(root.path("OTIO_SCHEMA").asText()).isEqualTo("Timeline.1");
        assertThat(root.path("metadata").path("media_platform.revision_id").asText()).isEqualTo("revision");
        assertThat(otio).contains("urn:media-platform:artifact:");

        // Only the formal read method is consumed; no revision write is invoked.
        verify(queries, times(1)).getRevisionSnapshotPayload("project", "tenant", "revision");
        verifyNoMoreInteractions(queries);
    }

    @Test
    void singleLookupPreservesBothClipIdentitiesAndSevenSecondsOfRealSource() throws Exception {
        var four = MediaTime.ofMillis(4000);
        var first = new TimelineClip("s1", "s1", "art-1", "a".repeat(64),
                MediaTime.ZERO, four, MediaTime.ZERO, four, "MEDIA_STREAM");
        var second = new TimelineClip("s2", "s2", "art-2", "b".repeat(64),
                four, MediaTime.ofMillis(7000), MediaTime.ZERO, MediaTime.ofMillis(3000), "MEDIA_STREAM");
        var document = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("v", "Video", TrackType.VIDEO, List.of(first, second))),
                TimelineMetadata.empty());
        var queries = mock(TimelineRevisionQueries.class);
        when(queries.getRevisionSnapshotPayload("project", "tenant", "edit"))
                .thenReturn(Optional.of(new TimelineRevisionQueries.RevisionSnapshotPayload(
                        "snap", TimelineDocumentJsonSerializer.serialize(document), document.getSchemaVersion())))
                .thenReturn(Optional.empty());
        var service = new TimelineOtioExportService(queries);
        var json = service.exportIfPresent("tenant", "project", "edit").orElseThrow();
        var root = new ObjectMapper().readTree(json);
        assertThat(root.at("/metadata/media_platform.revision_id").asText()).isEqualTo("edit");
        var clips = root.at("/tracks/children/0/children");
        assertThat(clips).hasSize(2);
        for (int i = 0; i < 2; i++) {
            var clip = clips.get(i);
            assertThat(clip.path("name").asText()).isEqualTo("s" + (i + 1));
            assertThat(clip.path("OTIO_SCHEMA").asText()).isEqualTo("Clip.2");
            var duration = clip.at("/source_range/duration");
            assertThat(duration.path("value").asDouble() / duration.path("rate").asDouble())
                    .isEqualTo(i == 0 ? 4.0 : 3.0);
        }
        assertThat(json).doesNotContain("file://", "placeholder", "aaf-stub");
        verify(queries).getRevisionSnapshotPayload("project", "tenant", "edit");
        assertThat(service.exportIfPresent("tenant", "project", "edit")).isEmpty();
        verify(queries, times(2)).getRevisionSnapshotPayload("project", "tenant", "edit");
        verifyNoMoreInteractions(queries);
    }

    @Test
    void missingRevisionFailsExplicitly() {
        TimelineRevisionQueries queries = mock(TimelineRevisionQueries.class);
        when(queries.getRevisionSnapshotPayload("project", "tenant", "missing"))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> new TimelineOtioExportService(queries)
                .export("tenant", "project", "missing"))
                .isInstanceOf(OtioExportException.class)
                .hasMessageContaining("not found");
    }

    private static String canonicalJson() throws Exception {
        try (InputStream input = TimelineOtioExportServiceTest.class.getResourceAsStream(
                "/otio/e2e14-rev8-canonical-timeline.json")) {
            assertThat(input).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
