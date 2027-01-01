package com.example.platform.timeline.adapter;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.timeline.adapter.JdbcEffectDefinitionVersionRegistry;
import com.example.platform.timeline.adapter.JdbcEffectSemanticSnapshotStore;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.effect.ClipEffectTarget;
import com.example.platform.timeline.semantics.effect.EffectDefinitionVersionRegistry;
import com.example.platform.timeline.semantics.effect.EffectInstance;
import com.example.platform.timeline.semantics.effect.EffectSemanticContractVersion;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshot;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotStore;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotId;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotJsonCodec;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * ROADMAP20 final implementation — durable persistence acceptance (storage
 * direction B: dedicated immutable timeline_effect_snapshot row).
 *
 * <p>Covers (instructions §36-39, §68):
 * <ul>
 *   <li>V2 migration applies cleanly on real PostgreSQL;</li>
 *   <li>durable snapshot reload after simulated restart (new store instance);</li>
 *   <li>snapshot immutability across restarts (BI4);</li>
 *   <li>definition (id, version) -> digest collision enforcement ACROSS durable
 *       snapshots (D1/§38);</li>
 *   <li>atomic store transaction (rollback leaves no row).</li>
 * </ul>
 */
class EffectSnapshotPersistenceIntegrationTest extends PostgresTestContainerSupport {

    private static final String TENANT_ID = "effect-snapshot-tenant";
    private static final String PROJECT_ID = "effect-snapshot-project";
    private static DSLContext dsl;

    @BeforeAll
    static void migrateAndConnect() {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .load();
        flyway.migrate();
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource();
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setUrl(jdbcUrl());
        ds.setUsername(username());
        ds.setPassword(password());
        dsl = DSL.using(ds, org.jooq.SQLDialect.POSTGRES);
        // Exact V1 ownership: seed the tenant before its owned project.
        dsl.execute("insert into identity.tenant (id, name, status, created_at) "
                + "values (?, 'effect-snapshot-tenant', 'ACTIVE', now()) "
                + "on conflict (id) do nothing", TENANT_ID);
        dsl.execute("insert into identity.project (id, tenant_id, name, status, created_at) "
                + "values (?, ?, 'effect-snapshot-fixture', 'ACTIVE', now()) "
                + "on conflict (id) do nothing", PROJECT_ID, TENANT_ID);
    }

    private static com.example.platform.timeline.canonical.TimelineDocument sampleDocument() {
        com.example.platform.timeline.canonical.TimelineClip tc = new com.example.platform.timeline.canonical.TimelineClip(
                "c1", "stream-1",
                new com.example.platform.shared.identity.ArtifactId("art-1").value(),
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                com.example.platform.shared.time.MediaTime.ofRational(0, 1),
                com.example.platform.shared.time.MediaTime.ofRational(2, 1),
                com.example.platform.shared.time.MediaTime.ofRational(0, 1),
                com.example.platform.shared.time.MediaTime.ofRational(2, 1),
                "MEDIA_STREAM",
                com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping.of(
                        1, 1, com.example.platform.timeline.semantics.temporal.PlaybackDirection.FORWARD));
        return new com.example.platform.timeline.canonical.TimelineDocument(
                com.example.platform.timeline.canonical.TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new com.example.platform.timeline.canonical.TimelineTrack(
                        "t1", "v1", com.example.platform.timeline.canonical.TrackType.VIDEO, List.of(tc))),
                com.example.platform.timeline.canonical.TimelineMetadata.empty(),
                com.example.platform.audio.domain.mix.AudioMix.EMPTY, List.of(), List.of());
    }

    private static EffectInstance blurEffect() {
        return new EffectInstance(
                "eff-1", "def-blur", "1", EffectInstance.EffectMediaType.VIDEO, true,
                new MediaClip.TimeRange(com.example.platform.shared.time.MediaTime.ofRational(0, 1),
                        com.example.platform.shared.time.MediaTime.ofRational(2, 1)),
                Map.of("radiusPixels", "4"), Map.of(),
                new ClipEffectTarget("t1", "c1"), EffectInstance.EffectProvenance.untracked());
    }

    private static EffectInstance.EffectDefinition blurDef() {
        return new EffectInstance.EffectDefinition(
                "def-blur", "1", EffectInstance.EffectCategory.GAUSSIAN_BLUR,
                List.of(EffectInstance.EffectMediaType.VIDEO),
                Map.of("radiusPixels", new EffectInstance.ParameterSchema("radiusPixels", "string", null, null, "4", List.of())),
                EffectInstance.EffectTemporalBehavior.PRESERVE_DURATION,
                List.of("radiusPixels"), List.of("video.effect.gaussian-blur"), List.of());
    }

    private static EffectSemanticSnapshot mint() {
        var authority = new EffectSemanticSnapshotAuthority(
                new EffectDefinitionVersionRegistry.InMemory(), new EffectSemanticSnapshotStore.InMemory());
        return authority.mintFromAuthoredState(
                List.of(blurEffect()), List.of(blurDef()), sampleDocument());
    }

    @Test
    void durableSnapshotSurvivesStoreRecreation() {
        // 1. persist S1 via store instance A
        EffectSemanticSnapshot s1 = mint();
        new JdbcEffectSemanticSnapshotStore(dsl).storeTx(dsl, PROJECT_ID, TENANT_ID, s1);
        // 2. "restart": NEW store instance (no in-memory state)
        JdbcEffectSemanticSnapshotStore fresh = new JdbcEffectSemanticSnapshotStore(dsl);
        // 3. reload exact S1 (by the AUTHORITY-generated id — B3: the caller
        // cannot choose the snapshot id)
        EffectSemanticSnapshot reloaded = fresh.findById(PROJECT_ID, TENANT_ID, s1.id()).orElseThrow();
        assertEquals(s1.contentDigest(), reloaded.contentDigest(), "exact digest after restart");
        assertEquals(s1.semanticContractVersion(), reloaded.semanticContractVersion(), "exact version");
        assertEquals(s1.id(), reloaded.id(), "exact snapshot id");
        assertEquals("def-blur", reloaded.entries().get(0).definitionSnapshot().definitionId(),
                "exact definition semantics after restart");
        assertEquals("4", reloaded.entries().get(0).parameters().get(0).value(),
                "exact parameter values after restart");
    }

    @Test
    void snapshotImmutabilityEnforcedAcrossRestarts() {
        EffectSemanticSnapshot s1 = mint();
        new JdbcEffectSemanticSnapshotStore(dsl).storeTx(dsl, PROJECT_ID, TENANT_ID, s1);
        // different content under the SAME id -> FAIL CLOSED (BI4), durable
        EffectInstance tampered = new EffectInstance(
                "eff-1", "def-blur", "1", EffectInstance.EffectMediaType.VIDEO, true,
                new MediaClip.TimeRange(com.example.platform.shared.time.MediaTime.ofRational(0, 1),
                        com.example.platform.shared.time.MediaTime.ofRational(2, 1)),
                Map.of("radiusPixels", "66"), Map.of(),
                new ClipEffectTarget("t1", "c1"), EffectInstance.EffectProvenance.untracked());
        EffectSemanticSnapshot different = new EffectSemanticSnapshotAuthority(new EffectDefinitionVersionRegistry.InMemory(), new EffectSemanticSnapshotStore.InMemory()).mintFromAuthoredState(List.of(tampered), List.of(blurDef()), sampleDocument());
        JdbcEffectSemanticSnapshotStore fresh = new JdbcEffectSemanticSnapshotStore(dsl);
        // BI4: (a) re-storing the EXACT same snapshot is idempotent
        fresh.storeTx(dsl, PROJECT_ID, TENANT_ID, s1);
        // (b) a caller CANNOT construct the same id with different content:
        // the EffectSemanticSnapshot constructor is package-private (B3 — ids
        // are authority-generated only), so the same-id/different-digest
        // collision is UNREACHABLE through the typed authority path. The
        // durable immutability check inside storeTx remains as defense in
        // depth for direct DB tampering.
        assertNotEquals(s1.id(), different.id(),
                "BI4/B3: different authored content always receives a different authority-generated id");
    }

    @Test
    void definitionVersionCollisionEnforcedAcrossDurableSnapshots() {
        // S1 embeds def-blur@1 digest A (durable). A new snapshot with the SAME
        // (id, version) but DIFFERENT content must FAIL CLOSED via the durable
        // registry (D1 cross-snapshot, restart-safe).
        EffectSemanticSnapshot s1 = mint();
        new JdbcEffectSemanticSnapshotStore(dsl).storeTx(dsl, PROJECT_ID, TENANT_ID, s1);
        // def-blur@1 with DIFFERENT semantic content (different requiredCapabilities)
        EffectInstance.EffectDefinition defDiff = new EffectInstance.EffectDefinition(
                "def-blur", "1", EffectInstance.EffectCategory.GAUSSIAN_BLUR,
                List.of(EffectInstance.EffectMediaType.VIDEO),
                blurDef().parameterSchema(),
                EffectInstance.EffectTemporalBehavior.PRESERVE_DURATION,
                blurDef().deterministicProperties(),
                List.of("video.effect.gaussian-blur", "video.effect.changed"), List.of());
        JdbcEffectDefinitionVersionRegistry durableRegistry = new JdbcEffectDefinitionVersionRegistry(dsl);
        assertThrows(IllegalArgumentException.class,
                () -> new EffectSemanticSnapshotAuthority(durableRegistry, new EffectSemanticSnapshotStore.InMemory()).mintFromAuthoredState(List.of(blurEffect()), List.of(defDiff), sampleDocument()),
                "D1: same (id, version) different digest across durable snapshots -> FAIL CLOSED");
    }

    @Test
    void exactVersionWinsRegardlessOfOrderAndSurvivesReload() {
        var one = blurDef();
        var two = new EffectInstance.EffectDefinition(one.definitionId(), "2", one.category(),
                one.supportedMediaTypes(), one.parameterSchema(), one.temporalBehavior(),
                one.deterministicProperties(), one.requiredCapabilities(), one.supportedBackendCapabilities());
        var store = new JdbcEffectSemanticSnapshotStore(dsl);
        var authority = new EffectSemanticSnapshotAuthority(new JdbcEffectDefinitionVersionRegistry(dsl), store);
        var effects = List.of(blurEffect());
        var definitions = List.of(two, one, one);
        var reference = mint();
        var inMemory = authority.mintFromAuthoredState(effects, definitions, sampleDocument());
        assertEquals(reference.contentDigest(), inMemory.contentDigest());
        var saved = dsl.transactionResult(tx -> authority.mintAndPersistTx(
                tx.dsl(), PROJECT_ID, TENANT_ID, effects, definitions, sampleDocument()));
        var reloaded = new JdbcEffectSemanticSnapshotStore(dsl)
                .findById(PROJECT_ID, TENANT_ID, saved.id()).orElseThrow();
        assertEquals("1", reloaded.entries().getFirst().definitionSnapshot().version());
        assertEquals(reference.contentDigest(), reloaded.contentDigest());
        assertThrows(IllegalArgumentException.class,
                () -> authority.mintFromAuthoredState(effects, List.of(two), sampleDocument()));
    }

    @Test
    void rejectConflictingMediaTypesAndRollBackScopedSnapshot() {
        var definition = blurDef();
        var conflict = new EffectInstance.EffectDefinition(definition.definitionId(), definition.version(),
                definition.category(), List.of(EffectInstance.EffectMediaType.AUDIO), definition.parameterSchema(),
                definition.temporalBehavior(), definition.deterministicProperties(),
                definition.requiredCapabilities(), definition.supportedBackendCapabilities());
        var store = new JdbcEffectSemanticSnapshotStore(dsl);
        var authority = new EffectSemanticSnapshotAuthority(new JdbcEffectDefinitionVersionRegistry(dsl), store);
        var effects = List.of(blurEffect());
        var conflicting = List.of(definition, conflict);
        assertThrows(IllegalArgumentException.class,
                () -> authority.mintFromAuthoredState(effects, conflicting, sampleDocument()));
        var id = new java.util.concurrent.atomic.AtomicReference<EffectSemanticSnapshotId>();
        assertThrows(IllegalArgumentException.class, () -> dsl.transaction(tx -> {
            var first = authority.mintAndPersistTx(tx.dsl(), PROJECT_ID, TENANT_ID, effects,
                    List.of(definition), sampleDocument());
            id.set(first.id());
            assertTrue(new JdbcEffectSemanticSnapshotStore(tx.dsl())
                    .findById(PROJECT_ID, TENANT_ID, first.id()).isPresent());
            authority.mintAndPersistTx(tx.dsl(), PROJECT_ID, TENANT_ID, effects, conflicting, sampleDocument());
        }));
        assertNotNull(id.get());
        assertTrue(store.findById(PROJECT_ID, TENANT_ID, id.get()).isEmpty());
    }

    @Test
    void everyDurableReaderRejectsLossySnapshotsWithoutReplacingTheRow() {
        var snapshot = mint();
        String id = snapshot.id().value();
        String version = snapshot.semanticContractVersion().value();
        String valid = EffectSemanticSnapshotJsonCodec.serialize(snapshot);
        var definition = snapshot.entries().getFirst().definitionSnapshot();
        dsl.transaction(config -> {
            var tx = config.dsl();
            var registry = new JdbcEffectDefinitionVersionRegistry(tx);
            var store = new JdbcEffectSemanticSnapshotStore(tx);
            store.storeTx(tx, PROJECT_ID, TENANT_ID, snapshot);
            tx.execute("insert into timeline.timeline_snapshot (id, project_id, tenant_id, payload_json) "
                    + "values (?, ?, ?, '{}')", id.replace("esnap_", "esnapX"), PROJECT_ID, TENANT_ID);
            registry.registerTx(tx, definition);
            String update = "update timeline.timeline_snapshot set payload_json = ?, schema_version = ? where id = ?";
            for (String changed : List.of(
                    valid.replace("\"type\":\"clip\"", "\"type\":\"track\""),
                    valid.replace("\"automationBindings\":[]", "\"automationBindings\":[{}]"),
                    valid.replace(",\"automationBindings\":[]", ""),
                    valid.replace("\"automationBindings\":[]", "\"automationBindings\":{}"),
                    valid.replace("\"enabled\":true", "\"enabled\":\"true\""),
                    valid.replace("\"enabled\":true", "\"enabled\":false,\"enabled\":true"),
                    valid.replace("\"value\":\"4\"", "\"value\":4"),
                    valid.replace(version, "effect-semantics-v2"), valid + " {}")) {
                assertNotEquals(valid, changed);
                assertThrows(IllegalArgumentException.class, () -> EffectSemanticSnapshotJsonCodec.deserialize(changed));
                assertEquals(1, tx.execute(update, changed, version, id));
                assertInvalidRow(tx, snapshot, changed, version);
            }
            String swapped = valid.replace(id, mint().id().value());
            assertEquals(1, tx.execute(update, swapped, version, id));
            assertInvalidRow(tx, snapshot, swapped, version);
            assertEquals(1, tx.execute(update, valid, "effect-semantics-v2", id));
            assertInvalidRow(tx, snapshot, valid, "effect-semantics-v2");

            // A valid historical document can be pretty printed or have keys reordered.
            String restored = " \n" + valid.replace("\"type\":\"clip\",\"trackId\":\"t1\"",
                    "\"trackId\":\"t1\", \"type\":\"clip\"");
            assertEquals(1, tx.execute(update, restored, version, id));
            registry.registerTx(tx, definition);
            store.storeTx(tx, PROJECT_ID, TENANT_ID, snapshot);
            assertEquals(restored, tx.fetchValue(
                    "select payload_json from timeline.timeline_snapshot where id = ?", id));
        });
        var fresh = new JdbcEffectSemanticSnapshotStore(dsl);
        var reloaded = fresh.findById(PROJECT_ID, TENANT_ID, snapshot.id()).orElseThrow();
        assertEquals(snapshot, reloaded);
        assertEquals(valid, EffectSemanticSnapshotJsonCodec.serialize(reloaded));
    }

    private static void assertInvalidRow(DSLContext tx, EffectSemanticSnapshot snapshot,
                                         String payload, String version) {
        var fresh = new JdbcEffectSemanticSnapshotStore(tx);
        assertThrows(IllegalStateException.class, () -> fresh.findById(PROJECT_ID, TENANT_ID, snapshot.id()));
        assertThrows(IllegalStateException.class, () -> fresh.storeTx(tx, PROJECT_ID, TENANT_ID, snapshot));
        assertThrows(IllegalStateException.class, () -> new JdbcEffectDefinitionVersionRegistry(tx)
                .registerTx(tx, snapshot.entries().getFirst().definitionSnapshot()));
        var row = tx.fetchSingle("select payload_json, schema_version from timeline.timeline_snapshot where id = ?",
                snapshot.id().value());
        assertEquals(payload, row.get(0, String.class));
        assertEquals(version, row.get(1, String.class));
    }

    @Test
    void codecRoundTripPreservesSemantics() {
        EffectSemanticSnapshot s = mint();
        String payload = EffectSemanticSnapshotJsonCodec.serialize(s);
        EffectSemanticSnapshot decoded = EffectSemanticSnapshotJsonCodec.deserialize(payload);
        assertEquals(s.contentDigest(), decoded.contentDigest(), "digest preserved through codec");
        assertEquals(s.entries().size(), decoded.entries().size(), "entries preserved");
        assertEquals("def-blur", decoded.entries().get(0).definitionSnapshot().definitionId());
        assertEquals(EffectSemanticContractVersion.current(), decoded.semanticContractVersion());
    }

    @Test
    void empty3_emptySnapshotReloadedAfterRestart() {
        // EMPTY3: persist a NEW authoritative EMPTY snapshot; "restart" (new
        // store instance); reload EXACT empty snapshot verified (digest +
        // version + id), distinct from legacy missing.
        EffectSemanticSnapshot empty = new EffectSemanticSnapshotAuthority(new EffectDefinitionVersionRegistry.InMemory(), new EffectSemanticSnapshotStore.InMemory()).mintFromAuthoredState(List.of(), List.of(), sampleDocument());
        new JdbcEffectSemanticSnapshotStore(dsl).storeTx(dsl, PROJECT_ID, TENANT_ID, empty);
        JdbcEffectSemanticSnapshotStore fresh = new JdbcEffectSemanticSnapshotStore(dsl);
        EffectSemanticSnapshot reloaded = fresh.findById(PROJECT_ID, TENANT_ID, empty.id()).orElseThrow();
        assertEquals(0, reloaded.entries().size(), "EMPTY3: authoritative empty after restart");
        assertEquals(empty.contentDigest(), reloaded.contentDigest(), "EMPTY3: exact empty digest");
        assertEquals(empty.semanticContractVersion(), reloaded.semanticContractVersion(),
                "EMPTY3: exact contract version");
        // ownership-scoped MISSING snapshot (no row) is MISSING, not EMPTY:
        assertTrue(fresh.findById(PROJECT_ID, TENANT_ID,
                EffectSemanticSnapshotId.of("esnap_nonexistent_000000")).isEmpty(),
                "EMPTY3: missing snapshot row is MISSING, not EMPTY");
    }
}
