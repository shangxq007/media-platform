package com.example.platform.testinfra;

import static org.junit.jupiter.api.Assertions.*;
import com.example.platform.artifact.app.ArtifactApplicationService;
import com.example.platform.artifact.app.ArtifactContentRead;
import com.example.platform.artifact.app.ArtifactProjectScope;
import com.example.platform.artifact.app.ArtifactSourcePinAuthority;
import com.example.platform.artifact.contract.ArtifactScope;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.SourceStreamEvidence;
import com.example.platform.artifact.app.ArtifactSourceFixture;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.example.platform.artifact.domain.ArtifactCommitRequest;
import com.example.platform.artifact.domain.ArtifactCommitService;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.storage.api.IssuanceIdempotencyKey;
import com.example.platform.storage.api.StorageOwnershipScope;
import com.example.platform.storage.api.StorageSourceUploadPort;
import com.example.platform.storage.api.VerifiedStorageRead;
import com.example.platform.storage.app.StorageOutputService;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import com.example.platform.storage.domain.BlobStorage;
import com.example.platform.storage.infrastructure.LocalFsStorageProvider;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.conf.RenderNameCase;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Real L2 proof for SOURCE_MEDIA content reads: real PostgreSQL persistence, real
 * StorageOutputService/LocalFsStorageProvider write path, real canonical Storage receipt,
 * real Artifact + replica commit, and a VerifiedStorageRead registry with no provider for
 * the recorded BlobStorage provider id. The API content service must use the committed
 * receipt fallback and return the exact uploaded bytes.
 */
class SourceArtifactReadL2IT extends PostgresTestContainerSupport {
    private static final String TENANT = "tenant-l2-source";
    private static final String PROJECT = "project-l2-source";
    private static final String WORKSPACE = "workspace-l2-source";

    @org.junit.jupiter.api.io.TempDir static Path storageRoot;
    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;
    private static StorageSourceUploadPort storage;
    private static ArtifactCommitService commits;
    private static ArtifactContentRead contents;

    @BeforeAll
    static void migrateAndWireRealComponents() throws Exception {
        TenantContext.set(TENANT);
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        context = new AnnotationConfigApplicationContext();
        context.register(RealComponents.class);
        context.refresh();
        storage = context.getBean(StorageSourceUploadPort.class);
        commits = context.getBean(ArtifactCommitService.class);
        contents = context.getBean(ArtifactContentRead.class);
    }

    @AfterAll
    static void closeRealComponents() throws Exception {
        TenantContext.clear();
        if (context != null) context.close();
        if (dataSource != null) closeDataSource(dataSource);
    }

    @BeforeEach
    void tenant() {
        TenantContext.set(TENANT);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void receiptFallbackServesExactUploadedMp4WithoutProviderRegistration() {
        byte[] mp4 = mp4();
        ArtifactId id = commitSource(mp4, "video/mp4", ArtifactMediaType.VIDEO);
        var content = contents.readProjectSourceArtifact(new ArtifactProjectScope(TENANT, PROJECT), id);
        assertArrayEquals(mp4, content.bytes());
        assertEquals("video/mp4", content.contentType());
        assertEquals("output.mp4", content.fileName());
        assertFalse(content.toString().contains("so-"));
        assertFalse(content.toString().contains("local-storage"));
        assertFalse(content.toString().contains("artifacts/sources"));
    }

    @Test
    void legacyProjectRouteSharesTheSameReceiptFallback() {
        byte[] mp4 = mp4();
        ArtifactId id = commitSource(mp4, "video/mp4", ArtifactMediaType.VIDEO);
        var content = contents.readProjectArtifact(new ArtifactProjectScope(TENANT, PROJECT), id);
        assertArrayEquals(mp4, content.bytes());
        assertEquals("video/mp4", content.contentType());
    }

    @Test
    void nonMp4AcceptedFormatUsesTheContainerAuthority() {
        byte[] wav = wav();
        ArtifactId id = commitSource(wav, "audio/wav", ArtifactMediaType.AUDIO);
        var content = contents.readProjectSourceArtifact(new ArtifactProjectScope(TENANT, PROJECT), id);
        assertArrayEquals(wav, content.bytes());
        assertEquals("audio/wav", content.contentType());
        assertEquals("output.wav", content.fileName());
    }

    @Test
    void catalogOverviewCountsOnlyTheAuthorizedTenantAndProject() {
        var jdbc = context.getBean(JdbcTemplate.class);
        var service = context.getBean(com.example.platform.artifact.app.ArtifactCatalogService.class);
        for (var scope : List.of(new ArtifactProjectScope(TENANT, "catalog-a"),
                new ArtifactProjectScope(TENANT, "catalog-b"),
                new ArtifactProjectScope("other-tenant", "catalog-a"))) {
            assertEquals(1, jdbc.update("""
                    insert into artifacts.artifact(id,tenant_id,project_id,workspace_id,content_digest,
                        byte_length,media_type,artifact_kind,state,schema_version,created_at)
                    values (?,?,?,?,?,1,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())
                    """, UUID.randomUUID().toString(), scope.tenantId(), scope.projectId(), WORKSPACE,
                    digest(mp4()).canonicalValue()));
        }
        assertEquals(1, service.overview(TENANT, "catalog-a").get("artifactCount"));
        assertEquals(0, service.overview(TENANT, "empty").get("artifactCount"));
        assertThrows(IllegalArgumentException.class, () -> service.overview(TENANT, "*"));
        assertThrows(IllegalArgumentException.class, () -> service.overview("*", "catalog-a"));
    }

    @Test
    void crossProjectSourceIsNotFound() {
        ArtifactId id = commitSource(mp4(), "video/mp4", ArtifactMediaType.VIDEO);
        var error = assertThrows(ArtifactApplicationService.ArtifactAccessException.class,
                () -> contents.readProjectSourceArtifact(
                        new ArtifactProjectScope(TENANT, "other-project"), id));
        assertEquals(ArtifactApplicationService.ArtifactAccessFailure.NOT_FOUND, error.failure());
    }

    @Test
    void missingArtifactIsNotFound() {
        var error = assertThrows(ArtifactApplicationService.ArtifactAccessException.class,
                () -> contents.readProjectSourceArtifact(
                        new ArtifactProjectScope(TENANT, PROJECT), new ArtifactId("art-l2-missing")));
        assertEquals(ArtifactApplicationService.ArtifactAccessFailure.NOT_FOUND, error.failure());
    }

    @Test
    void crossTenantIsRejectedBeforeProjectLookup() {
        TenantContext.set("other-tenant");
        assertThrows(RuntimeException.class,
                () -> contents.readProjectSourceArtifact(
                        new ArtifactProjectScope(TENANT, PROJECT), new ArtifactId("art-l2-any")));
    }

    @Test
    void sourceRouteRejectsDerivedArtifact() {
        byte[] image = new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        ArtifactId id = new ArtifactId("art-l2-derived-" + UUID.randomUUID());
        Instant now = Instant.now();
        commits.commit(new ArtifactCommitRequest(
                id, TENANT, digest(image), image.length, ArtifactMediaType.IMAGE,
                ArtifactKind.DERIVED_MEDIA, 1, new StorageObjectId("obj-derived"),
                new StorageReplicaId("rep-derived"), new StorageProviderId("local-object-store"),
                ReplicaRole.PRIMARY, "local", "l2-derived-" + id.value(), List.of(),
                now, now, null, PROJECT, WORKSPACE));
        var error = assertThrows(ArtifactApplicationService.ArtifactAccessException.class,
                () -> contents.readProjectSourceArtifact(new ArtifactProjectScope(TENANT, PROJECT), id));
        assertEquals(ArtifactApplicationService.ArtifactAccessFailure.NOT_FOUND, error.failure());
    }

    @ParameterizedTest
    @ValueSource(strings = {"REGISTERING", "QUARANTINED", "DELETING", "DELETED", "FAILED", "UNKNOWN"})
    void onlyAvailableCanResolveAnExactSourcePin(String state) {
        var authority = context.getBean(ArtifactSourcePinAuthority.class);
        var id = commitSource(mp4(), "video/mp4", ArtifactMediaType.VIDEO);
        var digest = digest(mp4());
        assertTrue(authority.resolvePin(TENANT, PROJECT, id, digest).resolved());
        assertEquals(1, context.getBean(JdbcTemplate.class).update(
                "update artifacts.artifact set state=? where id=? and tenant_id=? and project_id=?",
                state, id.value(), TENANT, PROJECT));
        assertEquals(ArtifactSourcePinAuthority.Outcome.NOT_USABLE,
                authority.resolvePin(TENANT, PROJECT, id, digest).outcome());
        assertEquals(ArtifactSourcePinAuthority.Outcome.OUT_OF_SCOPE,
                authority.resolvePin(TENANT, "other-project", id, digest).outcome());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void exactReplayKeepsEachOriginalProbeShape(int shape) throws Exception {
        var json = new ObjectMapper();
        var time = MediaTime.ofTicks(1, 1);
        var interval = new ArtifactSourceFacts.PlaybackInterval(MediaTime.ZERO, time);
        var evidence = new SourceStreamEvidence("source-observation-v2", 0, "1/1", 0L, "0",
                "1:1", 0, null, 160, 90, null, null, null, null, null,
                List.of(new SourceStreamEvidence.Sample(0, 1)), null, null);
        var facts = new ArtifactSourceFacts(time, List.of(new ArtifactSourceFacts.Stream("v",
                ArtifactSourceFacts.Kind.VIDEO, time, "16:9", false, interval,
                new ArtifactSourceFacts.DecodedCoverage(List.of(interval)), null,
                new ArtifactSourceFacts.NativePictureRaster(160, 90, true), evidence)),
                new ArtifactSourceFacts.StreamCounts(1, 0));
        var probe = json.createObjectNode().put("version", 1).put("durationTicks", 1).put("durationScale", 1);
        var stream = probe.putArray("streams").addObject().put("id", "v").put("kind", "VIDEO")
                .put("durationTicks", 1).put("durationScale", 1);
        if (shape >= 1) stream.put("displayAspectV1", "16:9");
        if (shape >= 2) probe.putObject("streamCountsV1").put("video", 1).put("audio", 0);
        if (shape >= 3) stream.putObject("playbackIntervalV1")
                .put("startTicks", 0).put("startScale", MediaTime.ZERO.timeScale())
                .put("endTicks", 1).put("endScale", 1);
        if (shape >= 4) stream.putArray("decodedCoverageV2").add(stream.get("playbackIntervalV1"));
        if (shape >= 5) stream.putObject("nativePictureRasterV1").put("width", 160).put("height", 90);
        if (shape >= 6) ((com.fasterxml.jackson.databind.node.ObjectNode) stream.get("nativePictureRasterV1"))
                .put("uprightSquarePixels", true);
        if (shape >= 7) stream.set("streamEvidenceV2", json.valueToTree(evidence));

        var id = seedObservation(probe.toString());
        var store = context.getBean(com.example.platform.artifact.app.ArtifactSourceFactsQuery.class);
        var digest = digest(mp4());
        var scope = new ArtifactScope(TENANT, WORKSPACE, PROJECT);
        var before = store.find(TENANT, PROJECT, id, digest).orElseThrow();
        ArtifactSourceFixture.record(context, scope, id, digest, facts);
        assertEquals(before, store.find(TENANT, PROJECT, id, digest).orElseThrow());
        if (shape == 7) assertEquals(facts, before);
        var conflict = new ArtifactSourceFacts(MediaTime.ofTicks(2, 1), facts.streams(), facts.counts());
        assertThrows(IllegalStateException.class, () -> ArtifactSourceFixture.record(context, scope, id, digest, conflict));
        assertTrue(context.getBean(JdbcTemplate.class).queryForObject("""
                select audit_provenance->'sourceProbeV1'=cast(? as jsonb) from artifacts.artifact
                 where tenant_id=? and project_id=? and id=?
                """, Boolean.class, probe.toString(), TENANT, PROJECT, id.value()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"18446744073709551617", "1.5", "\"1\""})
    void persistedTimesCannotBeRoundedWrappedOrCoerced(String ticks) {
        var id = seedObservation("""
                {"version":1,"durationTicks":1,"durationScale":1,
                 "streams":[{"id":"v","kind":"VIDEO","durationTicks":%s,"durationScale":1}]}
                """.formatted(ticks));
        var store = context.getBean(com.example.platform.artifact.app.ArtifactSourceFactsQuery.class);
        assertThrows(IllegalStateException.class, () -> store.find(TENANT, PROJECT, id, digest(mp4())));
    }

    private static ArtifactId seedObservation(String json) {
        var id = commitSource(mp4(), "video/mp4", ArtifactMediaType.VIDEO);
        assertEquals(1, context.getBean(JdbcTemplate.class).update("""
                update artifacts.artifact set audit_provenance=jsonb_set(audit_provenance,
                       '{sourceProbeV1}', cast(? as jsonb), true)
                 where tenant_id=? and project_id=? and id=? and audit_provenance->'sourceProbeV1' is null
                """, json, TENANT, PROJECT, id.value()));
        return id;
    }

    private static ArtifactId commitSource(byte[] bytes, String mime, ArtifactMediaType mediaType) {
        var owner = new StorageOwnershipScope(TENANT, PROJECT);
        var key = new IssuanceIdempotencyKey("l2-source-" + UUID.randomUUID());
        var written = storage.writeSource(owner, key, new ByteArrayInputStream(bytes), bytes.length, mime);
        var placement = written.issuance().placement();
        ArtifactId id = new ArtifactId("art-l2-source-" + UUID.randomUUID());
        Instant now = Instant.now();
        commits.commit(new ArtifactCommitRequest(
                id, TENANT, digest(bytes), bytes.length, mediaType, ArtifactKind.SOURCE_MEDIA, 1,
                written.issuance().objectId(), placement.replicaId(),
                placement.location().providerId(), ReplicaRole.PRIMARY,
                placement.location().region(), "l2-commit-" + id.value(), List.of(),
                now, now, null, PROJECT, WORKSPACE));
        return id;
    }

    private static ContentDigest digest(byte[] bytes) {
        try {
            return ContentDigest.sha256(java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] mp4() {
        return java.util.HexFormat.of().parseHex(
                "000000186674797069736f6d0000020069736f6d6d703432");
    }

    private static byte[] wav() {
        return new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E'};
    }

    @org.springframework.context.annotation.Import({com.example.platform.storage.LocalStorageBeans.class,
            com.example.platform.artifact.app.LocalArtifactBeans.class})
    @Configuration
    @EnableTransactionManagement
    static class RealComponents {
        @Bean DataSource dataSource() { return dataSource; }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean DSLContext dsl(DataSource source) {
            return DSL.using(source, SQLDialect.POSTGRES, new Settings()
                    .withRenderNameCase(RenderNameCase.LOWER));
        }
        @Bean Path storageRoot() { return storageRoot; }
    }
}
