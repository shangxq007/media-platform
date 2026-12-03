package com.example.platform.timeline.semantics.clip;

import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;

/** Read-side projection onto the canonical mapping. Does not own another clock. */
public final class TimelineSourcePlayback {
    private TimelineSourcePlayback() {}

    public static MediaTime cursor(String track, TimelineClip clip, MediaTime at) {
        var source = new MediaClip.TimeRange(clip.getTrimStart(), clip.getTrimEnd());
        var placement = new MediaClip.TimeRange(clip.getStartTime(), clip.getEndTime());
        var binding = new MediaStreamSourceBinding(MediaAssetId.of(clip.getMediaAssetId()),
                MediaStreamId.of(clip.getMediaStreamId()), new ArtifactId(clip.getArtifactId()),
                ContentDigest.sha256(clip.getContentDigest()), source);
        return new MediaClip(clip.getClipId().value(), track, placement, source,
                clip.getTemporalMapping(), binding).timelineToSourceTime(at);
    }
}
