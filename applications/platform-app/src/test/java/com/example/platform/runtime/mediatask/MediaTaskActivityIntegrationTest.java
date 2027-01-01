package com.example.platform.runtime.mediatask;

import com.example.platform.execution.planning.DecodePlanFixture;

import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import com.example.platform.shared.test.TestDatabaseSchema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.execution.binding.BoundGraphDigestMismatchException;
import com.example.platform.execution.binding.BoundGraphInputs;
import com.example.platform.execution.binding.BoundGraphReference;
import com.example.platform.execution.binding.ProviderBindingEntryService;
import com.example.platform.execution.compatibility.ProviderCandidate;
import com.example.platform.execution.compatibility.ProviderStaticCompatibility;
import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.domain.provider.ProviderCapabilityProfile;
import com.example.platform.execution.domain.provider.ProviderCapabilityProfileVersion;
import com.example.platform.execution.domain.provider.ProviderCapabilityProfileVersionOrDigest;
import com.example.platform.execution.domain.provider.ProviderDescriptor;
import com.example.platform.execution.domain.provider.ProviderExecutionContract;
import com.example.platform.execution.domain.provider.ProviderExecutionContractSchemaVersion;
import com.example.platform.execution.domain.provider.ProviderExecutionContractVersion;
import com.example.platform.execution.domain.provider.ProviderId;
import com.example.platform.execution.domain.provider.ProviderImplementationId;
import com.example.platform.execution.domain.provider.ProviderVersion;
import com.example.platform.execution.planning.PhysicalExecutionPlan;
import com.example.platform.persistence.binding.JooqBoundGraphInputStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;

import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.workerfabric.domain.AtomicAssignmentGrantBoundary;
import com.example.platform.workerfabric.reuse.RuntimeClosedLoopOrchestrator;
import java.time.Clock;

/**
 * P2-5b-1-R2 integration: bound-graph canonical persistence (single V1 baseline on real PostgreSQL)
 * followed by the preparation half of the media task activity.
 *
 * <p>Chain exercised: P2-3 binding → {@code JooqBoundGraphInputStore.save} → {@code load} →
 * {@code BoundGraphRederivation.rederive} → digest verification. No Temporal and no whole-graph
 * execution (P2-5b-2).
 */
class MediaTaskActivityIntegrationTest {

    private static TestDatabaseSchema database;

    private static final String TENANT = "tenant-a";
    private static final String JOB = "job-approved";

    private static JooqBoundGraphInputStore store;
    private static MediaTaskActivity activity;

    @org.junit.jupiter.api.AfterAll
    static void closeDatabase() throws Exception {
        if (database!=null) database.close();
    }

    @BeforeAll
    static void setup() throws Exception {
        database=TestDatabaseSchema.open(TestDatabaseConnectionProvider.fromControlledLaunch());
        database.migrateApplication();
        DSLContext dsl = database.dsl();
        store = new JooqBoundGraphInputStore(dsl);
        // Preparation-only test: the execution collaborators stay unused doubles.
        activity = new MediaTaskActivity(
                store,
                mock(AtomicAssignmentGrantBoundary.class),
                mock(RuntimeClosedLoopOrchestrator.class),
                new MediaTaskPublicationSettings(
                        "project-1", "provider-1", "local",
                        ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, Clock.systemUTC()));
    }



    @Test
    void savedBoundGraphSurvivesLoadRederivationAndPreparation() {
        PhysicalExecutionPlan plan = plan("p2-5b-integration");
        ProviderCandidate candidate = candidate("provider-a");
        var bound = new ProviderBindingEntryService()
                .bind(plan, List.of(candidate), List.of())
                .executableTaskGraph();
        BoundGraphInputs inputs = new BoundGraphInputs(
                plan, List.of(candidate), List.of(), bound.digest());

        BoundGraphReference reference = store.save(inputs, TENANT, JOB);
        PreparedTask prepared = activity.prepareTask(reference, TENANT);

        assertEquals(bound.digest(), prepared.executableTaskGraphDigest());
        assertEquals(bound.digest(), prepared.executableTaskGraph().digest());
        assertEquals(1, prepared.executableTaskGraph().tasks().size());
        assertEquals(bound.digest(),
                prepared.boundGraphInputs().expectedExecutableTaskGraphDigest());
        assertEquals("render-binding-inputs/" + TENANT + "/" + JOB, reference.planRef());
    }

    @Test
    void tamperedReferenceDigestFailsClosedAtPreparation() {
        PhysicalExecutionPlan plan = plan("p2-5b-tampered");
        ProviderCandidate candidate = candidate("provider-a");
        var bound = new ProviderBindingEntryService()
                .bind(plan, List.of(candidate), List.of())
                .executableTaskGraph();
        BoundGraphReference reference = store.save(
                new BoundGraphInputs(plan, List.of(candidate), List.of(), bound.digest()),
                TENANT, "job-tampered");

        BoundGraphReference tampered = new BoundGraphReference(
                reference.tenantId(), reference.renderJobId(), reference.planRef(),
                reference.planDigest(), "0".repeat(64));

        assertThrows(BoundGraphDigestMismatchException.class,
                () -> activity.prepareTask(tampered, TENANT));
    }

    @Test
    void unknownJobFailsClosedAtPreparation() {
        BoundGraphReference missing = new BoundGraphReference(
                TENANT, "job-absent", "render-binding-inputs/" + TENANT + "/job-absent",
                "a".repeat(64), "b".repeat(64));
        assertThrows(IllegalArgumentException.class,
                () -> activity.prepareTask(missing, TENANT));
    }

    // ---------- fixture (codec-encodable and bindable) ----------

    private static PhysicalExecutionPlan plan(String planId) {
        return DecodePlanFixture.timed("a", planId, "fingerprint-" + planId, "declared-digest", false);
    }

    private static ProviderCandidate candidate(String provider) {
        ProviderId providerId = ProviderId.of(provider);
        ProviderImplementationId implementationId = ProviderImplementationId.of(provider + ".native");
        ProviderVersion version = ProviderVersion.of("1.0.0");
        ProviderExecutionContractVersion contractVersion = ProviderExecutionContractVersion.of(1, 0);
        ProviderCapabilityProfileVersionOrDigest profileReference =
                ProviderCapabilityProfileVersionOrDigest.version(ProviderCapabilityProfileVersion.of(1, 0));
        ProviderBindingPin binding = new ProviderBindingPin(
                providerId, implementationId, version, contractVersion, profileReference, List.of());
        return new ProviderCandidate(
                binding,
                new ProviderDescriptor(providerId, implementationId, version, contractVersion, profileReference),
                new ProviderExecutionContract(
                        ProviderExecutionContractSchemaVersion.of(1), contractVersion, List.of()),
                new ProviderCapabilityProfile(profileReference, List.of()),
                new ProviderStaticCompatibility(
                        ProviderStaticCompatibility.Knowledge.DECLARED,
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        ProviderStaticCompatibility.LoweringSupport.SUPPORTED));
    }
}
