package com.example.platform.billing.app;

import static com.example.platform.billing.ConcurrentCalls.concurrently;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.billing.domain.CreditWalletCommand;
import com.example.platform.billing.domain.CreditWalletCommandResult;
import com.example.platform.billing.infrastructure.CreditWalletJdbcRepository;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class CreditWalletAuthorityPostgresTest extends PostgresTestContainerSupport {

    private static final Instant NOW = Instant.parse("2026-08-29T10:00:00Z");
    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static CreditWalletService service;
    private static CreditWalletJdbcRepository repository;

    @BeforeAll
    static void createSchema() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        TestConfiguration.dataSource = dataSource;
        restartService();
    }

    private static void restartService() {
        if (context != null) context.close();
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
        jdbc = context.getBean(JdbcTemplate.class);
        service = context.getBean(CreditWalletService.class);
        repository = context.getBean(CreditWalletJdbcRepository.class);
    }

    @AfterAll
    static void closeDatabase() {
        if (context != null) context.close();
        closeDataSource(dataSource);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_credit_transaction ON billing.credit_transaction");
        jdbc.execute("DROP FUNCTION IF EXISTS fail_credit_transaction_for_test()");
        jdbc.execute("DROP TRIGGER IF EXISTS fail_credit_command ON billing.credit_wallet_command");
        jdbc.execute("DROP FUNCTION IF EXISTS fail_credit_command_for_test()");
        jdbc.execute("TRUNCATE billing.credit_wallet_command, billing.credit_transaction, billing.credit_reservation, billing.credit_wallet");
    }

    @Test
    void creditDebitReplayMismatchCurrencyAndInsufficientFundsAreEnforced() {
        createWallet("wallet-1", "tenant-a", "USD");
        CreditWalletCommand credit = CreditWalletCommand.credit(principal("tenant-a"), "wallet-1",
                new Money(100, "USD"), 1, "TOPUP", "topup-1", "credit",
                "credit-key", "actor", "credit", "trace", NOW);
        assertEquals(new Money(100, "USD"), service.execute(credit).wallet().balance());
        assertEquals(service.execute(credit), service.execute(credit));
        assertThrows(IllegalStateException.class, () -> service.execute(
                CreditWalletCommand.credit(principal("tenant-a"), "wallet-1",
                        new Money(99, "USD"), 1, "TOPUP", "topup-1", "different",
                        "credit-key", "actor", "credit", "trace", NOW)));
        assertThrows(IllegalStateException.class, () -> service.execute(
                CreditWalletCommand.debit(principal("tenant-a"), "wallet-1",
                        new Money(1, "EUR"), 2, "USAGE", "usage-eur", "debit",
                        "eur-key", "actor", "debit", "trace", NOW)));
        assertThrows(IllegalStateException.class, () -> service.execute(
                CreditWalletCommand.debit(principal("tenant-a"), "wallet-1",
                        new Money(101, "USD"), 2, "USAGE", "usage-big", "debit",
                        "big-key", "actor", "debit", "trace", NOW)));
        assertEquals(new Money(70, "USD"), service.execute(
                CreditWalletCommand.debit(principal("tenant-a"), "wallet-1",
                        new Money(30, "USD"), 2, "USAGE", "usage-1", "debit",
                        "debit-key", "actor", "debit", "trace", NOW)).wallet().balance());
    }

    @Test
    void reserveFinalizeReleaseAreWalletScopedReplaySafeAndRestartSafe() {
        createWallet("wallet-a", "tenant-a", "USD");
        createWallet("wallet-b", "tenant-a", "USD", "user-2");
        service.execute(CreditWalletCommand.credit(principal("tenant-a"), "wallet-a",
                new Money(100, "USD"), 1, "TOPUP", "a", "credit",
                "credit-a", "actor", "credit", "trace", NOW));
        service.execute(CreditWalletCommand.credit(principal("tenant-a", "user-2"), "wallet-b",
                new Money(100, "USD"), 1, "TOPUP", "b", "credit",
                "credit-b", "actor", "credit", "trace", NOW));
        CreditWalletCommand reserve = CreditWalletCommand.reserve(principal("tenant-a"), "wallet-a",
                "reservation-a", new Money(80, "USD"), 2, "RENDER", "job-a", "reserve",
                "reserve-a", "actor", "reserve", "trace", NOW);
        assertEquals("reservation-a", service.execute(reserve).reservationId());
        assertThrows(IllegalStateException.class, () -> service.execute(
                CreditWalletCommand.reserve(principal("tenant-a"), "wallet-a", "reservation-too-big",
                        new Money(21, "USD"), 3, "RENDER", "job-big", "reserve",
                        "reserve-big", "actor", "reserve", "trace", NOW)));

        restartService();
        CreditWalletCommandResult finalized = service.execute(CreditWalletCommand.finalizeReservation(
                principal("tenant-a"), "wallet-a", "reservation-a", new Money(70, "USD"), 3,
                "RENDER", "job-a", "finalize", "finalize-a", "actor", "finalize", "trace", NOW));
        assertEquals(new Money(30, "USD"), finalized.wallet().balance());
        assertEquals(finalized, service.execute(CreditWalletCommand.finalizeReservation(
                principal("tenant-a"), "wallet-a", "reservation-a", new Money(70, "USD"), 3,
                "RENDER", "job-a", "finalize", "finalize-a", "actor", "finalize", "trace", NOW)));

        CreditWalletCommand reserveB = CreditWalletCommand.reserve(principal("tenant-a", "user-2"),
                "wallet-b", "reservation-b", new Money(50, "USD"), 2,
                "RENDER", "job-b", "reserve", "reserve-b", "actor", "reserve", "trace", NOW);
        service.execute(reserveB);
        assertEquals("RELEASED", service.execute(CreditWalletCommand.releaseReservation(
                principal("tenant-a", "user-2"), "wallet-b", "reservation-b", 3,
                "RENDER", "job-b", "release", "release-b", "actor", "release", "trace", NOW))
                .reservationStatus());
    }

    @Test
    void aRejectedFinishLeavesTheHoldActiveAndTheAvailableBalanceUnchanged() {
        createWallet("w", "tenant-a", "USD");
        var owner = principal("tenant-a");
        service.execute(CreditWalletCommand.credit(owner, "w", new Money(100, "USD"), 1,
                "PURCHASE", "paid", "credit", "credit", "actor", "reason", "trace", NOW));
        service.execute(CreditWalletCommand.reserve(owner, "w", "hold", new Money(80, "USD"), 2,
                "USAGE", "one", "reserve", "reserve", "actor", "reason", "trace", NOW));

        assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.releaseReservation(
                owner, "w", "hold", 2, "USAGE", "one", "release", "stale", "actor", "reason", "trace", NOW)));
        for (var amount : java.util.List.of(new Money(1, "EUR"), new Money(81, "USD"))) {
            assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.finalizeReservation(
                    owner, "w", "hold", amount, 3, "USAGE", "one", "finish", "finish", "actor", "reason", "trace", NOW)));
        }
        assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.debit(
                owner, "w", new Money(21, "USD"), 3, "USAGE", "two", "debit", "debit", "actor", "reason", "trace", NOW)));
        assertEquals(80L, repository.activeReservedMinor("tenant-a", "w"));
        assertEquals(2, service.getTransactions("tenant-a", "w").size());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM billing.credit_wallet_command", Integer.class));
        var result = service.execute(CreditWalletCommand.finalizeReservation(
                owner, "w", "hold", new Money(80, "USD"), 3,
                "USAGE", "one", "finish", "finish", "actor", "reason", "trace", NOW));
        assertEquals(new Money(20, "USD"), result.wallet().balance());
        assertEquals(0L, repository.activeReservedMinor("tenant-a", "w"));
    }

    @Test
    void receiptKeepsHistoricalBalanceOnlyForTheDurableWalletOwner() {
        PrincipalRef owner = new PrincipalRef("tenant-a", PrincipalType.USER, "user-1", "ws-a", null);
        PrincipalRef other = new PrincipalRef("tenant-a", PrincipalType.USER, "user-1", "ws-b", null);
        PrincipalRef org = new PrincipalRef("tenant-a", PrincipalType.USER, "user-1", "ws-a", "org");
        var create = CreditWalletCommand.create(owner, "wallet", "USD", "create", "actor", "create", "trace", NOW);
        var receipt = service.execute(create);
        service.execute(CreditWalletCommand.credit(owner, "wallet", new Money(7, "USD"), 1,
                "TOPUP", "ref", "credit", "credit", "actor", "credit", "trace", NOW));
        restartService();
        assertEquals(receipt, service.execute(create));
        for (PrincipalRef outsider : List.of(other, principal("tenant-a"), org)) {
            assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.create(
                    outsider, "wallet", "USD", "create", "actor", "create", "trace", NOW)));
            assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.credit(
                    outsider, "wallet", new Money(7, "USD"), 1, "TOPUP", "ref", "credit",
                    "credit", "actor", "credit", "trace", NOW)));
        }
        assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.create(
                org, "new", "EUR", "org-key", "actor", "create", "trace", NOW)));
        assertEquals(7L, repository.findWalletByPrincipal(owner, "USD").orElseThrow().balanceMinor());
        assertEquals(java.util.Optional.empty(), repository.findWalletByPrincipal(org, "USD"));
        assertEquals(1, repository.findTransactions("tenant-a", "wallet").size());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM billing.credit_wallet_command", Integer.class));
    }

    @Test
    void formerDebitKeyStillReplaysItsOriginalReceiptAfterServiceRestart() {
        createWallet("w", "tenant-a", "USD");
        var owner = principal("tenant-a");
        service.execute(CreditWalletCommand.credit(owner, "w", new Money(100, "USD"), 1,
                "PURCHASE", "order", "credit", "credit-key", "actor", "credit", "trace", NOW));
        String key = "wallet:debit:tenant-a:USAGE:event";
        var debit = CreditWalletCommand.debit(owner, "w", new Money(35, "USD"), 2,
                "USAGE", "event", "usage", key, "billing", "usage", "wallet-debit", NOW);
        var receipt = service.execute(debit);
        assertEquals(new Money(65, "USD"), receipt.wallet().balance());
        restartService();
        assertEquals(receipt, service.execute(debit));
        assertThrows(IllegalStateException.class, () -> service.execute(CreditWalletCommand.debit(
                owner, "w", new Money(36, "USD"), 2,
                "USAGE", "event", "usage", key, "billing", "usage", "wallet-debit", NOW)));
        assertEquals(2, service.getTransactions("tenant-a", "w").size());
        assertEquals(receipt.wallet(), service.getWalletByTenant("tenant-a", "user-1", "USD"));
    }

    @Test
    void tenantIsolationFailsClosed() {
        createWallet("wallet-tenant", "tenant-a", "USD");
        assertThrows(IllegalStateException.class, () -> service.execute(
                CreditWalletCommand.create(principal("tenant-a"), "wallet-duplicate", "USD",
                        "different-create-key", "actor", "create", "trace", NOW)));
        assertThrows(IllegalStateException.class, () -> service.execute(
                CreditWalletCommand.credit(principal("tenant-b"), "wallet-tenant",
                        new Money(1, "USD"), 1, "TOPUP", "x", "credit",
                        "cross-tenant", "actor", "credit", "trace", NOW)));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM billing.credit_wallet WHERE tenant_id = ?", Integer.class, "tenant-b"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM billing.credit_wallet_command WHERE tenant_id = ?", Integer.class, "tenant-b"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM billing.credit_transaction WHERE tenant_id = ?", Integer.class, "tenant-b"));
    }

    @Test
    void concurrentDebitsAndReservationsNeverOverspend() throws Exception {
        createWallet("wallet-concurrent", "tenant-a", "USD");
        service.execute(CreditWalletCommand.credit(principal("tenant-a"), "wallet-concurrent",
                new Money(100, "USD"), 1, "TOPUP", "c", "credit",
                "credit-c", "actor", "credit", "trace", NOW));
        List<Outcome> debits = concurrently(2, 20, index -> attempt(() -> service.execute(
                CreditWalletCommand.debit(principal("tenant-a"), "wallet-concurrent",
                        new Money(80, "USD"), 2, "USAGE", "debit-" + index, "debit",
                        "debit-c-" + index, "actor", "debit", "trace", NOW))));
        assertEquals(1, debits.stream().filter(Outcome::success).count());
        assertEquals(20L, repository.findWalletForUpdate("tenant-a", "wallet-concurrent")
                .orElseThrow().balanceMinor());

        createWallet("wallet-reserve", "tenant-a", "USD", "user-2");
        service.execute(CreditWalletCommand.credit(principal("tenant-a", "user-2"), "wallet-reserve",
                new Money(100, "USD"), 1, "TOPUP", "r", "credit",
                "credit-r", "actor", "credit", "trace", NOW));
        List<Outcome> reserves = concurrently(2, 20, index -> attempt(() -> service.execute(
                CreditWalletCommand.reserve(principal("tenant-a", "user-2"), "wallet-reserve",
                        "reservation-" + index, new Money(80, "USD"), 2,
                        "RENDER", "job-" + index, "reserve", "reserve-c-" + index,
                        "actor", "reserve", "trace", NOW))));
        assertEquals(1, reserves.stream().filter(Outcome::success).count());
    }

    @Test
    void concurrentFinalizeExactReplayHasOneCorrectTransaction() throws Exception {
        createWallet("wallet-finalize", "tenant-a", "USD");
        service.execute(CreditWalletCommand.credit(principal("tenant-a"), "wallet-finalize",
                new Money(100, "USD"), 1, "TOPUP", "f", "credit",
                "credit-f", "actor", "credit", "trace", NOW));
        service.execute(CreditWalletCommand.reserve(principal("tenant-a"), "wallet-finalize",
                "reservation-finalize", new Money(60, "USD"), 2, "RENDER", "job-f", "reserve",
                "reserve-f", "actor", "reserve", "trace", NOW));
        CreditWalletCommand command = CreditWalletCommand.finalizeReservation(
                principal("tenant-a"), "wallet-finalize", "reservation-finalize",
                new Money(50, "USD"), 3, "RENDER", "job-f", "finalize",
                "finalize-f", "actor", "finalize", "trace", NOW);

        List<CreditWalletCommandResult> results = concurrently(10, 20, ignored -> service.execute(command));

        assertEquals(1, results.stream().distinct().count());
        assertEquals(new Money(50, "USD"), results.get(0).wallet().balance());
        assertEquals(3, repository.findTransactions("tenant-a", "wallet-finalize").size());
    }

    @Test
    void transactionAndCommandAuditFailuresRollBackWalletAndReservation() {
        createWallet("wallet-rollback", "tenant-a", "USD");
        jdbc.execute("""
                CREATE FUNCTION fail_credit_transaction_for_test() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'transaction failure'; END; $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_credit_transaction BEFORE INSERT ON billing.credit_transaction
                FOR EACH ROW EXECUTE FUNCTION fail_credit_transaction_for_test()
                """);
        assertThrows(RuntimeException.class, () -> service.execute(
                CreditWalletCommand.credit(principal("tenant-a"), "wallet-rollback",
                        new Money(100, "USD"), 1, "TOPUP", "rollback", "credit",
                        "transaction-fail", "actor", "credit", "trace", NOW)));
        assertEquals(0L, repository.findWalletForUpdate("tenant-a", "wallet-rollback")
                .orElseThrow().balanceMinor());
        jdbc.execute("DROP TRIGGER fail_credit_transaction ON billing.credit_transaction");
        jdbc.execute("DROP FUNCTION fail_credit_transaction_for_test()");

        rejectCommandReceipt();
        assertThrows(RuntimeException.class, () -> service.execute(
                CreditWalletCommand.credit(principal("tenant-a"), "wallet-rollback",
                        new Money(100, "USD"), 1, "TOPUP", "audit", "credit",
                        "audit-fail", "actor", "credit", "trace", NOW)));
        assertEquals(0L, repository.findWalletForUpdate("tenant-a", "wallet-rollback")
                .orElseThrow().balanceMinor());
        assertEquals(0, repository.findTransactions("tenant-a", "wallet-rollback").size());
    }

    @Test
    void failedReservationReceiptLeavesNoHoldAndCanRetryAfterRestart() {
        createWallet("wallet", "tenant-a", "USD");
        service.execute(CreditWalletCommand.credit(principal("tenant-a"), "wallet", new Money(100, "USD"),
                1, "TOPUP", "ref", "credit", "credit", "actor", "credit", "trace", NOW));
        var command = CreditWalletCommand.reserve(principal("tenant-a"), "wallet", "hold",
                new Money(70, "USD"), 2, "RENDER", "job", "reserve", "reserve", "actor", "reserve", "trace", NOW);
        rejectCommandReceipt();
        try {
            var failure = assertThrows(org.springframework.dao.DataAccessException.class, () -> service.execute(command));
            assertTrue(failure.getMostSpecificCause().getMessage().contains("audit failure"));
            assertEquals(100L, repository.findWalletForUpdate("tenant-a", "wallet").orElseThrow().balanceMinor());
            assertEquals(java.util.Optional.empty(), repository.findReservationForUpdate("tenant-a", "wallet", "hold"));
            assertEquals(java.util.Optional.empty(), repository.findCommand("tenant-a", "reserve"));
            assertEquals(1, repository.findTransactions("tenant-a", "wallet").size());
        } finally {
            jdbc.execute("DROP TRIGGER fail_credit_command ON billing.credit_wallet_command");
            jdbc.execute("DROP FUNCTION fail_credit_command_for_test()");
        }
        restartService();
        var receipt = service.execute(command);
        assertEquals(receipt, service.execute(command));
        assertEquals(100L, receipt.wallet().balanceMinor());
        assertEquals(70L, repository.activeReservedMinor("tenant-a", "wallet"));
        assertEquals(2, repository.findTransactions("tenant-a", "wallet").size());
        assertEquals("hold", receipt.reservationId());
    }

    private static void rejectCommandReceipt() {
        jdbc.execute("""
                CREATE FUNCTION fail_credit_command_for_test() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'audit failure'; END; $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_credit_command BEFORE INSERT ON billing.credit_wallet_command
                FOR EACH ROW EXECUTE FUNCTION fail_credit_command_for_test()
                """);
    }

    private static void createWallet(String walletId, String tenant, String currency) {
        createWallet(walletId, tenant, currency, "user-1");
    }

    private static void createWallet(String walletId, String tenant, String currency, String user) {
        service.execute(CreditWalletCommand.create(principal(tenant, user), walletId,
                currency, "create-" + walletId, "actor", "create", "trace", NOW));
    }

    private static PrincipalRef principal(String tenant) { return principal(tenant, "user-1"); }
    private static PrincipalRef principal(String tenant, String user) {
        return PrincipalRef.tenantScoped(tenant, PrincipalType.USER, user);
    }

    private static Outcome attempt(Runnable action) {
        try { action.run(); return new Outcome(true); }
        catch (IllegalStateException expected) { return new Outcome(false); }
    }

    record Outcome(boolean success) {}

    @Configuration
    @EnableTransactionManagement
    static class TestConfiguration {
        static DataSource dataSource;
        @Bean(destroyMethod = "") DataSource dataSource() { return dataSource; }
        @Bean JdbcTemplate jdbcTemplate() { return new JdbcTemplate(dataSource); }
        @Bean PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
        @Bean CreditWalletJdbcRepository repository(JdbcTemplate jdbc) {
            return new CreditWalletJdbcRepository(jdbc);
        }
        @Bean CreditWalletService service(CreditWalletJdbcRepository repository) {
            return new CreditWalletService(repository);
        }
    }
}
