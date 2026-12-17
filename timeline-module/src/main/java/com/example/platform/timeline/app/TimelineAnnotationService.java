package com.example.platform.timeline.app;

import com.example.platform.timeline.api.revision.TimelineAnnotations;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries.RevisionInfo;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TimelineAnnotationService implements TimelineAnnotations {
    private final TimelineRevisionRepository revisionRepository;

    public TimelineAnnotationService(TimelineRevisionRepository revisionRepository) {
        this.revisionRepository = revisionRepository;
    }

    @Override
    @Transactional
    public Optional<RevisionInfo> updateAnnotation(
            String projectId, String tenantId, String revisionId, String message, List<String> labels) {
        String trimmed = message == null ? "" : message.trim();
        if (trimmed.length() > 512) {
            trimmed = trimmed.substring(0, 512);
        }
        String labelsJson = TimelineRevisionLabelsJson.toJson(TimelineRevisionLabelsJson.normalize(labels));
        if (!revisionRepository.updateOwnedAnnotation(
                revisionId, projectId, tenantId, trimmed.isEmpty() ? null : trimmed, labelsJson)) {
            return Optional.empty();
        }
        return revisionRepository.findOwnedById(revisionId, projectId, tenantId)
                .map(TimelineRevisionQueryService::toInfo);
    }
}
