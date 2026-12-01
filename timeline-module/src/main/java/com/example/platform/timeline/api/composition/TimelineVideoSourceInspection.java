package com.example.platform.timeline.api.composition;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import java.util.List;

/** Read-only eligibility and alternative ranges for a pinned rough-cut video source. */
public interface TimelineVideoSourceInspection {
    VideoUse inspectVideoUse(MediaStreamSourceBinding binding, String tenant, String project, boolean withAudio);

    record VideoUse(String videoStreamId, String audioStreamId, List<SourceWindow> usable, SourceIssue issue) {}
    record SourceWindow(MediaTime in, MediaTime out) {}
    record SourceIssue(String streamKind, String reason, SourceWindow missing) {}
}
