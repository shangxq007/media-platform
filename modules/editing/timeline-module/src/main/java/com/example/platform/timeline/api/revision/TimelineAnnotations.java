package com.example.platform.timeline.api.revision;

import com.example.platform.timeline.api.revision.TimelineRevisionQueries.RevisionInfo;
import java.util.List;
import java.util.Optional;

/** Metadata commands never change a snapshot or its digest. */
public interface TimelineAnnotations {
    Optional<RevisionInfo> updateAnnotation(
            String projectId, String tenantId, String revisionId, String message, List<String> labels);
}
