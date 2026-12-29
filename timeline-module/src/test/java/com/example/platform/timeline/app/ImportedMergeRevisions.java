package com.example.platform.timeline.app;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import com.example.platform.timeline.api.serialization.InternalTimelineJson;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter;
import com.example.platform.timeline.diff.merge.TimelineMergeResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Test imports have asset ids. Supply explicit, synthetic stream pins before saving test revisions. */
final class ImportedMergeRevisions {
    final TimelineRevisionRepository revisions = mock(TimelineRevisionRepository.class);
    final TimelineSnapshotService snapshots = mock(TimelineSnapshotService.class);

    ImportedMergeRevisions(String base, String source, String target) {
        stub("base", base);
        stub("src", source);
        stub("tgt", target);
    }

    private void stub(String side, String imported) {
        String revisionId = side + "-rev";
        String snapshotId = "snap-" + side;
        String canonical = canonicalPayload(imported);
        var revision = new TimelineRevisionRepository.RevisionRow(
                revisionId, "proj-1", "tenant-1", "base-rev", 1, snapshotId, 0,
                new TimelineContentDigester().digest(TimelineDocumentJsonSerializer.deserialize(canonical)),
                "timeline-1.0", "merge", "user-1", null, "test", null, null, null,
                true, "src-rev,tgt-rev", "base-rev", java.time.OffsetDateTime.now());
        when(revisions.findOwnedById(revisionId, "proj-1", "tenant-1")).thenReturn(Optional.of(revision));
        when(snapshots.findOwnedById("proj-1", "tenant-1", snapshotId))
                .thenReturn(Optional.of(new TimelineSnapshotView(
                        snapshotId, "proj-1", "tenant-1", canonical, "timeline-1.0")));
    }

    TimelineMergeResult merge(TimelineMergeEngine engine) {
        String previous = TenantContext.get();
        TenantContext.set("tenant-1");
        try {
            return engine.mergeSemantic(TestTimelineMutationContexts.mergeRequest(
                    "proj-1", "tenant-1", "base-rev", "src-rev", "tgt-rev", "user-1", "merge-1"));
        } finally {
            if (previous == null) TenantContext.clear();
            else TenantContext.set(previous);
        }
    }

    private static MediaTime time(JsonNode point) {
        var rate = point.required("rate");
        return MediaTime.ofFrames(point.required("frame").longValue(),
                rate.required("num").longValue(), rate.required("den").longValue());
    }

    private static String canonicalPayload(String imported) {
        var mapper = InternalTimelineJson.mapper();
        JsonNode root;
        try {
            root = mapper.readTree(imported);
        } catch (java.io.IOException e) {
            throw new AssertionError("Invalid merge fixture", e);
        }
        for (var track : root.required("composition").required("tracks")) {
            for (var clip : track.required("clips")) {
                if (clip.has("sourceBinding")) continue;
                var range = clip.required("sourceRange");
                var start = time(range.required("start"));
                var end = start.add(time(range.required("duration")));
                String asset = clip.required("assetId").textValue();
                var binding = ((ObjectNode) clip).putObject("sourceBinding");
                binding.put("sourceKind", "MEDIA_STREAM");
                binding.put("mediaStreamId", "stream-" + asset);
                binding.put("artifactId", asset);
                binding.putObject("contentDigest").put("algorithm", "SHA_256").put("value", "a".repeat(64));
                binding.put("sourceRangeStart", start.toString());
                binding.put("sourceRangeEnd", end.toString());
            }
        }
        var candidate = InternalTimelineCandidateAdapter.map("proj-1", root.toString());
        var doc = TimelineSnapshotConverter.toDocument(TimelineSnapshotConverter.toSnapshot(candidate, "fixture"));
        return TimelineDocumentJsonSerializer.serialize(doc);
    }
}
