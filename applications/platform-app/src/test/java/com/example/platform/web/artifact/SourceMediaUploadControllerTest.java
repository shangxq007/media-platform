package com.example.platform.web.artifact;

import com.example.platform.artifact.contract.*;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.app.ArtifactSourceCatalog;
import com.example.platform.entitlement.api.commercial.*;
import com.example.platform.entitlement.app.QuotaUsageAuthority;
import com.example.platform.entitlement.app.QuotaPolicyService;
import com.example.platform.entitlement.domain.QuotaUsageResult;
import com.example.platform.identity.api.project.ProjectScopeQueries;
import com.example.platform.identity.api.project.ProjectScope;
import com.example.platform.entitlement.domain.QuotaUsageCommand;
import com.example.platform.identity.api.dto.ProjectResponse;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.storage.api.*;
import com.example.platform.storage.contract.*;
import com.example.platform.security.TimelineProjectAuthorizationService;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SourceMediaUploadControllerTest {
    private static PlatformTransactionManager transactions() {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return manager;
    }
    @AfterEach void clear() { TenantContext.clear(); }

    @Test void scopeAndCommercialDecisionPrecedeAnyStorageWrite() {
        TenantContext.set("tenant-a");
        var authorization = mock(TimelineProjectAuthorizationService.class);
        var projects = mock(ProjectReadQuery.class);
        var scopes = mock(ProjectScopeQueries.class);
        var commercial = mock(CommercialAdmissionPort.class);
        var quota = mock(QuotaUsageAuthority.class);
        var storage = mock(StorageSourceUploadPort.class);
        var artifacts = mock(ArtifactUploadAdmissionPort.class);
        var sourceFacts = mock(ArtifactSourceFactsQuery.class);
        var sourceCatalog = mock(ArtifactSourceCatalog.class);
        when(authorization.requireWrite("tenant-a", "project-a")).thenReturn(
                CanonicalActor.user("actor-a", "tenant-a", Set.of(), "test"));
        when(projects.getProject("tenant-a", "project-a")).thenReturn(
                new ProjectResponse("project-a", "tenant-a", "p", "", "ACTIVE",
                        Instant.now(), "workspace-a"));
        when(commercial.decideForAcceptance(any())).thenReturn(new CommercialDecision(
                PrincipalRef.tenantScoped("tenant-a", PrincipalType.ORGANIZATION, "tenant-a"),
                "artifact.source.upload", false, CommercialDecisionReason.NOT_ENTITLED,
                java.util.List.of(), "v1", "decision-1", Instant.now()));
        var controller = new SourceMediaUploadController(authorization, projects, scopes,
                commercial, quota, new QuotaPolicyService(), storage, artifacts, sourceFacts, sourceCatalog, transactions(), mock(com.example.platform.creative.CameraLibrary.class));
        byte[] media = new byte[]{0, 0, 0, 16, 102, 116, 121, 112, 105, 115, 111, 109, 0, 0, 0, 0};
        assertThrows(ResponseStatusException.class, () -> controller.upload(
                "tenant-a", "project-a", "upload-1",
                new MockMultipartFile("file", "source.mp4", "video/mp4", media), null, null));
        verifyNoInteractions(quota, storage, artifacts);
    }

    @Test void successfulAdmissionReturnsOnlyLogicalPin() throws Exception {
        exerciseUpload(null);
    }

    @Test void retryAfterStorageInterruptionDoesNotProbeOrChargeFirstAttempt() throws Exception {
        exerciseUpload("interruption");
    }

    @Test void retryAfterProbeFailureDoesNotChargeOrPublishFirstAttempt() throws Exception {
        exerciseUpload("probe");
    }

    @Test void retryAfterAdmissionFailureRollsBackQuotaAndDoesNotPublishFirstAttempt() throws Exception {
        exerciseUpload("admission");
    }

    @Test void newOverQuotaUploadDoesNotStageOrProbe() throws Exception {
        exerciseUpload("denied");
    }

    @Test void chargedReplayAtLimitPreservesLongKeyAndBoundsTrace() throws Exception {
        exerciseUpload("replay");
    }

    @Test void revokedWriteAfterPreparationRollsBackWithoutCharging() throws Exception {
        exerciseUpload("revoked");
    }

    @Test void changedWorkspaceAfterPreparationCannotRedirectUpload() throws Exception {
        exerciseUpload("moved");
    }

    @Test void missingPredecessorAtCommitRollsBackWithoutPublication() throws Exception {
        exerciseUpload("previous");
    }

    private void exerciseUpload(String failure) throws Exception {
        TenantContext.set("tenant-a");
        var authorization = mock(TimelineProjectAuthorizationService.class);
        var projects = mock(ProjectReadQuery.class);
        var scopes = mock(ProjectScopeQueries.class);
        var commercial = mock(CommercialAdmissionPort.class);
        var quota = mock(QuotaUsageAuthority.class);
        var storage = mock(StorageSourceUploadPort.class);
        var artifacts = mock(ArtifactUploadAdmissionPort.class);
        var sourceFacts = mock(ArtifactSourceFactsQuery.class);
        var sourceCatalog = mock(ArtifactSourceCatalog.class);
        var actor = CanonicalActor.user("actor-a", "tenant-a", Set.of(), "test");
        when(authorization.requireWrite("tenant-a", "project-a")).thenReturn(actor);
        when(authorization.requireRead("tenant-a", "project-a")).thenReturn(actor);
        when(scopes.resolveForAcceptance("tenant-a", "project-a")).thenReturn(
                new ProjectScope("tenant-a", "workspace-a", "project-a"));
        when(projects.getProject("tenant-a", "project-a")).thenReturn(
                new ProjectResponse("project-a", "tenant-a", "p", "", "ACTIVE",
                        Instant.now(), "workspace-a"));
        when(commercial.decideForAcceptance(any())).thenReturn(new CommercialDecision(
                PrincipalRef.tenantScoped("tenant-a", PrincipalType.ORGANIZATION, "tenant-a"),
                "artifact.source.upload", true, CommercialDecisionReason.ALLOWED,
                java.util.List.of(), "v1", "decision-1", Instant.now()));
        var quotaResult = mock(QuotaUsageResult.class);
        when(quotaResult.applied()).thenReturn(true);
        when(quotaResult.operationId()).thenReturn("quota-operation-1");
        when(quota.execute(any())).thenReturn(quotaResult);
        var issuance = mock(StorageObjectIssuance.IssuanceResult.class);
        var placement = mock(StorageObjectIssuance.BackendPlacementResult.class);
        var receipt = mock(StorageObjectIssuance.PlacementReceipt.class);
        var location = mock(com.example.platform.storage.contract.identity.StorageObjectLocation.class);
        when(issuance.objectId()).thenReturn(new StorageObjectId("object-1"));
        when(issuance.placement()).thenReturn(placement);
        when(issuance.receipt()).thenReturn(receipt);
        when(placement.replicaId()).thenReturn(new StorageReplicaId("replica-1"));
        when(placement.location()).thenReturn(location);
        when(location.providerId()).thenReturn(new StorageProviderId("provider-1"));
        when(receipt.receiptId()).thenReturn("receipt-1");
        when(placement.committedDigest()).thenReturn(ContentDigest.sha256("a".repeat(64)));
        when(placement.committedLength()).thenReturn(16L);
        when(storage.writeSource(any(), any(), any(), eq(16L), eq("video/mp4"))).thenReturn(
                new StorageOutputPort.WrittenOutput(issuance, mock(StorageReference.class)));
        when(artifacts.prepare(any())).thenReturn(mock(ArtifactUploadAdmissionPort.PreparedSource.class));
        when(artifacts.admitPrepared(any(), any())).thenReturn(new ArtifactUploadAdmissionPort.AdmissionResult(
                new ArtifactId("artifact-1"), "fingerprint-1"));
        when(sourceFacts.find(any(), any(), any(), any())).thenReturn(Optional.of(new ArtifactSourceFacts(
                com.example.platform.shared.time.MediaTime.ofMillis(1000),
                java.util.List.of(new ArtifactSourceFacts.Stream("artifact-1:s0", ArtifactSourceFacts.Kind.VIDEO,
                        com.example.platform.shared.time.MediaTime.ofMillis(1000))))));
        var manager = transactions();
        var controller = new SourceMediaUploadController(authorization, projects, scopes,
                commercial, quota, new QuotaPolicyService(), storage, artifacts, sourceFacts, sourceCatalog, manager,
                mock(com.example.platform.creative.CameraLibrary.class));
        byte[] media = new byte[]{0, 0, 0, 16, 102, 116, 121, 112, 105, 115, 111, 109, 0, 0, 0, 0};
        var file = new MockMultipartFile("file", "C:\\private/inputs/source.mp4", "video/mp4", media);
        boolean replay = "replay".equals(failure);
        String key = replay ? "k".repeat(128) : "upload-1";
        if (replay || "denied".equals(failure)) {
            when(commercial.decideForAcceptance(any())).thenAnswer(call -> {
                CommercialAdmissionRequest request = call.getArgument(0);
                return new CommercialDecision(request.principal(), request.action(), false,
                        CommercialDecisionReason.QUOTA_EXCEEDED, java.util.List.of(), "v1",
                        request.traceId(), request.decidedAt());
            });
            when(quota.alreadyApplied(any())).thenReturn(replay);
        }
        if (failure != null && !replay) {
            org.junit.jupiter.api.function.Executable first =
                    () -> controller.upload("tenant-a", "project-a", "upload-1", file, null, null);
            switch (failure) {
                case "denied" -> {
                    assertEquals(403, assertThrows(ResponseStatusException.class, first).getStatusCode().value());
                    verify(quota).alreadyApplied(any());
                    verify(quota, never()).execute(any());
                    verifyNoInteractions(storage, artifacts, sourceCatalog, sourceFacts);
                    return;
                }
                case "revoked", "moved", "previous" -> {
                    if ("revoked".equals(failure)) {
                        when(authorization.requireWrite("tenant-a", "project-a")).thenReturn(actor)
                                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
                    } else if ("moved".equals(failure)) {
                        when(scopes.resolveForAcceptance("tenant-a", "project-a")).thenReturn(
                                new ProjectScope("tenant-a", "other", "project-a"));
                    } else {
                        var previous = new ArtifactSourceCatalog.SourcePredecessor("prior", "e".repeat(64));
                        var facts = mock(ArtifactSourceFacts.class);
                        when(sourceFacts.find(eq("tenant-a"), eq("project-a"), eq(new ArtifactId("prior")),
                                eq(ContentDigest.sha256(previous.contentDigest()))))
                                .thenReturn(Optional.of(facts)).thenReturn(Optional.empty());
                        first = () -> controller.upload("tenant-a", "project-a", key, file, null, previous);
                    }
                    assertEquals("previous".equals(failure) ? 404 : 403,
                            assertThrows(ResponseStatusException.class, first).getStatusCode().value());
                    verify(artifacts).prepare(any());
                    verify(artifacts, never()).admitPrepared(any(), any());
                    verify(manager).rollback(any());
                    verifyNoInteractions(quota, sourceCatalog);
                    return;
                }
                case "interruption" -> {
                    when(storage.writeSource(any(), any(), any(), eq(16L), eq("video/mp4")))
                            .thenThrow(new java.io.UncheckedIOException(new java.io.InterruptedIOException("incomplete upload")))
                            .thenReturn(new StorageOutputPort.WrittenOutput(issuance, mock(StorageReference.class)));
                    assertThrows(java.io.UncheckedIOException.class, first);
                    verifyNoInteractions(artifacts, quota);
                }
                case "probe" -> {
                    when(artifacts.prepare(any())).thenThrow(new IllegalArgumentException("probe rejected"))
                            .thenReturn(mock(ArtifactUploadAdmissionPort.PreparedSource.class));
                    assertThrows(IllegalArgumentException.class, first);
                    verify(artifacts, never()).admitPrepared(any(), any());
                    verifyNoInteractions(quota);
                }
                case "admission" -> {
                    when(artifacts.admitPrepared(any(), any())).thenThrow(new IllegalStateException("admission failed"))
                            .thenReturn(new ArtifactUploadAdmissionPort.AdmissionResult(
                                    new ArtifactId("artifact-1"), "fingerprint-1"));
                    assertThrows(IllegalStateException.class, first);
                    verify(manager).rollback(any());
                    verify(quota).execute(any());
                }
                default -> throw new AssertionError(failure);
            }
            verifyNoInteractions(sourceCatalog, sourceFacts);
        }
        var result = controller.upload("tenant-a", "project-a", key, file, null, null);
        if (replay) {
            var command = ArgumentCaptor.forClass(QuotaUsageCommand.class);
            verify(quota).execute(command.capture());
            assertEquals("source-upload:project-a:" + key, command.getValue().idempotencyKey());
            assertEquals(64, command.getValue().traceId().length());
            verify(quota, times(2)).alreadyApplied(command.getValue());
        }
        var keys = ArgumentCaptor.forClass(IssuanceIdempotencyKey.class);
        verify(storage, times(failure == null || replay ? 1 : 2)).writeSource(any(),keys.capture(),any(),eq(16L),eq("video/mp4"));
        assertEquals("source-upload:project-a:" + key, keys.getValue().value());
        assertEquals(1, keys.getAllValues().stream().map(IssuanceIdempotencyKey::value).distinct().count());
        assertEquals("artifact-1", result.artifactId());
        var wire = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(result);
        assertFalse(wire.has("mediaAssetId"));
        assertEquals("artifact-1", wire.path("artifactId").asText());
        assertEquals("source.mp4", result.name());
        assertEquals("a".repeat(64), result.contentDigest());
        verify(sourceCatalog).recordUpload(eq("tenant-a"), eq("project-a"), eq(new ArtifactId("artifact-1")),
                eq(ContentDigest.sha256("a".repeat(64))), eq("source.mp4"), org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull());
        var captured = ArgumentCaptor.forClass(ArtifactUploadAdmission.class);
        verify(artifacts, times("admission".equals(failure) ? 2 : 1)).admitPrepared(any(), captured.capture());
        assertEquals("project-a", captured.getValue().scope().projectId());
        assertEquals("workspace-a", captured.getValue().scope().workspaceId());
        assertEquals("quota-operation-1", captured.getValue().quotaDecisionId());
    }

    @Test void sourceBrowserRequiresProjectReadAndReturnsOnlyScopedLogicalPins() {
        var authorization = mock(TimelineProjectAuthorizationService.class);
        var sourceFacts = mock(ArtifactSourceFactsQuery.class);
        var sourceCatalog = mock(ArtifactSourceCatalog.class);
        var controller = new SourceMediaUploadController(authorization, mock(ProjectReadQuery.class),
                mock(ProjectScopeQueries.class), mock(CommercialAdmissionPort.class),
                mock(QuotaUsageAuthority.class), new QuotaPolicyService(),
                mock(StorageSourceUploadPort.class), mock(ArtifactUploadAdmissionPort.class), sourceFacts, sourceCatalog, transactions(), mock(com.example.platform.creative.CameraLibrary.class));
        var facts = new ArtifactSourceFacts(com.example.platform.shared.time.MediaTime.ofMillis(1000),
                java.util.List.of(new ArtifactSourceFacts.Stream("stream-1", ArtifactSourceFacts.Kind.VIDEO,
                        com.example.platform.shared.time.MediaTime.ofMillis(1000))));
        when(sourceCatalog.list("tenant-a", "project-a", 25)).thenReturn(java.util.List.of(
                new ArtifactSourceCatalog.SourceEntry(new ArtifactId("artifact-1"),
                        ContentDigest.sha256("a".repeat(64)), 100L, "source.mp4", facts, null, new ArtifactSourceCatalog.SourcePredecessor("prior", "e".repeat(64)))));
        var rows = controller.list("tenant-a", "project-a", 25);
        verify(authorization).requireRead("tenant-a", "project-a");
        assertEquals(1, rows.size());
        assertEquals("source.mp4", rows.getFirst().name());
        assertEquals("prior", rows.getFirst().previous().artifactId());
        assertEquals("e".repeat(64), rows.getFirst().previous().contentDigest());
        assertEquals("artifact-1", rows.getFirst().artifactId());
        assertFalse(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(rows).get(0).has("mediaAssetId"));
        assertEquals("stream-1", rows.getFirst().streams().getFirst().streamId());
    }

    @Test void invalidClientFileNameIsRejectedBeforeQuotaOrStorageSideEffects() {
        var authorization = mock(TimelineProjectAuthorizationService.class);
        var projects = mock(ProjectReadQuery.class);
        var scopes = mock(ProjectScopeQueries.class);
        var quota = mock(QuotaUsageAuthority.class);
        var storage = mock(StorageSourceUploadPort.class);
        var artifacts = mock(ArtifactUploadAdmissionPort.class);
        when(projects.getProject("tenant-a", "project-a")).thenReturn(
                new ProjectResponse("project-a", "tenant-a", "p", "", "ACTIVE",
                        Instant.now(), "workspace-a"));
        when(authorization.requireWrite("tenant-a", "project-a")).thenReturn(
                CanonicalActor.user("actor-a", "tenant-a", Set.of(), "test"));
        var controller = new SourceMediaUploadController(authorization, projects, scopes,
                mock(CommercialAdmissionPort.class), quota, new QuotaPolicyService(), storage,
                artifacts, mock(ArtifactSourceFactsQuery.class), mock(ArtifactSourceCatalog.class), transactions(), mock(com.example.platform.creative.CameraLibrary.class));
        var invalid = new MockMultipartFile("file", "invalid\nname.mp4", "video/mp4", new byte[]{1});

        assertThrows(ResponseStatusException.class,
                () -> controller.upload("tenant-a", "project-a", "upload-1", invalid, null, null));
        for (var refused : java.util.List.of(
                new MockMultipartFile("file", "empty.mp4", "video/mp4", new byte[0]),
                new MockMultipartFile("file", "x".repeat(257), "video/mp4", new byte[]{1}),
                new MockMultipartFile("file", "hint.mp4", "application/octet-stream", new byte[]{1}))) {
            assertThrows(ResponseStatusException.class,
                    () -> controller.upload("tenant-a", "project-a", "upload-1", refused, null, null));
        }
        verifyNoInteractions(quota, storage, artifacts);
    }
}
