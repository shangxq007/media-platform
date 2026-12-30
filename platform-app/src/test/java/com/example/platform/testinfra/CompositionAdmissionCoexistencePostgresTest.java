package com.example.platform.testinfra;

import com.example.platform.composition.app.*;
import com.example.platform.composition.domain.CompositionModels.*;
import com.example.platform.execution.admission.PlatformExecutionAdmissionPort.AdmissionDecision;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.example.platform.execution.admission.ProviderBoundExecutionPlan;
import com.example.platform.execution.admission.PlatformExecutionState;
import com.example.platform.shared.web.TenantContext;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

/** Existing Composition consumer and Artifact capabilities share one Execution owner schema. */
class CompositionAdmissionCoexistencePostgresTest {
    @AfterEach void clear() { TenantContext.clear(); }
    JdbcCompositionAdmissionRepository repository(PlatformCapabilityExecutionPostgresTest.World w) {
        return new JdbcCompositionAdmissionRepository(new JdbcTemplate(
                new SingleConnectionDataSource(w.fixture.schema.connection(), true)), JsonMapper.builder().build());
    }
    ProviderBoundExecutionPlan plan(String key) {
        return new ProviderBoundExecutionPlan(
                new ProviderBoundExecutionPlan.PublishedRevision("composition", "composition-a", "1.0", 3),
                new ProviderBoundExecutionPlan.Scope("tenant-a", "workspace-a", "user-a"),
                List.of(new ProviderBoundExecutionPlan.CapabilityProviderBinding("image", "media.cover-image", "1.0",
                        new ProviderBoundExecutionPlan.ProviderIdentity("catalog-reference"), "1.0", "Artifact", "1.0", "Artifact", "1.0")),
                List.of(new ProviderBoundExecutionPlan.TypedReference("source", "Artifact", "1.0", "source-a")),
                List.of(), List.of(new ProviderBoundExecutionPlan.TypedOutputContract("image", "Artifact", "1.0", "IMAGE")),
                ProviderBoundExecutionPlan.ExecutionMode.ASYNCHRONOUS,
                new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("quota", Map.of(), BigDecimal.ONE),
                new ProviderBoundExecutionPlan.PlanFingerprint("d".repeat(64)),
                new ProviderBoundExecutionPlan.IdempotencyIdentity(key, "e".repeat(64)),
                new ProviderBoundExecutionPlan.PolicyReferences("cancel", "retry"));
    }
    private static final BigDecimal PRICE = new BigDecimal("0.25");

    private CompositionAdmissionService service(JdbcCompositionAdmissionRepository repo, String actor,
                                                BigDecimal remaining, CompositionQuotaChargePort charge) {
        var scope = mock(CompositionAccess.class);
        when(scope.resolve("workspace-a")).thenReturn(new CompositionAccess.Scope("tenant-a", "workspace-a", actor));
        var metadata = new CostEstimate(BigDecimal.ONE, "quota", PRICE);
        var reliability = new Reliability(true, true, 1);
        var artifact = new ContractRef("Artifact", "1");
        var modes = Set.of(ExecutionMode.ASYNCHRONOUS);
        var workflow = new TemplateWorkflow("composition-a", "1.0", "Image",
                List.of(new WorkflowStep("step", "media.thumbnail", "1", Map.of(), Set.of(), Set.of())),
                List.of(), List.of(), Set.of("media.thumbnail"), modes, Set.of(),
                List.of(new WorkflowOutput("image", "Artifact", "step", "output")),
                new WorkflowEntry("source", artifact, "step", "input"),
                metadata, reliability, Lifecycle.PUBLISHED, "tenant-a", "workspace-a", 3);
        var capabilities = mock(CompositionProviderBoundCapabilityAuthority.class);
        when(capabilities.resolve("media.thumbnail", "1")).thenReturn(Optional.of(new CapabilityAvailability(
                "media.thumbnail", "1", artifact, artifact, Set.of(), Set.of(), modes,
                Availability.AVAILABLE, "ok", metadata, reliability, Set.of(), Set.of())));
        when(capabilities.resolveProviderBound("media.thumbnail", "1")).thenReturn(Optional.of(
                new CompositionProviderBoundCapabilityAuthority.ProviderBoundCapability(
                        "media.thumbnail", "1", "test", "1", "Artifact", "1", "Artifact", "1")));
        return new CompositionAdmissionService(repo, charge, mock(CompositionResultRepository.class), scope,
                (t,w,id,v) -> Optional.of(new CompositionPublishedRevisionAuthority.PublishedRevision(workflow, "d".repeat(64))),
                capabilities, (wf,t,w) -> new CompositionResourceResolver.ResourceResolution(Set.of()),
                (wf,t,w,a) -> new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("quota", Map.of(), PRICE, remaining));
    }

    private CompositionAdmissionRequest request(String key, String retry) {
        return new CompositionAdmissionRequest("workspace-a", "composition-a", "1.0", key,
                "caller-hash", "cancel", retry, Map.of());
    }

    private Optional<AdmissionDecision> compete(PlatformCapabilityExecutionPostgresTest.World w,
            String key, String actor, String retry, CyclicBarrier missing, CompositionQuotaChargePort charge) throws Exception {
        var provider = com.example.platform.shared.test.TestDatabaseConnectionProvider.fromControlledLaunch();
        try (var c = provider.openConnectionForSchema(w.fixture.schema.name())) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(c, true));
            jdbc.execute("set lock_timeout='5s'");
            c.setAutoCommit(false);
            var repo = new JdbcCompositionAdmissionRepository(jdbc, JsonMapper.builder().build()) {
                @Override public Optional<AdmissionRecord> find(String tenant, String workspace, String key) {
                    var result = super.find(tenant, workspace, key);
                    if (result.isEmpty()) {
                        try { missing.await(10, TimeUnit.SECONDS); }
                        catch (Exception failure) { throw new AssertionError(failure); }
                    }
                    return result;
                }
            };
            try {
                var receipt = service(repo, actor, PRICE, charge).admit(request(key, retry));
                c.commit();
                return Optional.of(receipt);
            } catch (CompositionAdmissionService.AdmissionConflict conflict) {
                c.rollback();
                return Optional.empty();
            } catch (RuntimeException | Error failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    @Test void concurrentFirstUseRechecksTheWinnerBeforeReturningOrCharging() throws Exception {
        try (var w = new PlatformCapabilityExecutionPostgresTest.World(); var pool = Executors.newFixedThreadPool(2)) {
            for (String variant : List.of("same", "actor", "intent")) {
                var missing = new CyclicBarrier(2);
                var charges = new AtomicInteger();
                CompositionQuotaChargePort charge = (plan,id) -> {
                    assertEquals(0, PRICE.compareTo(plan.entitlementQuota().quotaUnits()));
                    charges.incrementAndGet();
                };
                var first = pool.submit(() -> compete(w, variant, "user-a", "retry", missing, charge));
                var second = pool.submit(() -> compete(w, variant, variant.equals("actor") ? "user-b" : "user-a",
                        variant.equals("intent") ? "other" : "retry", missing, charge));
                var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
                var admitted = results.stream().flatMap(Optional::stream).toList();
                assertEquals(variant.equals("same") ? 2 : 1, admitted.size());
                assertEquals(1, admitted.stream().filter(AdmissionDecision::newlyAdmitted).count());
                assertEquals(1, charges.get());
                var stored = w.tx(() -> repository(w).find("tenant-a", "workspace-a", variant).orElseThrow());
                assertTrue(stored.quotaCharged());
                assertEquals(0, PRICE.compareTo(stored.quotaChargedUnits()));
                for (var receipt : admitted) {
                    assertEquals(stored.executionId(), receipt.executionId());
                    assertEquals(stored.plan(), receipt.plan());
                }
            }
            assertEquals(3, w.count("execution.platform_execution_admission"));
            assertEquals(0, w.count("infrastructure.outbox_events"));
        }
    }

    @Test void lastUnitAllowsOnlyExactChargedReplayAndFailedChargingRollsBack() throws Exception {
        try (var w = new PlatformCapabilityExecutionPostgresTest.World()) {
            var request = request("last", "retry");
            var failed = service(repository(w), "user-a", PRICE, (p,id) -> { throw new IllegalStateException("refused"); });
            assertEquals("refused", assertThrows(IllegalStateException.class, () -> w.tx(() -> failed.admit(request))).getMessage());
            assertEquals(0, w.count("execution.platform_execution_admission"));
            var charges = new AtomicInteger();
            var admitted = service(repository(w), "user-a", PRICE, (p,id) -> charges.incrementAndGet());
            var paid = w.tx(() -> admitted.admit(request));
            var fresh = service(repository(w), "user-a", BigDecimal.ZERO, (p,id) -> fail("replay must not charge"));
            var replay = w.tx(() -> fresh.admit(request));
            assertEquals(paid.plan(), replay.plan());
            assertFalse(replay.newlyAdmitted());
            assertTrue(replay.quotaCharged());
            assertThrows(CompositionAdmissionService.AdmissionConflict.class,
                    () -> w.tx(() -> fresh.admit(request("last", "different"))));
            assertThrows(IllegalArgumentException.class, () -> w.tx(() -> fresh.admit(request("new", "retry"))));
            assertEquals(1, w.count("execution.platform_execution_admission"));
            assertEquals(1, charges.get());
        }
    }

    @Test void compositionRoundTripAndTransitionsUseCanonicalSourceColumns() throws Exception {
        try (var w = new PlatformCapabilityExecutionPostgresTest.World()) {
            var repo = repository(w); var plan = plan("composition-replay");
            var accepted = w.tx(() -> repo.admit(plan));
            assertEquals(plan, accepted.plan()); assertEquals("composition-a", accepted.compositionId());
            assertEquals(3, accepted.compositionRevision()); assertEquals("ADMITTED", accepted.state());
            assertEquals(accepted, w.tx(() -> repository(w).admit(plan)));
            assertTrue(w.tx(() -> repo.transition(accepted.executionId(), 0, "ADMITTED", "RUNNING")));
            assertFalse(w.tx(() -> repo.transition(accepted.executionId(), 1, "RUNNING", "COMPLETED")));
            assertTrue(w.tx(() -> repo.transition(accepted.executionId(), 0, "RUNNING", "COMPLETED")));
            assertTrue(w.tx(() -> repo.claimQuotaCharge(accepted.executionId())));
            assertFalse(w.tx(() -> repo.claimQuotaCharge(accepted.executionId())));
            w.tx(() -> { repo.markQuotaCharged(accepted.executionId(), PRICE); return null; });
            assertFalse(repo.findByExecutionId(accepted.executionId()).orElseThrow().quotaCharged());
            w.tx(() -> { repo.markQuotaCharged(accepted.executionId(), BigDecimal.ONE); return null; });
            assertEquals(0, repo.findByExecutionId(accepted.executionId()).orElseThrow().quotaChargedUnits().compareTo(BigDecimal.ONE));
            w.tx(() -> { repo.deleteUncharged(accepted.executionId()); return null; });
            assertTrue(repo.findByExecutionId(accepted.executionId()).isPresent());
            assertEquals(1, w.count("execution.platform_execution_admission"));
            assertEquals(0, w.count("execution.platform_execution_result")); assertEquals(0, w.count("infrastructure.outbox_events"));
        }
    }
    @Test void compositionAdapterCannotReadMutateChargeOrDeleteArtifactExecution() throws Exception {
        try (var w = new PlatformCapabilityExecutionPostgresTest.World()) {
            var capability = new PlatformCapabilityExecutionPostgresTest().plan("other-owner", "source-a", "0.25", "media.thumbnail");
            var owner = w.owner(w.db); var accepted = w.tx(() -> owner.admit(capability)); var repo = repository(w);
            String internalKey = w.db.fetchOne("select idempotency_key from execution.platform_execution_admission where execution_id=?", accepted.executionId()).get(0, String.class);
            assertTrue(repo.findByExecutionId(accepted.executionId()).isEmpty());
            assertTrue(w.tx(() -> repo.find("tenant-a", "workspace-a", internalKey)).isEmpty());
            assertFalse(w.tx(() -> repo.transition(accepted.executionId(), 1, "ADMITTED", "RUNNING")));
            assertFalse(w.tx(() -> repo.claimQuotaCharge(accepted.executionId())));
            w.tx(() -> { repo.markQuotaCharged(accepted.executionId(), BigDecimal.ONE); repo.deleteUncharged(accepted.executionId()); return null; });
            assertEquals(accepted.handle(), owner.find("tenant-a", "project-a", accepted.executionId()).orElseThrow().handle());
            var stored = w.db.fetchOne("select state,quota_charged,quota_claimed from execution.platform_execution_admission where execution_id=?", accepted.executionId());
            assertEquals("ADMITTED", stored.get(0)); assertEquals(false, stored.get(1)); assertEquals(false, stored.get(2));
            assertEquals(1, w.count("execution.platform_execution_admission")); assertEquals(1, w.count("infrastructure.outbox_events"));
            assertEquals(0, w.count("artifacts.artifact")); assertEquals(0, w.count("entitlement.quota_usage_operation"));
        }
    }
    @Test void compositionResultsRoundTripWithExactReplayAndRejectConflictingCompletion() throws Exception {
        try (var w = new PlatformCapabilityExecutionPostgresTest.World()) {
            var plan = plan("composition-result"); var accepted = w.tx(() -> repository(w).admit(plan));
            var results = new com.example.platform.composition.app.JdbcCompositionResultRepository(new JdbcTemplate(
                    new SingleConnectionDataSource(w.fixture.schema.connection(), true)));
            var output = new com.example.platform.composition.app.CompositionResultRepository.MaterializedResult(
                    accepted.executionId(), "composition-attempt", "composition-object", "a".repeat(64), 3, "composition-image");
            w.tx(() -> { results.recordMaterialized("tenant-a", "composition-result", "composition-result", output, 0); return null; });
            assertEquals(output, results.findMaterialized("tenant-a", "composition-result", "composition-result").orElseThrow());
            var completion = results.find(accepted.executionId(), "composition-attempt").orElseThrow();
            assertEquals(completion, results.findByIdempotency("tenant-a", "composition-result", plan.idempotency().requestHash()).orElseThrow());
            assertTrue(results.findByIdempotency("tenant-a", "composition-result", "wrong-hash").isEmpty());
            assertTrue(results.findByIdempotency("other-tenant", "composition-result", plan.idempotency().requestHash()).isEmpty());
            assertEquals(completion, w.tx(() -> results.record(completion, 0)));
            assertThrows(IllegalArgumentException.class, () -> w.tx(() -> results.record(completion, 1)));
            var conflict = new com.example.platform.execution.result.PlatformCompletionReference(accepted.executionId(),
                    "composition-attempt", completion.resultId(), "wrong-receipt", completion.artifactCommitId(), completion.status());
            assertThrows(IllegalArgumentException.class, () -> w.tx(() -> results.record(conflict, 0)));
            assertEquals(completion, results.find(accepted.executionId(), "composition-attempt").orElseThrow());
            assertEquals(1,w.count("execution.platform_execution_result")); assertEquals(0,w.count("artifacts.artifact"));
            assertEquals(0,w.count("entitlement.quota_usage_operation"));
        }
    }
    @Test void compositionResultAdapterCannotReadOrOverwriteARealCapabilityOwnersCommittedResult() throws Exception {
        try (var w = new PlatformCapabilityExecutionPostgresTest.World()) {
            var fixture = new PlatformCapabilityTerminalRacePostgresTest(); var f = fixture.ready(w); var calls = new java.util.concurrent.atomic.AtomicInteger();
            w.tx(() -> { try { return w.owner(w.db).publish("tenant-a","project-a",f.plan().executionId(),1,
                    f.task(),f.execution(),() -> fixture.nativeCallbackFixture(w.db,f,calls)); }
                    catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); } });
            assertEquals(1,calls.get());
            var before = w.db.fetchOne("select * from execution.platform_execution_result where execution_id=?", f.plan().executionId()).intoMap();
            var results = new com.example.platform.composition.app.JdbcCompositionResultRepository(new JdbcTemplate(
                    new SingleConnectionDataSource(w.fixture.schema.connection(), true)));
            String key = f.plan().scopedIdempotencyKey();
            assertTrue(results.find(f.plan().executionId(),"race-attempt").isEmpty());
            assertTrue(results.findByIdempotency("tenant-a",key,f.plan().requestHash()).isEmpty());
            assertTrue(results.findMaterialized("tenant-a",key,f.plan().requestHash()).isEmpty());
            var completion = new com.example.platform.execution.result.PlatformCompletionReference(f.plan().executionId(),
                    "race-attempt","foreign-result","foreign-receipt","foreign-artifact",
                    com.example.platform.execution.result.PlatformCompletionReference.Status.COMPLETED);
            assertThrows(IllegalArgumentException.class, () -> w.tx(() -> results.record(completion,1)));
            var output = new com.example.platform.composition.app.CompositionResultRepository.MaterializedResult(
                    f.plan().executionId(),"race-attempt","foreign-object","f".repeat(64),99,"foreign-artifact");
            assertThrows(IllegalArgumentException.class, () -> w.tx(() -> {results.recordMaterialized("tenant-a",key,f.plan().requestHash(),output,1);return null;}));
            assertEquals(before,w.db.fetchOne("select * from execution.platform_execution_result where execution_id=?",f.plan().executionId()).intoMap());
            assertEquals(1,w.count("execution.platform_execution_result")); assertEquals(1,w.count("artifacts.artifact")); assertEquals(1,w.count("entitlement.quota_usage_operation"));
            assertEquals(PlatformExecutionState.COMPLETED,w.owner(w.db).find("tenant-a","project-a",f.plan().executionId()).orElseThrow().state());
        }
    }

}
