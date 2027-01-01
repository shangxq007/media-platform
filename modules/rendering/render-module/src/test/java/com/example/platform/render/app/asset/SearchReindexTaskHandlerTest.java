package com.example.platform.render.app.asset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.outbox.coordination.TaskExecutionContext;
import com.example.platform.outbox.coordination.*;
import com.example.platform.sandbox.execution.TaskCapability;
import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.render.infrastructure.asset.SearchProjectionRepository;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SearchReindexTaskHandlerTest {

    private AssetObservationReader reader;
    private SearchProjectionRepository projectionRepo;
    private SearchReindexTaskHandler handler;

    @BeforeEach
    void setUp() {
        reader = mock(AssetObservationReader.class);
        projectionRepo = mock(SearchProjectionRepository.class);
        handler = new SearchReindexTaskHandler(reader, projectionRepo);
    }

    @Test
    void shouldReportReindexCapability() {
        assertEquals(TaskCapability.REINDEX, handler.capability());
    }

    @Test
    void missingScopeCannotFallBackToSystem() {
        PlatformJob job = new PlatformJob("j1", JobType.SEARCH_REINDEX, "ASSET", "a1",
                null, null, JobStatus.RUNNING, 1, 0, 0, 1, 0, 0,
                "{\"assetId\":\"a1\"}", null, Instant.now(), Instant.now(), null);
        PlatformTask task = new PlatformTask("t1", "j1", "REINDEX", TaskCapability.REINDEX, null,
                TaskStatus.PENDING, 0, 3, null, null, null, 0,
                null, null, null, null);
        TaskExecutionContext ctx = TaskExecutionContext.of(job, task);

        assertThrows(IllegalArgumentException.class, () -> handler.execute(ctx));
        verifyNoInteractions(reader, projectionRepo);
    }
    @Test
    void delayedIntentRequiresTheExactLockedCurrentObservation() {
        String digest = "a".repeat(64);
        var now = Instant.now();
        var current = new AssetSemanticMetadata("a1", digest, AssetSemanticMetadata.EnrichmentStatus.COMPLETE,
                "en", java.util.List.of(Transcript.of("test", "en", "current", 1, java.util.List.of())),
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                java.util.List.of(), now, now);
        when(reader.lockCompleted("tenant", "project", "a1", digest, "VIDEO", "ASR")).thenReturn(current);
        var payload = """
                {"assetId":"a1","tenantId":"tenant","projectId":"project","digest":"%s","assetType":"VIDEO",
                 "reason":"asset.enriched","status":"COMPLETE","updatedAt":"%s","capability":"ASR"}
                """.formatted(digest, now);
        TenantContext.set("tenant");
        try {
            assertThrows(IllegalArgumentException.class, () -> handler.execute(intent(payload.replace("\"project\"", "\"other\""))));
            assertThrows(IllegalArgumentException.class, () -> handler.execute(intent(payload.replace("COMPLETE", "FAILED"))));
            assertThrows(IllegalArgumentException.class, () -> handler.execute(intent(payload + "{}")));
            verifyNoInteractions(reader, projectionRepo);
            assertThrows(IllegalStateException.class, () -> handler.execute(intent(payload.replace(now.toString(), "old"))));
            verifyNoInteractions(projectionRepo);
            handler.execute(intent(payload));
            verify(projectionRepo).indexObservation("tenant", "project", "a1", "current");
        } finally {
            TenantContext.clear();
        }
    }

    private TaskExecutionContext intent(String payload) {
        var job = new PlatformJob("j1", JobType.SEARCH_REINDEX, "ASSET", "a1", "tenant", "project",
                JobStatus.RUNNING, 1, 0, 0, 1, 0, 0, payload, null, Instant.now(), Instant.now(), null);
        var task = new PlatformTask("t1", "j1", "REINDEX", TaskCapability.REINDEX, null,
                TaskStatus.PENDING, 0, 3, null, null, null, 0, null, null, null, null);
        return TaskExecutionContext.of(job, task);
    }
}
