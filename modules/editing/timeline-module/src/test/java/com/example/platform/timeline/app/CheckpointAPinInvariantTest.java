package com.example.platform.timeline.app;
import com.example.platform.timeline.api.composition.TimelineCanonicalRejectionException;

import static com.example.platform.typedschema.jooq.generated.timeline.tables.ProjectRevisionCounter.PROJECT_REVISION_COUNTER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.example.platform.timeline.app.DefaultTimelineRevisionPersistence;
import com.example.platform.timeline.app.TimelineRevisionRefHeadUpdateAdapter;

import com.example.platform.artifact.app.ArtifactPinService;
import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactQueryService;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * CHECKPOINT_A — artifact-pin invariant boundary for the TimelineRevisionSaveService
 * write surface (Blocker C): missing artifact / wrong tenant / digest mismatch /
 * pin-registration failure / valid pins / patch path, all fail-closed.
 */
class CheckpointAPinInvariantTest {

    private static final String TENANT = "tenant-1";

    @AfterEach
    void clearAmbientTenant() {
        com.example.platform.shared.web.TenantContext.clear();
    }

    private static ContentDigest digest(String hex) {
        return new ContentDigest(ContentDigest.DigestAlgorithm.SHA_256, hex);
    }

    private static TimelineDocument pinnedDoc(String artifactIdHex, String digestHex) {
        TimelineClip clip = new TimelineClip(
                "c1", "stream-1", artifactIdHex, digestHex,
                com.example.platform.shared.time.MediaTime.ZERO,
                com.example.platform.shared.time.MediaTime.ofTicks(30, 1),
                com.example.platform.shared.time.MediaTime.ZERO,
                com.example.platform.shared.time.MediaTime.ofTicks(30, 1),
                "MEDIA_STREAM", null);
        TimelineTrack track = new TimelineTrack("v1", "v1",
                com.example.platform.timeline.canonical.TrackType.VIDEO, List.of(clip));
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(track), TimelineMetadata.empty());
    }

    private static Artifact artifact(String tenant, String digestHex) {
        return new Artifact(new ArtifactId("art-1"), tenant, digest(digestHex), 1024L,
                ArtifactMediaType.VIDEO, ArtifactKind.SOURCE_MEDIA, ArtifactState.AVAILABLE,
                1, java.time.Instant.EPOCH);
    }

    private org.jooq.DSLContext ownedProjectDsl() {
        org.jooq.DSLContext dsl = org.mockito.Mockito.mock(
                org.jooq.DSLContext.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
        // H7 V2 resolves the trusted project owner before pin validation and
        // independently verifies the explicit (tenant, project) pair. Model
        // both ownership facts so these tests reach the pin boundary they own.
        org.mockito.Mockito.when(dsl.select(org.mockito.ArgumentMatchers.<org.jooq.SelectField<String>>any())
                        .from(org.mockito.ArgumentMatchers.any(org.jooq.TableLike.class))
                        .where(org.mockito.ArgumentMatchers.any(org.jooq.Condition.class))
                        .fetchOne(org.mockito.ArgumentMatchers.<org.jooq.Field<String>>any()))
                .thenReturn(TENANT);
        org.mockito.Mockito.when(dsl.fetchExists(
                        org.mockito.ArgumentMatchers.any(org.jooq.Select.class)))
                .thenReturn(true);
        return dsl;
    }

    private TimelineRevisionSaveService saveService(ArtifactQueryService query, ArtifactPinService pinService,
            org.jooq.DSLContext dsl) {
        TimelineArtifactPinValidator validator = new TimelineArtifactPinValidator(query);
        // R5-C: all dependencies REQUIRED by construction — dsl/current/snapshot
        // are mocks (legacy null wiring is no longer constructible);
        // validator/pinService are the real/mocked pin boundary under test.
        return new TimelineRevisionSaveService(
                dsl,
                org.mockito.Mockito.mock(TimelineRevisionRefMutation.class),
                new TimelineContentDigester(),
                org.mockito.Mockito.mock(com.example.platform.timeline.adapter.TimelineSnapshotService.class),
                validator, pinService,
                effectAuthority(), revisionSemanticContextStore(),
                new DefaultTimelineRevisionPersistence(),
                new TimelineRevisionRefHeadUpdateAdapter(
                        org.mockito.Mockito.mock(TimelineRevisionRefMutation.class)),
                TestTimelineMutationContexts.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class));
    }

    private static com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority effectAuthority() {
        return new com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority(
                new com.example.platform.timeline.semantics.effect.EffectDefinitionVersionRegistry.InMemory(),
                new com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotStore.InMemory());
    }

    private static com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore revisionSemanticContextStore() {
        return org.mockito.Mockito.mock(com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore.class);
    }

    @Test
    void case1MissingArtifactFailsClosed() {
        com.example.platform.shared.web.TenantContext.set(TENANT);
        ArtifactQueryService query = mock(ArtifactQueryService.class);
        when(query.getArtifact(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Optional.empty());
        ArtifactPinService pinService = mock(ArtifactPinService.class);
        org.jooq.DSLContext dsl = ownedProjectDsl();
        TimelineRevisionSaveService svc = saveService(query, pinService, dsl);
        TimelineCanonicalRejectionException rejection = assertThrows(
                TimelineCanonicalRejectionException.class,
                () -> svc.saveRevision(
                        TestTimelineMutationContexts.user(TENANT, "p1", "user"),
                        null, pinnedDoc("art-1", "a".repeat(64))),
                "missing artifact must fail closed before any write");
        assertPinRejection(rejection, "does not exist for tenant " + TENANT);
        assertNoWriteStarted(dsl, pinService);
    }

    @Test
    void case2WrongTenantFailsClosed() {
        com.example.platform.shared.web.TenantContext.set(TENANT);
        ArtifactQueryService query = mock(ArtifactQueryService.class);
        // artifact exists for another tenant → cross-tenant lookup returns empty
        when(query.getArtifact(TENANT, new ArtifactId("art-1")))
                .thenReturn(Optional.empty());
        when(query.getArtifact("tenant-2", new ArtifactId("art-1")))
                .thenReturn(Optional.of(artifact("tenant-2", "a".repeat(64))));
        ArtifactPinService pinService = mock(ArtifactPinService.class);
        org.jooq.DSLContext dsl = ownedProjectDsl();
        TimelineRevisionSaveService svc = saveService(query, pinService, dsl);
        TimelineCanonicalRejectionException rejection = assertThrows(
                TimelineCanonicalRejectionException.class,
                () -> svc.saveRevision(
                        TestTimelineMutationContexts.user(TENANT, "p1", "user"),
                        null, pinnedDoc("art-1", "a".repeat(64))),
                "wrong tenant must fail closed");
        assertPinRejection(rejection, "does not exist for tenant " + TENANT);
        assertNoWriteStarted(dsl, pinService);
    }

    @Test
    void case3DigestMismatchFailsClosed() {
        com.example.platform.shared.web.TenantContext.set(TENANT);
        ArtifactQueryService query = mock(ArtifactQueryService.class);
        Artifact artifact = artifact(TENANT, "b".repeat(64));
        when(query.getArtifact(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Optional.of(artifact));
        ArtifactPinService pinService = mock(ArtifactPinService.class);
        org.jooq.DSLContext dsl = ownedProjectDsl();
        TimelineRevisionSaveService svc = saveService(query, pinService, dsl);
        TimelineCanonicalRejectionException rejection = assertThrows(
                TimelineCanonicalRejectionException.class,
                () -> svc.saveRevision(
                        TestTimelineMutationContexts.user(TENANT, "p1", "user"),
                        null, pinnedDoc("art-1", "a".repeat(64))),
                "digest mismatch must fail closed");
        assertPinRejection(rejection, "content digest mismatch");
        assertNoWriteStarted(dsl, pinService);
    }

    @Test
    void case4PinRegistrationFailureFailsSave() {
        // validator passes (artifact exists, digest matches); pin registration
        // throws → the save must FAIL (never a partial success). The real
        // rollback semantics are provided by the explicit jOOQ transaction
        // around saveRevision (revision insert + pin registration + head update
        // are one atomic unit — exercised on real PostgreSQL by the R5-C real
        // DB failure ITs); at unit level we prove the save never returns
        // success when pin registration fails (MOCK_FAILURE_INJECTION).
        com.example.platform.shared.web.TenantContext.set(TENANT);
        ArtifactQueryService query = mock(ArtifactQueryService.class);
        Artifact artifact = artifact(TENANT, "a".repeat(64));
        when(query.getArtifact(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Optional.of(artifact));
        ArtifactPinService pinService = mock(ArtifactPinService.class);
        var failure = new IllegalStateException("pin registration failure");
        org.mockito.Mockito.doThrow(failure)
                .when(pinService).registerRevisionPinsTx(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
        // The transaction callable must actually run for the mocked pin
        // registration failure to fire inside the save flow.
        org.jooq.DSLContext txDsl = org.mockito.Mockito.mock(org.jooq.DSLContext.class,
                org.mockito.Answers.RETURNS_DEEP_STUBS);
        org.jooq.DSLContext dslMock = ownedProjectDsl();
        var counter = PROJECT_REVISION_COUNTER;
        when(txDsl.update(counter)
                .set(counter.NEXT_REVISION_NUMBER, counter.NEXT_REVISION_NUMBER.add(1L))
                .where(counter.PROJECT_ID.eq("p1"))
                .returning(counter.NEXT_REVISION_NUMBER)
                .fetchOne(counter.NEXT_REVISION_NUMBER)).thenReturn(1L);
        org.mockito.Mockito.when(dslMock.transactionResult(org.mockito.ArgumentMatchers.<org.jooq.TransactionalCallable<Object>>any()))
                .thenAnswer(inv -> {
                    org.jooq.TransactionalCallable<Object> callable = inv.getArgument(0);
                    var tx = mock(org.jooq.Configuration.class);
                    when(tx.dsl()).thenReturn(txDsl);
                    return callable.run(tx);
                });
        TimelineRevisionSaveService svc = saveService(query, pinService, dslMock);
        var thrown = assertThrows(IllegalStateException.class,
                () -> svc.saveRevision(
                        TestTimelineMutationContexts.user(TENANT, "p1", "user"),
                        null, pinnedDoc("art-1", "a".repeat(64))),
                "pin registration failure must fail the whole save (no visible dangling revision)");
        org.junit.jupiter.api.Assertions.assertSame(failure, thrown);
        org.mockito.Mockito.verify(pinService).registerRevisionPinsTx(
                org.mockito.ArgumentMatchers.same(txDsl), org.mockito.ArgumentMatchers.eq("p1"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(TENANT),
                org.mockito.ArgumentMatchers.eq(List.of(new ArtifactPinService.ArtifactPin(
                        new ArtifactId("art-1"), digest("a".repeat(64))))));
    }

    @Test
    void case5ValidPinsPassValidation() {
        com.example.platform.shared.web.TenantContext.set(TENANT);
        ArtifactQueryService query = mock(ArtifactQueryService.class);
        Artifact artifact = artifact(TENANT, "a".repeat(64));
        when(query.getArtifact(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(Optional.of(artifact));
        TimelineArtifactPinValidator validator = new TimelineArtifactPinValidator(query);
        TimelineDocument doc = pinnedDoc("art-1", "a".repeat(64));
        // The typed save path is exercised above. This case isolates pin validation.
        TimelineArtifactPinValidator.ValidationResult result = validator.validate(TENANT,
                java.util.List.of(new TimelineArtifactPinExtractor.ArtifactPin(
                        new ArtifactId("art-1"), digest("a".repeat(64)))));
        assertTrue(result.valid(), "valid pins must validate: " + result.violations());
        assertTrue(doc.getTracks().get(0).clips().get(0).getArtifactId().equals("art-1"),
                "pinned clip carries the artifact id");
    }

    @Test
    void case6NullPinBoundaryRejectedByConstruction() {
        // R5-C: a save surface WITHOUT the artifact-pin boundary cannot even be
        // CONSTRUCTED — required dependencies are non-null by construction
        // (Objects.requireNonNull). No public constructor permits a save/
        // restore surface with a missing validator or pin service.
        TimelineContentDigester digester = new TimelineContentDigester();
        assertThrows(NullPointerException.class,
                () -> new TimelineRevisionSaveService(
                        org.mockito.Mockito.mock(org.jooq.DSLContext.class),
                        org.mockito.Mockito.mock(TimelineRevisionRefMutation.class),
                        digester,
                        org.mockito.Mockito.mock(com.example.platform.timeline.adapter.TimelineSnapshotService.class),
                        null,
                        org.mockito.Mockito.mock(ArtifactPinService.class),
                        effectAuthority(), revisionSemanticContextStore(), new DefaultTimelineRevisionPersistence(), new TimelineRevisionRefHeadUpdateAdapter(org.mockito.Mockito.mock(TimelineRevisionRefMutation.class)), TestTimelineMutationContexts.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class)),
                "null artifactPinValidator must be rejected by construction");
        assertThrows(NullPointerException.class,
                () -> new TimelineRevisionSaveService(
                        org.mockito.Mockito.mock(org.jooq.DSLContext.class),
                        org.mockito.Mockito.mock(TimelineRevisionRefMutation.class),
                        digester,
                        org.mockito.Mockito.mock(com.example.platform.timeline.adapter.TimelineSnapshotService.class),
                        new TimelineArtifactPinValidator(mock(ArtifactQueryService.class)),
                        null,
                        effectAuthority(), revisionSemanticContextStore(), new DefaultTimelineRevisionPersistence(), new TimelineRevisionRefHeadUpdateAdapter(org.mockito.Mockito.mock(TimelineRevisionRefMutation.class)), TestTimelineMutationContexts.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class)),
                        "null artifactPinService must be rejected by construction");
                        assertThrows(NullPointerException.class,
                        () -> new TimelineRevisionSaveService(
                                null,
                                org.mockito.Mockito.mock(TimelineRevisionRefMutation.class),
                                digester,
                                org.mockito.Mockito.mock(com.example.platform.timeline.adapter.TimelineSnapshotService.class),
                                new TimelineArtifactPinValidator(mock(ArtifactQueryService.class)),
                                org.mockito.Mockito.mock(ArtifactPinService.class),
                                effectAuthority(), revisionSemanticContextStore(), new DefaultTimelineRevisionPersistence(), new TimelineRevisionRefHeadUpdateAdapter(org.mockito.Mockito.mock(TimelineRevisionRefMutation.class)), TestTimelineMutationContexts.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class)),
                        "null dsl must be rejected by construction");
        // ROADMAP20 authority integration: Effect authority + context store are
        // REQUIRED BY CONSTRUCTION — a save surface without them cannot exist.
        assertThrows(NullPointerException.class,
                () -> new TimelineRevisionSaveService(
                        org.mockito.Mockito.mock(org.jooq.DSLContext.class),
                        org.mockito.Mockito.mock(TimelineRevisionRefMutation.class),
                        digester,
                        org.mockito.Mockito.mock(com.example.platform.timeline.adapter.TimelineSnapshotService.class),
                        new TimelineArtifactPinValidator(mock(ArtifactQueryService.class)),
                        org.mockito.Mockito.mock(ArtifactPinService.class),
                        null, revisionSemanticContextStore(), new DefaultTimelineRevisionPersistence(), new TimelineRevisionRefHeadUpdateAdapter(org.mockito.Mockito.mock(TimelineRevisionRefMutation.class)), TestTimelineMutationContexts.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class)),
                "null Effect snapshot authority must be rejected by construction");
    }

    private static void assertPinRejection(
            TimelineCanonicalRejectionException rejection, String expectedMessageFragment) {
        assertEquals(1, rejection.adapterDiagnostics().size(),
                "pin failure must expose one exact adapter diagnostic");
        TimelineCanonicalRejectionException.AdapterDiagnostic diagnostic =
                rejection.adapterDiagnostics().get(0);
        assertEquals(TimelineCanonicalRejectionException.Code.TIMELINE_SOURCE_REF_INVALID,
                diagnostic.code(), "artifact-pin failures use the frozen source-ref code");
        assertTrue(diagnostic.message().contains(expectedMessageFragment),
                "pin diagnostic must preserve its exact failure meaning: " + diagnostic.message());
    }

    private static void assertNoWriteStarted(
            org.jooq.DSLContext dsl, ArtifactPinService pinService) {
        org.mockito.Mockito.verify(dsl, org.mockito.Mockito.never()).transactionResult(
                org.mockito.ArgumentMatchers.<org.jooq.TransactionalCallable<Object>>any());
        org.mockito.Mockito.verifyNoInteractions(pinService);
    }
}
