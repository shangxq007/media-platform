package com.example.platform.render.app.timeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.example.platform.storage.domain.BlobStorage;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import com.example.platform.render.testsupport.RenderTestSchemaFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.util.Map;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TimelineAssetGcServiceTest extends PostgresTestContainerSupport {

    private static final String PROJECT = "prj_gc";
    private static final String TENANT = "ten_1";

    private static DataSource dataSource;
    private static DSLContext dsl;
    private TimelineSnapshotService snapshotService;
    private String legacySnapshotId;
    private String legacyPayload;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        snapshotService = new TimelineSnapshotService(dsl);
        dsl.execute("insert into identity.tenant(id,name,created_at) values (?, ?, now())", TENANT, "GC test");
        RenderTestSchemaFixture.insertCanonicalProject(dsl, TENANT, PROJECT);

        legacyPayload = """
                {
                  "schemaVersion": "1.0",
                  "revision": 1,
                  "assetRegistry": {
                    "assets": {
                      "asset_old": {
                        "id": "asset_old",
                        "uri": "s3://bucket/old.mp4",
                        "status": "TOMBSTONED",
                        "tombstonedAt": "2020-01-01T00:00:00Z"
                      }
                    }
                  },
                  "composition": { "tracks": [] }
                }
                """;
        legacySnapshotId = snapshotService.saveTx(
                dsl, PROJECT, TENANT, legacyPayload, "internal-1.0");
    }

    @Test
    void retiredPurgeSettingCannotDeleteThroughTimelineMaintenance() {
        var storage = mock(BlobStorage.class);
        for (String payload : java.util.List.of(
                legacyPayload.replace("1.0", "external"),
                legacyPayload.replace("bucket/old.mp4", "bucket/shared.mp4"),
                "{\"assetRegistry\":{\"assets\":null}}")) {
            snapshotService.saveTx(dsl, PROJECT, TENANT, payload, "external");
        }
        int snapshotsBefore = snapshotCount();
        String payloadBefore = storedPayload(legacySnapshotId);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new org.springframework.core.env.MapPropertySource("legacy", Map.of(
                            "platform.timeline.asset.gc.enabled", "true",
                            "platform.timeline.asset.gc.delete-blob-on-purge", "true",
                            "platform.timeline.asset.gc.retention-days", "0")));
            context.registerBean(DSLContext.class, () -> dsl);
            context.registerBean(BlobStorage.class, () -> storage);
            context.register(TimelineAssetIntegrityScanner.class);
            context.refresh();
            var scanner = context.getBean(TimelineAssetIntegrityScanner.class);
            assertEquals(PROJECT, scanner.scanProject(TENANT, PROJECT).projectId());
            for (String retired : java.util.List.of("app.timeline.TimelineAssetGcService",
                    "app.timeline.TimelineAssetGcScheduler", "app.timeline.TimelineAssetLifecycleService",
                    "infrastructure.TimelineAssetGcProperties")) {
                org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                        () -> Class.forName("com.example.platform.render." + retired, false, getClass().getClassLoader()));
            }
            org.junit.jupiter.api.Assertions.assertThrows(NoSuchMethodException.class,
                    () -> BlobStorage.class.getMethod("deleteStorageUri", String.class));
            org.mockito.Mockito.verifyNoInteractions(storage);
        }
        assertEquals(snapshotsBefore, snapshotCount(), "GC must not mint a shadow snapshot");
        assertEquals(payloadBefore, storedPayload(legacySnapshotId), "legacy snapshot stays immutable");
        assertEquals(legacyPayload, payloadBefore, "the exact owned fixture must be readable");
        assertEquals(0, dsl.fetchOne(
                        "select count(*) from timeline.timeline_snapshot where schema_version = 'timeline-1.0'")
                .get(0, Integer.class), "GC must not claim a canonical TimelineDocument write");
        verifyTenantIsolation();
        assertEquals(snapshotsBefore + 1, snapshotCount(), "Only the explicit foreign fixture was written");
        assertEquals(payloadBefore, storedPayload(legacySnapshotId));
    }

    private void verifyTenantIsolation() {
        var scanner = new TimelineAssetIntegrityScanner(dsl);
        String other = "ten_other";
        String foreignProject = "prj_other";
        RenderTestSchemaFixture.insertCanonicalProject(dsl, other, foreignProject);
        snapshotService.saveTx(dsl, foreignProject, other,
                legacyPayload.replace("\"tracks\": []",
                        "\"tracks\": [{\"id\":\"v\",\"clips\":[{\"id\":\"c\",\"assetId\":\"missing\"}]}]"),
                "internal-1.0");
        var reader = new com.example.platform.timeline.app.SystemMaintenanceReader(snapshotService);
        assertEquals(java.util.List.of(PROJECT), reader.listProjectIdsWithSnapshots(TENANT));
        assertEquals(java.util.List.of(foreignProject), reader.listProjectIdsWithSnapshots(other));
        assertEquals(1, scanner.scanProject(other, foreignProject).findings().size());
        assertEquals(0, scanner.scanProject(TENANT, foreignProject).findings().size());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> reader.listProjectIdsWithSnapshots(" "));
    }

    private static int snapshotCount() {
        return dsl.fetchOne("select count(*) from timeline.timeline_snapshot").get(0, Integer.class);
    }

    private static String storedPayload(String snapshotId) {
        return dsl.fetchOne(
                        "select payload_json from timeline.timeline_snapshot where id = ?", snapshotId)
                .get(0, String.class);
    }
}
