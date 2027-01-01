package com.example.platform.persistence.binding;

import static com.example.platform.execution.binding.BoundPlanFixture.inputsForBoundPlan;
import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import com.example.platform.shared.test.TestDatabaseSchema;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.platform.execution.binding.BoundGraphDigestMismatchException;
import com.example.platform.execution.binding.BoundGraphInputs;
import com.example.platform.execution.binding.BoundGraphReference;
import com.example.platform.execution.binding.PhysicalExecutionPlanCanonicalCodec;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P2-5a2c: real-PostgreSQL proof for the {@code render_binding_inputs} migration and the jOOQ
 * bound-graph input store adapter — migration application, save/load round-trip, immutable-per-job,
 * and fail-closed digest verification. The plan/candidate fixture mirrors the bounded V1 codec
 * fixture in media-execution-plan-module.
 */
class JooqBoundGraphInputStoreIT {

    private static TestDatabaseSchema database;


    private static DSLContext dsl;
    private static JooqBoundGraphInputStore store;

    @org.junit.jupiter.api.AfterAll
    static void closeDatabase() throws Exception {
        if (database!=null) database.close();
    }

    @BeforeAll
    static void setup() throws Exception {
        database=TestDatabaseSchema.open(TestDatabaseConnectionProvider.fromControlledLaunch());
        database.migrateApplication();
        dsl = database.dsl();
        store = new JooqBoundGraphInputStore(dsl);
    }



    @Test
    void migrationCreatesRenderBindingInputsWithUniqueJobKeyAndPlanBytes() {
        assertTrue(columnExists("render_binding_inputs", "plan_json"));
        assertTrue(columnExists("render_binding_inputs", "candidates_json"));
        assertTrue(columnExists("render_binding_inputs", "declarations_json"));
        assertTrue(indexExists("uq_render_binding_inputs_job"));

        BoundGraphInputs inputs = inputsForBoundPlan("job-migration");
        store.save(inputs, "tenant-a", "job-migration");
        assertThrows(org.jooq.exception.DataAccessException.class, () -> dsl.execute(
                "insert into render.render_binding_inputs"
                        + "(tenant_id,render_job_id,plan_ref,plan_digest,expected_etg_digest,plan_json,candidates_json,declarations_json)"
                        + " values ('tenant-a','job-migration','ref','"
                        + "a".repeat(64) + "','" + "b".repeat(64) + "','\\x00','\\x00','\\x00')"));
    }

    @Test
    void saveThenLoadRoundTripsCanonicalInputs() {
        BoundGraphInputs inputs = inputsForBoundPlan("job-roundtrip");
        BoundGraphReference reference = store.save(inputs, "tenant-a", "job-roundtrip");

        assertEquals("render-binding-inputs/tenant-a/job-roundtrip", reference.planRef());
        assertEquals(PhysicalExecutionPlanCanonicalCodec.digestHex(inputs.physicalPlan()),
                reference.planDigest());

        BoundGraphInputs loaded = store.load(reference);
        assertEquals(inputs.physicalPlan().planId(), loaded.physicalPlan().planId());
        assertEquals(PhysicalExecutionPlanCanonicalCodec.digestHex(inputs.physicalPlan()),
                PhysicalExecutionPlanCanonicalCodec.digestHex(loaded.physicalPlan()));
        assertEquals(inputs.candidates(), loaded.candidates());
        assertEquals(inputs.transitionDeclarations(), loaded.transitionDeclarations());
        assertEquals(inputs.expectedExecutableTaskGraphDigest(),
                loaded.expectedExecutableTaskGraphDigest());
    }

    @Test
    void saveRejectsRebindingButAllowsExactReplayPerTenantAndJob() {
        BoundGraphInputs first = inputsForBoundPlan("job-upsert");
        BoundGraphReference reference = store.save(first, "tenant-a", "job-upsert");
        assertEquals(reference, store.save(first, "tenant-a", "job-upsert"));
        BoundGraphInputs second = inputsForBoundPlan("job-upsert-v2");
        assertThrows(IllegalStateException.class, () -> store.save(second, "tenant-a", "job-upsert"));

        assertEquals(1, dsl.fetchCount(DSL.table("render.render_binding_inputs"),
                DSL.field("tenant_id").eq("tenant-a").and(DSL.field("render_job_id").eq("job-upsert"))));
        assertEquals(first.physicalPlan().planId(), store.load(reference).physicalPlan().planId());
    }

    @Test
    void loadFailsClosedWhenStoredPlanBytesDoNotMatchTheReferenceDigest() {
        BoundGraphInputs inputs = inputsForBoundPlan("job-tamper");
        BoundGraphReference reference = store.save(inputs, "tenant-a", "job-tamper");

        // Replace the persisted plan bytes with a different valid plan: the reference digest no
        // longer matches the re-decoded plan, so load must fail closed.
        byte[] differentPlan = PhysicalExecutionPlanCanonicalCodec.encode(
                inputsForBoundPlan("job-tamper-other").physicalPlan());
        dsl.execute("update render.render_binding_inputs set plan_json = ? "
                + "where tenant_id='tenant-a' and render_job_id='job-tamper'", differentPlan);

        assertThrows(BoundGraphDigestMismatchException.class, () -> store.load(reference));
    }

    @Test
    void loadRejectsUnknownReference() {
        BoundGraphReference reference = new BoundGraphReference(
                "tenant-a", "job-missing", "render-binding-inputs/tenant-a/job-missing",
                "a".repeat(64), "b".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> store.load(reference));
    }

    private boolean columnExists(String table, String column) {
        return dsl.fetchCount(DSL.table("information_schema.columns"),
                DSL.field("table_schema").eq("render").and(DSL.field("table_name").eq(table)).and(DSL.field("column_name").eq(column))) > 0;
    }

    private boolean indexExists(String indexName) {
        return dsl.fetchCount(DSL.table("pg_indexes"), DSL.field("schemaname").eq("render").and(DSL.field("indexname").eq(indexName))) > 0;
    }
}
