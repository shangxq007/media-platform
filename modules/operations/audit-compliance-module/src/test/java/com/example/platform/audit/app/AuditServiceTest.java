package com.example.platform.audit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.conf.RenderNameCase;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.example.platform.audit.api.dto.AuditRecordQuery;
import static com.example.platform.typedschema.jooq.generated.policy.tables.AuditRecords.AUDIT_RECORDS;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuditServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private AuditService service;
    private AuditQueryService queries;

    @BeforeAll
    static void setUpDatabase() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        var settings = new Settings().withRenderNameCase(RenderNameCase.LOWER);
        dsl = DSL.using(dataSource, SQLDialect.POSTGRES, settings);
    }

    @BeforeEach
    void setUp() {
        TenantContext.set("test-" + java.util.UUID.randomUUID());
        queries = new AuditQueryService(dsl);
        service = new AuditService(dsl, new AuditAlertService(AuditAlertProperties.defaults(), new NoopSecurityAlertAdapter()));
    }

    @Test
    void recordCreatesAuditEntry() {
        String id = service.record("user", "u-1", "update", "config", "cfg-1",
                Map.of("key", "value"));

        assertNotNull(id);
        assertTrue(id.startsWith("aud_"));

        var rows = dsl.selectFrom(AUDIT_RECORDS).where(AUDIT_RECORDS.ID.eq(id)).fetchMaps();

        assertEquals(1, rows.size());
        assertEquals("user", rows.get(0).get("actor_type"));
        assertEquals("u-1", rows.get(0).get("actor_id"));
        assertEquals("update", rows.get(0).get("action"));
        assertEquals("config", rows.get(0).get("resource_type"));
    }

    @Test
    void recordWithCategoryStoresCategory() {
        String id = service.record("user", "u-1", "update", "config", "cfg-1",
                Map.of("key", "value"), AuditCategory.CONFIG);

        var rows = dsl.selectFrom(AUDIT_RECORDS).where(AUDIT_RECORDS.ID.eq(id)).fetchMaps();

        assertEquals(1, rows.size());
        assertEquals("CONFIG", rows.get(0).get("category"));
    }

    @Test
    void recordWithNullCategoryStoresUnknown() {
        String id = service.record("user", "u-1", "update", "config", "cfg-1",
                Map.of("key", "value"), null);

        var rows = dsl.selectFrom(AUDIT_RECORDS).where(AUDIT_RECORDS.ID.eq(id)).fetchMaps();

        assertEquals(1, rows.size());
        assertEquals("UNKNOWN", rows.get(0).get("category"),
                "Null category should be stored as UNKNOWN");
    }

    @Test
    void findByCategoryReturnsMatchingRecords() {
        service.record("user", "u-1", "update", "config", "cfg-1",
                Map.of("k", "v1"), AuditCategory.CONFIG);
        service.record("user", "u-2", "update", "prompt", "p-1",
                Map.of("k", "v2"), AuditCategory.PROMPT);
        service.record("user", "u-3", "update", "config", "cfg-2",
                Map.of("k", "v3"), AuditCategory.CONFIG);

        List<Map<String, Object>> configRecords = service.findByCategory(AuditCategory.CONFIG, 10);
        assertEquals(2, configRecords.size());

        List<Map<String, Object>> promptRecords = service.findByCategory(AuditCategory.PROMPT, 10);
        assertEquals(1, promptRecords.size());
    }

    @Test
    void findByCategoryRespectsLimit() {
        service.record("user", "u-1", "update", "config", "cfg-1",
                Map.of("k", "v1"), AuditCategory.CONFIG);
        service.record("user", "u-2", "update", "config", "cfg-2",
                Map.of("k", "v2"), AuditCategory.CONFIG);
        service.record("user", "u-3", "update", "config", "cfg-3",
                Map.of("k", "v3"), AuditCategory.CONFIG);

        List<Map<String, Object>> records = service.findByCategory(AuditCategory.CONFIG, 2);
        assertEquals(2, records.size());
    }

    @Test
    void recentReturnsRecordsInDescendingOrder() {
        String earlier = service.record("user", "u-1", "action1", "resource", "r-1",
                Map.of("k", "v1"));
        service.record("user", "u-2", "action2", "resource", "r-2",
                Map.of("k", "v2"));

        List<Map<String, Object>> recent = service.recent(10);
        assertEquals(2, recent.size());
        assertTrue(((java.time.LocalDateTime) recent.getFirst().get("created_at"))
                .compareTo((java.time.LocalDateTime) recent.getLast().get("created_at")) >= 0);
        assertTrue(recent.stream().anyMatch(row -> earlier.equals(row.get("id"))));
    }

    @Test
    void overviewReturnsTotalRecords() {
        Map<String, Object> overview1 = service.overview();
        assertEquals(0, overview1.get("totalRecords"));

        service.record("user", "u-1", "action", "resource", "r-1", Map.of("k", "v1"));

        Map<String, Object> overview2 = service.overview();
        assertEquals(1, overview2.get("totalRecords"));
    }

    @Test
    void recordWithNullPayloadStoresNull() {
        String id = service.record("user", "u-1", "action", "resource", "r-1", null);

        var rows = dsl.selectFrom(AUDIT_RECORDS).where(AUDIT_RECORDS.ID.eq(id)).fetchMaps();

        assertEquals(1, rows.size());
        assertEquals(null, rows.get(0).get("payload"));
    }

    @Test
    void allAuditCategoryValuesExist() {
        AuditCategory[] categories = AuditCategory.values();
        assertTrue(categories.length >= 6);
        assertEquals(AuditCategory.CONFIG, AuditCategory.valueOf("CONFIG"));
        assertEquals(AuditCategory.PROMPT, AuditCategory.valueOf("PROMPT"));
        assertEquals(AuditCategory.POLICY, AuditCategory.valueOf("POLICY"));
        assertEquals(AuditCategory.PLUGIN, AuditCategory.valueOf("PLUGIN"));
        assertEquals(AuditCategory.MANUAL_RETRY, AuditCategory.valueOf("MANUAL_RETRY"));
        assertEquals(AuditCategory.PERMISSION, AuditCategory.valueOf("PERMISSION"));
    }

    @org.junit.jupiter.api.AfterAll
    static void closeDatabase() {
        closeDataSource(dataSource);
    }

    private String insert(String key, String category, String action, String payload, int second) {
        String id = TenantContext.get() + "-" + key;
        dsl.insertInto(AUDIT_RECORDS)
                .set(AUDIT_RECORDS.ID, id).set(AUDIT_RECORDS.ACTOR_TYPE, "ADMIN")
                .set(AUDIT_RECORDS.ACTOR_ID, "admin-1").set(AUDIT_RECORDS.CATEGORY, category)
                .set(AUDIT_RECORDS.ACTION, action).set(AUDIT_RECORDS.RESOURCE_TYPE, "tenant")
                .set(AUDIT_RECORDS.RESOURCE_ID, "tenant-a").set(AUDIT_RECORDS.PAYLOAD, payload)
                .set(AUDIT_RECORDS.EVENT_TENANT, TenantContext.get()).set(AUDIT_RECORDS.EVENT_SCOPE, "TENANT")
                .set(AUDIT_RECORDS.CREATED_AT, java.time.LocalDateTime.of(2026, 5, 26, 10, 0).plusSeconds(second))
                .execute();
        return id;
    }

    @Test
    void queryByCategory_returnsFilteredRecords() {
        String first = insert("aud-1", "ADMIN_AUDIT", "ADMIN_LIST_TENANTS", "{\"result\":\"SUCCESS\"}", 1);
        insert("aud-2", "ADMIN_AUDIT", "ADMIN_DELETE_WORKSPACE", "{\"result\":\"DENIED\"}", 1);
        insert("aud-3", "CONFIG", "changed", null, 2);
        var query = new AuditRecordQuery(0, 50, "ADMIN_AUDIT", null, null, null, null, null, null, null, null, null);
        var result = queries.query(query);
        assertNotNull(result);
        assertEquals(2, result.items().size());
        assertEquals("ADMIN_AUDIT", result.items().getFirst().category());
        assertEquals(first, result.items().getFirst().id());
    }

    @Test
    void queryByAction_filtersCorrectly() {
        insert("aud-1", "ADMIN_AUDIT", "ADMIN_LIST_TENANTS", "{\"result\":\"SUCCESS\"}", 0);
        insert("aud-2", "DATA_GOVERNANCE", "PROBLEMATIC_DATA_DETECTED", "{\"result\":\"SUCCESS\"}", 1);
        var query = new AuditRecordQuery(0, 50, null, "ADMIN_LIST_TENANTS", null, null, null, null, null, null, null, null);
        var result = queries.query(query);
        assertEquals(1, result.items().size());
        assertEquals("ADMIN_LIST_TENANTS", result.items().getFirst().action());
    }

    @Test
    void query_paginatesCorrectly() {
        for (int i = 0; i < 100; i++) insert("aud-" + i, "ADMIN_AUDIT", "ACTION_" + i, null, i);
        var result = queries.query(new AuditRecordQuery(2, 20, null, null, null, null, null, null, null, null, null, null));
        assertEquals(20, result.items().size());
        assertEquals(2, result.page());
        assertEquals(20, result.size());
        assertEquals(100, result.total());
        assertEquals("ACTION_59", result.items().getFirst().action());
        var end = queries.query(new AuditRecordQuery(Integer.MAX_VALUE, 200, null, null, null, null, null, null, null, null, null, null));
        assertTrue(end.items().isEmpty());
        assertEquals(100, end.total());
    }

    @Test
    void detailListAndExportStayInScopeBeyondTheFirstThousandRows() {
        String tenant = TenantContext.get();
        String payload = """
                {"targetTenantId":"tenant-a","result":"SUCCESS","traceId":"trace",
                 "rows":[[{"provider":"internal","signed_url":"private"}]]}
                """;
        String id = insert("old", "CONFIG", "lookup", payload, 0);
        insert("broken", "CONFIG", "lookup", "historical plain text", 0);
        dsl.execute("""
                insert into policy.audit_records(id,actor_type,actor_id,category,action,resource_type,
                    resource_id,event_tenant,event_scope,created_at,payload)
                select ? || '-' || n, 'ADMIN','admin-1','CONFIG','lookup','tenant','tenant-a',
                    ?, 'TENANT',timestamp '2026-05-26 10:00:01','{}' from generate_series(1,1001) n
                """, tenant, tenant);
        var filter = new AuditRecordQuery(0, 20, "config", "lookup", "ADMIN", "admin-1",
                "tenant", "tenant-a", "tenant-a", "SUCCESS", "2026-05-26T18:00:00+08:00", "2026-05-26T10:00:01Z");
        var page = queries.query(filter);
        assertEquals(1, page.total());
        assertEquals(id, page.items().getFirst().id());
        assertEquals("trace", page.items().getFirst().traceId());
        assertEquals("2026-05-26T10:00:00Z", page.items().getFirst().createdAt());
        assertEquals(page.items(), queries.exportRecords(filter, 1));
        var detail = queries.findById(id).orElseThrow();
        assertEquals("SUCCESS", detail.payload().get("result"));
        assertTrue(!detail.payload().toString().contains("private"));
        assertTrue(!detail.payload().toString().contains("internal"));
        var visible = service.findByResource("tenant", "tenant-a").stream().filter(r -> id.equals(r.get("id")))
                .findFirst().orElseThrow();
        assertTrue(!visible.toString().contains("private"));
        assertTrue(!visible.toString().contains("internal"));
        assertTrue(dsl.fetchSingle(AUDIT_RECORDS, AUDIT_RECORDS.ID.eq(id)).getPayload().contains("private"));
        assertThrows(IllegalArgumentException.class, () -> queries.query(new AuditRecordQuery(
                0, 1, null, null, null, null, null, null, null, null, "invalid", null)));
        TenantContext.set("unrelated");
        assertTrue(queries.findById(id).isEmpty());
        assertEquals(0, queries.query(filter).total());
        assertTrue(queries.exportRecords(filter, 1).isEmpty());
        TenantContext.clear();
        assertTrue(queries.findById(id).isEmpty());
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenant() {
        TenantContext.clear();
    }
}
