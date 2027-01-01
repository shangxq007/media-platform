package com.example.platform.timeline.api.revision;

/** The first application of a guarded Timeline command no longer matches its saved labels. */
public final class TimelineShotLabelVersionConflictException extends RuntimeException {
    public TimelineShotLabelVersionConflictException() {
        super("Saved shot labels changed. Run Garden Expo recap again and Preview.");
    }
}
