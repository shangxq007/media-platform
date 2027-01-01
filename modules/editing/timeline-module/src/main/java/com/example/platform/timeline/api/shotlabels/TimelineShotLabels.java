package com.example.platform.timeline.api.shotlabels;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Revision-pinned project editorial data, not canonical Timeline state. */
public interface TimelineShotLabels {
    String SCHEMA = "platform.shot-labels.v2";

    @Schema(name = "TimelineLabelShot", requiredProperties = {"trackId", "clipId", "label"})
    record Shot(String trackId, String clipId, String label) {}
    @Schema(requiredProperties = {"schemaVersion", "projectId", "baseRevisionId", "baseContentHash", "vocabulary", "shots"})
    record Document(String schemaVersion, String projectId, String baseRevisionId, String baseContentHash,
                    EditorialVocabulary vocabulary, List<Shot> shots) {}
    @Schema(requiredProperties = {"saveId", "expectedVersion", "document"})
    record Save(UUID saveId, @Schema(minimum = "0") Integer expectedVersion, Document document) {}
    record Saved(int version, Document document) {}
    record Result(boolean conflict, Saved saved) {}

    @Schema(name = "TimelineLabelSource")
    record Source(String revisionId, String contentHash, int revisionNumber, int version) {}
    record Before(int revisionNumber, int version) {}

    Optional<List<Source>> sources(String tenantId, String projectId, String destinationRevisionId,
                                   String contentHash, Before before);
    Optional<Saved> load(String tenantId, String projectId, String revisionId, String contentHash, Integer version);
    Optional<Result> save(String tenantId, String projectId, String revisionId, String actorId, Save save);
}
