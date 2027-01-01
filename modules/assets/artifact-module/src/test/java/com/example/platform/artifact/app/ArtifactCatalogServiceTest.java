package com.example.platform.artifact.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.artifact.domain.ArtifactStatus;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import com.example.platform.artifact.api.ArtifactController;
import com.example.platform.shared.web.TenantContext;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ArtifactCatalogServiceTest {

    @Test
    void projectionReadsCanonicalRepositoryWithoutRegistrationFallback() {
        ArtifactCatalogRepository repository = mock(ArtifactCatalogRepository.class);
        ArtifactRelationRepository relations = mock(ArtifactRelationRepository.class);
        ArtifactCatalogEntry entry = new ArtifactCatalogEntry(
                "art-1", "job-1", "project-1", "VIDEO", null, null,
                10L, "a".repeat(64), ArtifactStatus.ACTIVE, null, Instant.now());
        when(repository.findById("tenant-1", "art-1")).thenReturn(Optional.of(entry));
        when(repository.countInProject("tenant-1", "project-1")).thenReturn(1);

        ArtifactCatalogService service = new ArtifactCatalogService(
                repository, relations);

        assertEquals(Optional.of(entry), service.findArtifact("tenant-1", "art-1"));
        var access = mock(ArtifactProjectAuthorizationPort.class);
        var controller = new ArtifactController(service, access);
        TenantContext.set("tenant-1");
        try {
            assertEquals(1, controller.overview("project-1").get("artifactCount"));
            var order = inOrder(access, repository);
            order.verify(access).requireRead("tenant-1", "project-1");
            order.verify(repository).countInProject("tenant-1", "project-1");
            doThrow(new IllegalStateException("refused")).when(access).requireRead("tenant-1", "project-2");
            assertThrows(IllegalStateException.class, () -> controller.overview("project-2"));
            verify(repository, never()).countInProject("tenant-1", "project-2");
        } finally {
            TenantContext.clear();
        }
        assertTrue(java.util.Arrays.stream(ArtifactCatalogService.class.getDeclaredMethods())
                .noneMatch(method -> java.util.Set.of(
                                "relateArtifacts", "registerArtifact", "save", "create",
                                "update", "delete", "remove", "tombstone", "purge")
                        .contains(method.getName())));
    }
}
