package com.example.platform.operation.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.example.platform.operation.batch.ProposalBasis;
import java.util.List;

/**
 * Transport shape of one Timeline batch invocation. Semantics live in the
 * generic {@code OperationBatchRequest} and in the Timeline domain adapter; this
 * record only carries the authenticated JSON payload.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TimelineBatchCommand(
        String batchId,
        String baseRevisionId,
        String baseContentHash,
        String message,
        List<TimelineOperationStep> operations,
        String refId,
        Integer expectedShotLabelVersion,
        List<ProposalBasis> proposalBasis) {

    public TimelineBatchCommand(String batchId, String baseRevisionId, String baseContentHash, String message,
                                List<TimelineOperationStep> operations, String refId) {
        this(batchId, baseRevisionId, baseContentHash, message, operations, refId, null);
    }

    public TimelineBatchCommand(String batchId, String baseRevisionId, String baseContentHash, String message,
                                List<TimelineOperationStep> operations) {
        this(batchId, baseRevisionId, baseContentHash, message, operations, null);
    }

    public TimelineBatchCommand(String batchId, String baseRevisionId, String baseContentHash, String message,
                                List<TimelineOperationStep> operations, String refId, Integer expectedShotLabelVersion) {
        this(batchId, baseRevisionId, baseContentHash, message, operations, refId, expectedShotLabelVersion, null);
    }

    /** Exact picture placement for a reviewed edit on the pinned revision. */
    public record Binding(String slot, String clipId, String artifactId, String contentDigest, String streamId) {}

    /** SHA-256 represented in canonical padded Base64 by TimelineContentDigester. */
    public static final String TIMELINE_DIGEST = "[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=";

    /**
     * Definition-specific target coordinates. {@code clipId} also identifies the
     * audio input for {@code audio.*} operations (paired with {@code audioTrackId}).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Target(String clipId, List<String> clipIds, String groupId,
                         String syncIdentityKey, String audioTrackId, String textElementId, String transitionId) {
        public Target(String clipId, List<String> clipIds, String groupId, String syncIdentityKey, String audioTrackId) {
            this(clipId, clipIds, groupId, syncIdentityKey, audioTrackId, null, null);
        }
    }
}
