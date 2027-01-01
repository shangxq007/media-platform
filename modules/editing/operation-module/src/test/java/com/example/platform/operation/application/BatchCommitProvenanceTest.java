package com.example.platform.operation.application;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchCommitProvenanceTest {
    private static final String REVIEWED = """
            {"formatVersion":"operation-batch-provenance-v4","batchId":"id","batchDigest":"digest",
             "baseRevisionId":"base","finalCandidateHash":"hash",
             "steps":[{"index":0,"definitionId":"timeline.clip.voiceover.replace","version":"1.0",
             "proposalBasis":{"stepIndex":0,"source":"IMPORTED_PACKET","labelOrigin":"UNKNOWN",
             "observationDigest":"%s"}}]}
            """.formatted("c".repeat(64));

    @Test void onlySupportedSingleReviewedStepsCanCorroborateHistory() {
        assertEquals("base", BatchCommitProvenance.readSingleStep(REVIEWED).orElseThrow().baseRevisionId());
        for (var malformed : List.of(
                REVIEWED.replace("-v4", "-v5"),
                REVIEWED.replace("clip.voiceover.replace", "clip.trim"),
                REVIEWED.replace("clip.voiceover.replace", "revision.restore"),
                REVIEWED.replace("proposalBasis", "renditionChange"),
                REVIEWED.replace("IMPORTED_PACKET", "DETECTED_SPLIT"),
                REVIEWED.replace("UNKNOWN", "SAVED"),
                REVIEWED.replace("stepIndex", "index"),
                REVIEWED.replace(":0,", ":1,"),
                REVIEWED.replace("steps", "sourceRevisionId"),
                REVIEWED.replace("}]}", "},{}]}"),
                REVIEWED.replace("c".repeat(64), "invalid"))) {
            assertTrue(BatchCommitProvenance.readSingleStep(malformed).isEmpty(), malformed);
        }
    }
}
