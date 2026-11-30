package com.example.platform.timeline.api.shotlabels;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Revision-pinned project editorial data, not canonical Timeline state. */
public interface TimelineShotLabels {
    String SCHEMA = "platform.shot-labels.v1";
    enum Label { INTERVIEW, GARDEN_WIDE, CHAPTER_OPENING, OTHER }

    record Shot(String trackId, String clipId, Label label) {}
    record Document(String schemaVersion, String projectId, String baseRevisionId, String baseContentHash,
                    List<Shot> shots) {}
    record Save(UUID saveId, Integer expectedVersion, Document document) {}
    record Saved(int version, Document document) {}
    record Result(boolean conflict, Saved saved) {}

    record Source(String revisionId, String contentHash, int revisionNumber, int version) {}
    record Before(int revisionNumber, int version) {}

    Optional<List<Source>> sources(String tenantId, String projectId, String destinationRevisionId,
                                   String contentHash, Before before);
    Optional<Saved> load(String tenantId, String projectId, String revisionId, String contentHash, Integer version);
    Optional<Result> save(String tenantId, String projectId, String revisionId, String actorId, Save save);
}
