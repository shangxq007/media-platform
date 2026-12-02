package com.example.platform.operation.application;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import java.util.ArrayList;
import java.util.List;

/** The picture read by a placement, including a video transition's outgoing source handle. */
public record PictureSourceRequirement(Window placement, Window outgoingExtra, Window required) {
    public record Window(MediaTime start, MediaTime end) {
        public String display() { return "[" + start + ", " + end + ")"; }
    }

    public static PictureSourceRequirement resolve(TimelineDocument document, TimelineClip clip) {
        var placement = new Window(clip.getTrimStart(), clip.getTrimEnd());
        var end = placement.end();
        for (var transition : document.getTransitions()) {
            if (transition.isVideoTransition() && transition.usesOutgoingHandle()
                    && transition.outgoingClipId().equals(clip.getClipId().value())) {
                end = end.max(placement.end().add(transition.duration()));
            }
        }
        if (end.equals(placement.end())) return new PictureSourceRequirement(placement, null, placement);
        return new PictureSourceRequirement(placement, new Window(placement.end(), end),
                new Window(placement.start(), end));
    }

    /** Report just the uncovered pieces of the required half-open interval. */
    public List<Window> missingFrom(MediaTime start, MediaTime end) {
        var missing = new ArrayList<Window>(2);
        if (start.compareTo(required.start()) > 0) {
            missing.add(new Window(required.start(), start.compareTo(required.end()) < 0 ? start : required.end()));
        }
        if (end.compareTo(required.end()) < 0) {
            missing.add(new Window(end.max(required.start()), required.end()));
        }
        return List.copyOf(missing);
    }
}
