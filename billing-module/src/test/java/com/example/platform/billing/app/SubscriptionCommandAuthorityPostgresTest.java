package com.example.platform.billing.app;

import com.example.platform.billing.domain.SubscriptionCommand;
import com.example.platform.billing.domain.SubscriptionCommandResult;
import com.example.platform.billing.domain.SubscriptionCommandType;
import com.example.platform.billing.domain.SubscriptionContractRole;
import com.example.platform.billing.infrastructure.SubscriptionJdbcRepository;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubscriptionCommandAuthorityPostgresTest extends PostgresTestContainerSupport {

    private static final Instant EFFECTIVE_AT = Instant.now()
            .truncatedTo(java.time.temporal.ChronoUnit.MICROS).minusSeconds(60);
    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static SubscriptionBillingService authority;

    @BeforeAll
    static void startDatabase() {
        dataSource = createDataSource(TX_HEAVY_MAX_POOL_SIZE);
        TestConfiguration.dataSource = dataSource;
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
        jdbc = context.getBean(JdbcTemplate.class);
        authority = context.getBean(SubscriptionBillingService.class);
        assertTrue(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_indexes
                WHERE schemaname = 'billing' AND indexname = 'uq_subscription_contract_active_base'
                AND indexdef LIKE 'CREATE UNIQUE INDEX%')
                """, Boolean.class));
        assertEquals(2, jdbc.update("""
                INSERT INTO billing.subscription_plan
                    (id, plan_key, name, description, billing_interval, base_price_minor, currency_code, included_quota)
                VALUES ('basic-id', 'fixture-basic', 'Basic', '', 'MONTHLY', 1000, 'USD', '{}'),
                       ('pro-id', 'fixture-pro', 'Pro', '', 'MONTHLY', 3000, 'USD', '{}')
                """));
    }

    @AfterAll
    static void stopDatabase() {
        if (context != null) context.close();
        closeDataSource(dataSource);
    }

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM billing.subscription_command WHERE tenant_id IN ('tenant-a','tenant-b')");
        jdbc.update("DELETE FROM billing.subscription_contract WHERE tenant_id IN ('tenant-a','tenant-b','tenant-z')");
    }

    @Test
    void exactDuplicateReplaysAndDifferentPayloadFailsClosed() {
        PrincipalRef principal = principal("tenant-a", "user-a");
        SubscriptionCommand create = create(principal, "contract-a", "fixture-basic", "same-key");

        SubscriptionCommandResult first = authority.execute(create);
        SubscriptionCommandResult replay = authority.execute(create);

        assertEquals(first.commandId(), replay.commandId());
        assertEquals(first.contract(), replay.contract());
        assertEquals(1L, count("billing.subscription_contract"));
        assertEquals(1L, count("billing.subscription_command"));
        assertThrows(IllegalStateException.class,
                () -> authority.execute(create(principal, "contract-b", "fixture-pro", "same-key")));
    }

    @Test
    void staleIllegalAndCrossTenantTransitionsFailClosed() {
        PrincipalRef tenantA = principal("tenant-a", "shared-user");
        PrincipalRef tenantB = principal("tenant-b", "shared-user");
        SubscriptionCommandResult created = authority.execute(create(tenantA, "contract-a", "fixture-basic", "create-a"));

        assertNull(authority.getContract(tenantB, "contract-a"));
        assertThrows(IllegalArgumentException.class, () -> authority.execute(
                transition(tenantB, SubscriptionCommandType.CANCEL, "contract-a", null, 0, "cross-tenant")));

        SubscriptionCommandResult cancelled = authority.execute(
                transition(tenantA, SubscriptionCommandType.CANCEL, "contract-a", null,
                        created.contract().version(), "cancel-a"));
        assertEquals("CANCELLED", cancelled.contract().lifecycleState());
        assertThrows(IllegalStateException.class, () -> authority.execute(
                transition(tenantA, SubscriptionCommandType.CHANGE, "contract-a", "fixture-pro",
                        created.contract().version(), "stale-change")));
        assertThrows(IllegalStateException.class, () -> authority.execute(
                transition(tenantA, SubscriptionCommandType.CANCEL, "contract-a", null,
                        cancelled.contract().version(), "illegal-cancel")));
    }

    @Test
    void concurrentTransitionHasExactlyOneWinner() throws Exception {
        PrincipalRef principal = principal("tenant-a", "user-a");
        SubscriptionCommandResult created = authority.execute(create(principal, "contract-a", "fixture-basic", "create-a"));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    try {
                        authority.execute(transition(principal, SubscriptionCommandType.CHANGE,
                                "contract-a", "fixture-pro", created.contract().version(), "race-" + index));
                        return true;
                    } catch (IllegalStateException expected) {
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            long winners = 0;
            for (Future<Boolean> future : futures) if (future.get(30, TimeUnit.SECONDS)) winners++;
            assertEquals(1, winners);
            assertEquals(1L, authority.getContract(principal, "contract-a").version());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void baseReplacementIsAtomicAndForcedInsertFailureRollsBackPriorCancellation() {
        PrincipalRef principal = principal("tenant-a", "user-a");
        authority.execute(create(principal, "old-base", "fixture-basic", "create-old"));
        jdbc.update("""
                INSERT INTO billing.subscription_contract
                    (id, tenant_id, subject_type, subject_id, canonical_product_code, contract_role,
                     contract_state, period_start_at, period_end_at, created_at, updated_at,
                     plan_key, included_quota_used, version)
                VALUES ('collision', 'tenant-z', 'USER', 'user-z', 'fixture-basic', 'ADD_ON',
                        'ACTIVE', now(), now() + interval '30 days', now(), now(), 'fixture-basic', '{}', 0)
                """);

        assertThrows(RuntimeException.class,
                () -> authority.execute(create(principal, "collision", "fixture-pro", "replace-fails")));

        assertEquals("ACTIVE", authority.getContract(principal, "old-base").lifecycleState());
        assertEquals(1L, authority.listActiveSubscriptions(principal).stream()
                .filter(c -> c.contractRole() == SubscriptionContractRole.BASE).count());
        assertEquals(0L, jdbc.queryForObject(
                "SELECT count(*) FROM billing.subscription_command WHERE idempotency_key = 'replace-fails'", Long.class));
    }

    @Test
    void missingPlanCannotReplaceTheCurrentContractOrLeaveAClaim() {
        var owner = principal("tenant-a", "user-a");
        var existing = authority.execute(create(owner, "old-base", "fixture-basic", "create-old"));

        assertThrows(IllegalArgumentException.class,
                () -> authority.execute(create(owner, "replacement", "missing-plan", "replace-missing")));

        assertNull(authority.getPlan("missing-plan"));
        assertEquals(existing.contract(), authority.getCurrentSubscription(owner));
        assertNull(authority.getContract(owner, "replacement"));
        assertEquals(1L, count("billing.subscription_command"));
        assertEquals(existing, authority.execute(create(owner, "old-base", "fixture-basic", "create-old")));
    }

    @Test
    void successfulBaseReplacementCancelsPriorBaseInSameCommand() {
        PrincipalRef principal = principal("tenant-a", "user-a");
        authority.execute(create(principal, "old-base", "fixture-basic", "create-old"));
        SubscriptionCommandResult replacement = authority.execute(
                create(principal, "new-base", "fixture-pro", "replace-ok"));

        assertEquals("CANCELLED", authority.getContract(principal, "old-base").lifecycleState());
        assertEquals("ACTIVE", replacement.contract().lifecycleState());
        assertNotEquals("old-base", replacement.contract().contractId());
    }

    @Test
    void expiredContractIsStillReplayableButNoLongerCurrent() {
        var owner = principal("tenant-a", "user-a");
        var command = new SubscriptionCommand(SubscriptionCommandType.CREATE, owner, "expired",
                "fixture-pro", "fixture-pro", 30, SubscriptionContractRole.BASE, 0,
                "expire", "actor", "test", "trace-expired", EFFECTIVE_AT.minusSeconds(31 * 86400L));
        var first = authority.execute(command);
        assertEquals(first, authority.execute(command));
        assertNull(authority.getCurrentSubscription(owner));
        assertTrue(authority.listActiveSubscriptions(owner).isEmpty());
        assertEquals(first.contract(), authority.getContract(owner, "expired"));
        assertNull(authority.getContract(principal("tenant-a", "user-b"), "expired"));
    }

    private static SubscriptionCommand create(
            PrincipalRef principal, String contractId, String planKey, String key) {
        return new SubscriptionCommand(
                SubscriptionCommandType.CREATE, principal, contractId, planKey, planKey,
                30, SubscriptionContractRole.BASE, 0, key, "actor", "test", "trace-" + key,
                EFFECTIVE_AT);
    }

    private static SubscriptionCommand transition(
            PrincipalRef principal, SubscriptionCommandType type, String contractId,
            String planKey, long expectedVersion, String key) {
        return new SubscriptionCommand(type, principal, contractId, planKey, planKey,
                30, SubscriptionContractRole.BASE, expectedVersion, key,
                "actor", "test", "trace-" + key, EFFECTIVE_AT);
    }

    private static PrincipalRef principal(String tenant, String user) {
        return PrincipalRef.tenantScoped(tenant, PrincipalType.USER, user);
    }

    private static long count(String table) {
        assertNotNull(table);
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TestConfiguration {
        private static DataSource dataSource;

        @Bean DataSource dataSource() { return dataSource; }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean SubscriptionJdbcRepository subscriptionJdbcRepository(JdbcTemplate template) {
            return new SubscriptionJdbcRepository(template);
        }
        @Bean SubscriptionBillingService subscriptionBillingService(SubscriptionJdbcRepository repository) {
            return new SubscriptionBillingService(repository);
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
    }
}
