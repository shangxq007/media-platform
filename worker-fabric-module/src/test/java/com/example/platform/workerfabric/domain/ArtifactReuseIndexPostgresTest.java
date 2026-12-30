package com.example.platform.workerfabric.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.artifact.app.ArtifactPinService.ArtifactPin;
import com.example.platform.execution.taskgraph.ExecutionReuseKey;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.workerfabric.infrastructure.JooqArtifactReuseIndex;
import com.example.platform.workerfabric.infrastructure.JooqAtomicAssignmentGrantBoundary;
import com.example.platform.workerfabric.infrastructure.JooqWorkerFabricRegistrationBoundary;
import com.example.platform.workerfabric.reuse.ReusableArtifactPublication;
import com.example.platform.workerfabric.reuse.ReusableArtifactRecord;
import com.example.platform.workerfabric.reuse.ReusePublicationResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PostgreSQL acceptance for persistent tenant-scoped pending/winning reuse publication. */
class ArtifactReuseIndexPostgresTest extends PostgresTestContainerSupport {

    private static final Instant NOW = TaskCTestFixture.NOW;
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String TENANT = "tenant-reuse";
    private static final ArtifactId ARTIFACT_ID = new ArtifactId("artifact-reuse-pg");
    private static final ContentDigest ARTIFACT_DIGEST = digest("artifact-bytes");
    private static DataSource dataSource;
    private static DSLContext dsl;
    private static JooqArtifactReuseIndex index;
    private final ExecutionReuseKey reuseKey = key("postgres-index-" + java.util.UUID.randomUUID());

    @BeforeAll
    static void startDatabaseAuthority() {
        // The launcher migrates this class's disposable database. Every test uses a distinct key and attempts.
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, SQLDialect.POSTGRES);
        dsl.execute(
                """
                insert into artifacts.artifact (
                    id, tenant_id, content_digest, byte_length, media_type,
                    artifact_kind, state, schema_version, created_at, workspace_id)
                values (?, ?, ?, 14, 'VIDEO', 'RENDER_MASTER', 'AVAILABLE', 1,
                        cast(? as timestamp), 'legacy')
                """,
                ARTIFACT_ID.value(), TENANT, ARTIFACT_DIGEST.canonicalValue(),
                OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
        index = new JooqArtifactReuseIndex(dsl);
    }

    @AfterAll
    static void closeDatabaseAuthority() {
        closeDataSource(dataSource);
    }

    @Test
    void pendingIsInvisibleThenMatchingCompletionActivatesTenantScopedWinner() {
        AssignmentGrant grant = grant(801);
        ReusableArtifactPublication publication = publication(grant);

        assertThat(index.stageWinningPublication(publication))
                .isEqualTo(ReusePublicationResult.STAGED_PENDING);
        assertThat(index.stageWinningPublication(publication))
                .isEqualTo(ReusePublicationResult.PENDING_IDEMPOTENT);
        ReusableArtifactPublication conflictingPublication = publication(grant(804));
        assertThat(index.stageWinningPublication(conflictingPublication))
                .isEqualTo(ReusePublicationResult.CONFLICT_REJECTED);
        assertThat(index.lookup(TENANT, reuseKey)).isEmpty();
        assertThat(index.lookup("other-tenant", reuseKey)).isEmpty();

        CompletionEvidence completion = recordAuthoritativeCompletion(grant);
        assertThat(index.activateWinningPublication(publication, completion))
                .isEqualTo(ReusePublicationResult.ACTIVATED_WINNER);
        assertThat(index.activateWinningPublication(publication, completion))
                .isEqualTo(ReusePublicationResult.WINNER_IDEMPOTENT);
        assertThat(index.stageWinningPublication(conflictingPublication))
                .isEqualTo(ReusePublicationResult.CONFLICT_REJECTED);
        assertThat(index.lookup(TENANT, reuseKey)).contains(publication.record());
        assertThat(index.lookup("other-tenant", reuseKey)).isEmpty();
        assertThat(index.evict(publication.record())).isTrue();
        assertThat(index.lookup(TENANT, reuseKey)).isEmpty();
        assertThat(dsl.fetchExists(
                DSL.selectOne().from("artifacts.artifact").where(DSL.field("id").eq(ARTIFACT_ID.value()))))
                .isTrue();
    }

    @Test
    void delayedEvictionCannotRemovePendingOrReplacementWinner() throws Exception {
        var first = grant(805);
        var original = publication(first);
        assertThat(index.stageWinningPublication(original)).isEqualTo(ReusePublicationResult.STAGED_PENDING);
        assertThat(index.evict(original.record())).isFalse();
        assertThat(index.activateWinningPublication(original, recordAuthoritativeCompletion(first)))
                .isEqualTo(ReusePublicationResult.ACTIVATED_WINNER);

        var read = new java.util.concurrent.CountDownLatch(1);
        var replaced = new java.util.concurrent.CountDownLatch(1);
        var reader = Executors.newSingleThreadExecutor();
        try {
            var delayed = reader.submit(() -> {
                var winner = index.lookup(TENANT, reuseKey).orElseThrow();
                read.countDown();
                assertThat(replaced.await(20, TimeUnit.SECONDS)).isTrue();
                return index.evict(winner);
            });
            assertThat(read.await(20, TimeUnit.SECONDS)).isTrue();
            assertThat(index.evict(original.record())).isTrue();
            var second = grant(806);
            var replacement = publication(second);
            assertThat(index.stageWinningPublication(replacement)).isEqualTo(ReusePublicationResult.STAGED_PENDING);
            assertThat(index.evict(original.record())).isFalse();
            assertThat(index.activateWinningPublication(replacement, recordAuthoritativeCompletion(second)))
                    .isEqualTo(ReusePublicationResult.ACTIVATED_WINNER);
            replaced.countDown();
            assertThat(delayed.get(20, TimeUnit.SECONDS)).isFalse();
            assertThat(index.lookup(TENANT, reuseKey)).contains(replacement.record());
        } finally {
            replaced.countDown();
            reader.shutdownNow();
        }
    }

    @Test
    void staleGenerationCannotStageAndStalePendingCleanupPreservesArtifact() {
        AssignmentGrant grant = grant(802);
        ReusableArtifactPublication publication = publication(grant);
        ReusableArtifactRecord staleRecord = new ReusableArtifactRecord(
                TENANT,
                key("stale-generation"),
                publication.record().artifactPin(),
                grant.executableTaskId(),
                grant.attempt().id(),
                grant.attempt().ownershipGeneration().next(),
                NOW);

        assertThat(index.stageWinningPublication(new ReusableArtifactPublication(staleRecord)))
                .isEqualTo(ReusePublicationResult.STALE_OWNER_REJECTED);
        assertThat(index.stageWinningPublication(publication))
                .isEqualTo(ReusePublicationResult.STAGED_PENDING);
        assertThat(index.purgePendingBefore(NOW.plusSeconds(1))).isOne();
        assertThat(index.lookup(TENANT, reuseKey)).isEmpty();
        assertThat(dsl.fetchExists(
                DSL.selectOne().from("artifacts.artifact").where(DSL.field("id").eq(ARTIFACT_ID.value()))))
                .isTrue();
    }

    @Test
    void concurrentFirstPublicationIsOneRowAndTwoTypedNormalResults() throws Exception {
        AssignmentGrant grant = grant(803);
        ReusableArtifactPublication publication = publication(grant);
        JooqArtifactReuseIndex firstProcess = new JooqArtifactReuseIndex(
                DSL.using(dataSource, SQLDialect.POSTGRES));
        JooqArtifactReuseIndex secondProcess = new JooqArtifactReuseIndex(
                DSL.using(dataSource, SQLDialect.POSTGRES));
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<StageCall> first = executor.submit(
                    () -> stageTogether(firstProcess, publication, start));
            Future<StageCall> second = executor.submit(
                    () -> stageTogether(secondProcess, publication, start));

            List<StageCall> calls = List.of(
                    first.get(20, TimeUnit.SECONDS),
                    second.get(20, TimeUnit.SECONDS));

            assertThat(calls)
                    .as("raw unique violations and all other exceptions")
                    .filteredOn(call -> call.failure() != null)
                    .isEmpty();
            assertThat(calls).extracting(StageCall::result)
                    .containsExactlyInAnyOrder(
                            ReusePublicationResult.STAGED_PENDING,
                            ReusePublicationResult.PENDING_IDEMPOTENT);
            assertThat(dsl.fetchOne(
                    """
                    select count(*) from worker_fabric.wf_artifact_reuse_index
                     where tenant_id = ? and reuse_key_version = ? and reuse_key_digest = ?
                    """,
                    TENANT, reuseKey.version(), reuseKey.stableDigest()).get(0, Long.class))
                    .isOne();
            assertThat(index.activateWinningPublication(publication, recordAuthoritativeCompletion(grant)))
                    .isEqualTo(ReusePublicationResult.ACTIVATED_WINNER);
        } finally {
            executor.shutdownNow();
        }
    }

    private static StageCall stageTogether(
            JooqArtifactReuseIndex process,
            ReusableArtifactPublication publication,
            CyclicBarrier start) {
        try {
            start.await(10, TimeUnit.SECONDS);
            return new StageCall(process.stageWinningPublication(publication), null);
        } catch (Throwable failure) {
            return new StageCall(null, failure);
        }
    }

    private static AssignmentGrant grant(long identity) {
        TaskCTestFixture.RuntimeFixture runtime = TaskCTestFixture.runtime("reuse-" + identity);
        TaskCTestFixture.CandidateFixture candidate = TaskCTestFixture.candidate(identity);
        RequestWork request = runtime.requestWork();
        JooqWorkerFabricRegistrationBoundary registrations =
                new JooqWorkerFabricRegistrationBoundary(dsl);
        registrations.registerHost(new WorkerFabricRegistrationBoundary.HostRegistration(
                request.physicalHostId(),
                request.physicalHostIncarnationId(),
                request.hostResourceSnapshot(),
                SafetyHeadroom.none(),
                NOW.minusSeconds(1),
                NOW.plusSeconds(3600)));
        registrations.registerRuntime(new WorkerFabricRegistrationBoundary.RuntimeRegistration(
                request.workerRuntimeId(),
                request.workerRuntimeIncarnationId(),
                request.physicalHostId(),
                request.physicalHostIncarnationId(),
                NOW.minusSeconds(1),
                NOW.plusSeconds(3600)));
        JooqAtomicAssignmentGrantBoundary grants = new JooqAtomicAssignmentGrantBoundary(
                dsl, FIXED_CLOCK, LeaseRenewalContract.NATIVE_PULL_V1);
        RequestWorkResult result = new CentralWorkMatcher(grants).match(
                request, runtime.context(), List.of(candidate.candidate()));
        return (AssignmentGrant) ((RequestWorkResult.Granted) result).grant();
    }

    private ReusableArtifactPublication publication(AssignmentGrant grant) {
        return new ReusableArtifactPublication(new ReusableArtifactRecord(
                TENANT,
                reuseKey,
                new ArtifactPin(ARTIFACT_ID, ARTIFACT_DIGEST),
                grant.executableTaskId(),
                grant.attempt().id(),
                grant.attempt().ownershipGeneration(),
                NOW));
    }

    private static CompletionEvidence recordAuthoritativeCompletion(AssignmentGrant grant) {
        CompletionEventId eventId = new CompletionEventId(
                "completion-" + grant.attempt().id().value());
        dsl.execute(
                """
                insert into worker_fabric.wf_completion_event (
                    completion_event_id, task_id, attempt_id, generation,
                    artifact_id, completed_at)
                values (?, ?, ?, ?, ?, cast(? as timestamptz))
                """,
                eventId.value(),
                grant.executableTaskId().sha256Hex(),
                grant.attempt().id().value(),
                grant.attempt().ownershipGeneration().value(),
                ARTIFACT_ID.value(),
                OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
        dsl.execute(
                "update worker_fabric.wf_execution_attempt set state = 'SUCCEEDED' where attempt_id = ?",
                grant.attempt().id().value());
        return new CompletionEvidence(
                eventId,
                NativeWorkerBackendExecutionHandle.forLease(
                        grant.attempt().id(),
                        grant.attempt().ownershipGeneration(),
                        grant.lease().id()),
                grant.executableTaskId(),
                ObservedExecutionState.SUCCEEDED,
                new ExpectedOutputValidation(
                        "reuse-index-postgres", ExpectedOutputValidation.Status.VALID));
    }

    private static ExecutionReuseKey key(String semantic) {
        String canonical = "roadmap22.execution-reuse-key.v1" + semantic;
        return new ExecutionReuseKey(
                ExecutionReuseKey.VERSION, canonical, sha256(canonical));
    }

    private static ContentDigest digest(String value) {
        return ContentDigest.sha256(sha256(value));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private record StageCall(ReusePublicationResult result, Throwable failure) {}
}
