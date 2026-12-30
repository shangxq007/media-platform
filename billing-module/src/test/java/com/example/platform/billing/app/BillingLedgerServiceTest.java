package com.example.platform.billing.app;

import com.example.platform.billing.domain.BillingLedgerEntry;
import com.example.platform.billing.infrastructure.BillingLedgerJdbcRepository;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;

import static org.junit.jupiter.api.Assertions.*;

class BillingLedgerServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private BillingLedgerService service;

    @BeforeAll
    static void setUpDatabase() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
    }

    @org.junit.jupiter.api.AfterAll
    static void closeDatabase() {
        closeDataSource(dataSource);
    }

    private final String tenant = "ledger-" + java.util.UUID.randomUUID();
    private BillingLedgerJdbcRepository repo;

    @BeforeEach
    void setUp() {
        repo = new BillingLedgerJdbcRepository(new JdbcTemplate(dataSource));
        service = new BillingLedgerService(repo);
    }

    @Test
    void personalHistoryRequiresBothTheUserPrincipalAndCurrentWorkspace() {
        var own = service.writeEntry(tenant, null, "u1", "CHARGE", 500, "USD", "render", "personal", "personal");
        var scoped = service.writeEntry(tenant, "w1", "u1", "CHARGE", 400, "USD", "render", "shared", "shared");
        service.writeEntry(tenant, "w2", "u1", "CHARGE", 300, "USD", "render", "revoked", "revoked");
        service.writeEntry(tenant, "w1", "u2", "CHARGE", 200, "USD", "render", "other", "other");
        service.writeEntry("foreign", null, "u1", "CHARGE", 100, "USD", "render", "foreign", "foreign");
        var org = PrincipalRef.tenantScoped(tenant, PrincipalType.ORGANIZATION, "u1");
        repo.append(BillingLedgerEntry.charge("org-entry", org, new Money(1200, "USD"),
                "invoice", "org", "organization", "org-idem", java.time.Instant.now()));
        assertEquals(Set.of(own.entryId(), scoped.entryId()),
                service.personalHistory(tenant, "u1", Set.of("w1")).stream()
                        .map(BillingLedgerEntry::entryId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(List.of(own.entryId()), service.personalHistory(tenant, "u1", Set.of()).stream()
                .map(BillingLedgerEntry::entryId).toList());
        assertThrows(IllegalArgumentException.class, () -> repo.findPersonalEntries(org, Set.of()));
        assertEquals(5, service.getLedger(tenant).size());
    }

    @Test
    void shouldWriteEntry() {
        BillingLedgerEntry entry = service.writeEntry(
                tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE,
                500, "USD", "render", "job-1", "Render job charge");
        assertNotNull(entry);
        assertNotNull(entry.entryId());
        assertEquals(tenant, entry.tenantId());
        assertEquals(500, entry.amountMinor());
        assertEquals("USD", entry.currencyCode());
    }

    @Test
    void shouldGetEntry() {
        BillingLedgerEntry entry = service.writeEntry(
                tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE,
                500, "USD", "render", "job-1", "Test");
        BillingLedgerEntry found = service.getEntry(tenant, entry.entryId());
        assertNotNull(found);
        assertEquals(entry.entryId(), found.entryId());
    }

    @Test
    void shouldGetLedgerByTenant() {
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE, 500, "USD", "render", "j1", "c1");
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE, 300, "USD", "render", "j2", "c2");
        service.writeEntry("t2", "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE, 200, "USD", "render", "j3", "c3");
        List<BillingLedgerEntry> t1Ledger = service.getLedger(tenant);
        assertEquals(2, t1Ledger.size());
    }

    @Test
    void shouldGetLedgerByType() {
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE, 500, "USD", "render", "j1", "c1");
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_REFUND, 100, "USD", "render", "j2", "c2");
        List<BillingLedgerEntry> charges = service.getLedgerByTenantAndType(tenant, BillingLedgerEntry.TYPE_CHARGE);
        assertEquals(1, charges.size());
    }

    @Test
    void shouldCalculateBalance() {
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE, 500, "USD", "render", "j1", "c1");
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_CHARGE, 300, "USD", "render", "j2", "c2");
        service.writeEntry(tenant, "ws-1", "u1", BillingLedgerEntry.TYPE_REFUND, 100, "USD", "render", "j3", "c3");
        long balance = service.getBalance(tenant);
        assertEquals(700, balance);
    }

    @Test
    void shouldReturnZeroBalanceForUnknownTenant() {
        long balance = service.getBalance("nonexistent");
        assertEquals(0, balance);
    }
}
