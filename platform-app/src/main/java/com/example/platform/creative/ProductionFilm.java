package com.example.platform.creative;

import com.example.platform.shared.authorization.CanonicalActor;
import java.util.Optional;

/** Film operations needed by an approved production set. The caller owns the reservation. */
public interface ProductionFilm {
    record Job(String id, String status) {}
    record Delivery(String projectId, String sourceRenderJobId, String timelineRevisionId,
                    String status, String artifactId, String deliveryId) {}
    record Measurement(long bytes, String digest) {}

    String submit(CanonicalActor actor, String revision, int endMillis, String key);
    Job job(String tenant, String project, String jobId);
    Optional<Delivery> findDelivery(String project, String key);
    Delivery createDelivery(String project, String jobId, String key);
    Measurement measure(String tenant, String project, String jobId, String artifactId);
}
