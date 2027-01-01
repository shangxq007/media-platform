package com.example.platform.timeline.version;

/**
 * Identifier for a timeline commit.
 * Internal domain model. Shared by branch pointers and semantic comparisons.
 */
public record TimelineCommitId(String value) {
    public TimelineCommitId {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("TimelineCommitId must not be blank");
    }
}
