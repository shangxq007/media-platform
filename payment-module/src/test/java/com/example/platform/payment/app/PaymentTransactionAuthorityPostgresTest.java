package com.example.platform.payment.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.payment.domain.ApplyWebhookCommand;
import com.example.platform.payment.domain.InitiateCheckoutCommand;
import com.example.platform.payment.domain.PaymentProvider;
import com.example.platform.payment.domain.PaymentState;
import com.example.platform.payment.domain.PaymentTransaction;
import com.example.platform.payment.domain.PaymentVerificationResult;
import com.example.platform.payment.domain.ProviderCode;
import com.example.platform.payment.domain.ProviderRefundRequest;
import com.example.platform.payment.domain.ProviderRefundResult;
import com.example.platform.payment.domain.ProviderVerificationRequest;
import com.example.platform.payment.domain.RefundPaymentCommand;
import com.example.platform.payment.domain.VerifyPaymentCommand;
import com.example.platform.payment.domain.WebhookParseResult;
import com.example.platform.payment.infrastructure.PaymentTransactionJdbcRepository;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

class PaymentTransactionAuthorityPostgresTest extends PostgresTestContainerSupport {

    private static final Instant NOW = Instant.parse("2026-08-29T12:00:00Z");
    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static PaymentTransactionAuthority authority;
    private static RecordingProvider provider;

    @BeforeAll
    static void createSchema() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        TestConfiguration.dataSource = dataSource;
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
        jdbc = context.getBean(JdbcTemplate.class);
        authority = context.getBean(PaymentTransactionAuthority.class);
        provider = context.getBean(RecordingProvider.class);
    }

    @AfterAll
    static void closeDatabase() {
        if (context != null) context.close();
        closeDataSource(dataSource);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_payment_intent ON payment.payment_transaction");
        jdbc.execute("DROP TRIGGER IF EXISTS fail_payment_outbox ON payment.payment_outbox");
        jdbc.execute("DROP TRIGGER IF EXISTS fail_payment_refund_projection ON payment.payment_transaction");
        jdbc.execute("DROP FUNCTION IF EXISTS payment.fail_payment_test()");
        jdbc.execute("TRUNCATE payment.payment_refund, payment.payment_outbox, payment.provider_webhook_receipt, payment.payment_command, payment.payment_transaction");
        provider.reset();
    }

    @Test
    void checkoutIntentPrecedesProviderCallAndReplayRejectsPayloadMismatch() {
        InitiateCheckoutCommand command = checkout("tenant-a", "txn-1", "checkout-1", "checkout-key", 1000);
        assertThrows(IllegalStateException.class, () -> authority.readCheckoutReceipt(command));
        assertEquals(0, count("payment.payment_transaction"));
        PaymentTransaction first = pendingPayment(command);
        assertEquals(first, restart().readCheckoutReceipt(command));
        assertEquals(PaymentState.PENDING, first.state());
        assertThrows(IllegalStateException.class, () -> authority.readCheckoutReceipt(
                checkout("tenant-a", "txn-other", "checkout-2", "checkout-key", 999)));
        assertThrows(IllegalStateException.class, () -> authority.readCheckoutReceipt(
                checkout("tenant-b", "txn-1", "checkout-1", "checkout-key", 1000)));

        installFailureTrigger("fail_payment_intent", "payment_transaction", "BEFORE", "INSERT");
        var missing = checkout("tenant-a", "txn-fail", "checkout-fail", "fail-key", 500);
        assertThrows(RuntimeException.class, () -> pendingPayment(missing));
        assertThrows(IllegalStateException.class, () -> authority.readCheckoutReceipt(missing));
        assertEquals(1, count("payment.payment_transaction"));
        assertEquals(0, count("payment.payment_command WHERE transaction_id='txn-fail'"));
        assertEquals(0, provider.verifyCalls.get() + provider.refundCalls.get());
    }

    @Test
    void concurrentCheckoutReplayClaimsOneProviderSideEffect() throws Exception {
        var request = checkout("tenant-a", "txn-checkout-duplicate", "checkout-duplicate",
                "checkout-duplicate-key", 1000);
        var historical = seedReceipt(request, PaymentState.INITIATED);
        var result = commandForBind(historical, "stripe-ref-checkout-duplicate", "https://pay/checkout-duplicate");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { start.await(); return authority.bindProviderResult(result); });
            var other = pool.submit(() -> { start.await(); return restart().bindProviderResult(result); });
            start.countDown();
            assertEquals(first.get(10, TimeUnit.SECONDS), other.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, count("payment.payment_transaction"));
        assertEquals(1, count("payment.payment_command WHERE command_type='BIND_PROVIDER'"));
        assertEquals(PaymentState.PENDING, authority.readCheckoutReceipt(request).state());
        assertEquals(0, provider.verifyCalls.get() + provider.refundCalls.get());
    }

    @Test
    void providerFailureIsDurablyProjectedAndCannotReportCheckoutSuccess() {
        var request = checkout("tenant-a", "txn-provider-fail", "checkout-provider-fail", "provider-fail", 500);
        var failed = seedReceipt(request, PaymentState.FAILED);
        assertEquals(PaymentState.FAILED, restart().readCheckoutReceipt(request).state());
        assertThrows(IllegalStateException.class, () -> authority.bindProviderResult(
                commandForBind(failed, "other", "https://pay/other")));
        assertEquals(PaymentState.FAILED, authority.find(principal("tenant-a"), "txn-provider-fail").orElseThrow().state());
        assertEquals(0, count("payment.payment_outbox"));
        assertEquals(0, provider.verifyCalls.get() + provider.refundCalls.get());
    }

    @Test
    void providerResultExactReplayIsStableAndDifferentResultFailsClosed() {
        var transaction = seedReceipt(checkout("tenant-a", "txn-bind", "checkout-bind", "bind-key", 300),
                PaymentState.INITIATED);
        authority.bindProviderResult(commandForBind(transaction, "stripe-ref-checkout-bind", "https://pay/checkout-bind"));
        authority.bindProviderResult(commandForBind(transaction, "stripe-ref-checkout-bind", "https://pay/checkout-bind"));
        assertThrows(IllegalStateException.class, () -> authority.bindProviderResult(
                commandForBind(transaction, "different-ref", "https://pay/checkout-bind")));
    }

    @Test
    void legalTransitionsUseOptimisticCasAndTerminalStateDoesNotRegress() {
        PaymentTransaction pending = pendingPayment(
                checkout("tenant-a", "txn-state", "checkout-state", "state-key", 700));
        PaymentTransaction settled = authority.applyWebhook(webhook(
                pending, "evt-new", 20, PaymentState.SETTLED, "digest-new", pending.version()));
        assertEquals(PaymentState.SETTLED, settled.state());
        PaymentTransaction stale = authority.applyWebhook(webhook(
                settled, "evt-old", 10, PaymentState.PENDING, "digest-old", settled.version()));
        assertEquals(PaymentState.SETTLED, stale.state());
        assertThrows(IllegalStateException.class, () -> authority.verifyPayment(new VerifyPaymentCommand(
                settled.principal(), settled.transactionId(), "stripe", settled.providerReference(),
                pending.version(), "stale-verify", "api", "verify", "trace-stale", NOW)));
        assertEquals(0, provider.verifyCalls.get());
        assertEquals(1, count("payment.payment_outbox"));
    }

    private static PaymentTransactionAuthority restart() {
        return new PaymentTransactionAuthority(java.util.List.of(provider),
                new PaymentTransactionJdbcRepository(jdbc), context.getBean(PlatformTransactionManager.class));
    }

    private static VerifyPaymentCommand verify(PaymentTransaction transaction, PrincipalRef principal, String reference) {
        return new VerifyPaymentCommand(principal, transaction.transactionId(), transaction.providerCode(),
                reference, transaction.version(), "poll-" + transaction.transactionId(), "api", "verify", "trace", NOW);
    }

    @Test
    void verificationChecksScopeAndBindingBeforeLookupAndRejectsUnverifiedCapture() {
        var pending = pendingPayment(checkout("tenant-a", "txn-scope", "cs-scope", "create", 750));
        for (PrincipalRef foreign : java.util.List.of(principal("tenant-b"),
                new PrincipalRef("tenant-a", PrincipalType.USER, "user-1", "other", null))) {
            assertThrows(IllegalStateException.class, () ->
                    authority.verifyPayment(verify(pending, foreign, pending.providerReference())));
        }
        assertThrows(IllegalStateException.class, () ->
                authority.verifyPayment(verify(pending, pending.principal(), "different-reference")));
        assertEquals(0, provider.verifyCalls.get());
        provider.verified = false;
        assertThrows(IllegalStateException.class, () ->
                authority.verifyPayment(verify(pending, pending.principal(), pending.providerReference())));
        assertEquals(1, provider.verifyCalls.get());
        assertEquals(pending, authority.find(pending.principal(), pending.transactionId()).orElseThrow());
        assertEquals(0, count("payment.payment_outbox"));
        assertEquals(0, count("payment.payment_command WHERE command_type='VERIFY'"));
    }

    @Test
    void pollThenSignedConfirmationSurvivesRollbackAndRestartWithoutReissuingSettlement() {
        var pending = pendingPayment(checkout("tenant-a", "txn-poll", "cs-poll", "create", 750));
        var authorized = authority.applyWebhook(webhook(pending, "auth", 10, PaymentState.AUTHORIZED, "a", pending.version()));
        var poll = verify(authorized, authorized.principal(), authorized.providerReference());
        var captured = authority.verifyPayment(poll);
        assertEquals(PaymentState.SETTLED, captured.state());
        assertEquals(captured.amount(), captured.capturedAmount());
        assertEquals(captured, restart().verifyPayment(poll));
        assertEquals(1, provider.verifyCalls.get());
        assertEquals(0, count("payment.payment_outbox"));
        assertEquals(captured, authority.applyWebhook(webhook(captured, "stale", 9,
                PaymentState.SETTLED, "b", captured.version())));
        assertEquals(0, count("payment.payment_outbox"));
        var payment = webhook(captured, "confirm", 11, PaymentState.SETTLED, "c", captured.version());
        installFailureTrigger("fail_payment_outbox", "payment_outbox", "BEFORE", "INSERT");
        assertThrows(RuntimeException.class, () -> authority.applyWebhook(payment));
        assertEquals(captured, authority.find(captured.principal(), captured.transactionId()).orElseThrow());
        assertEquals(0, count("payment.provider_webhook_receipt WHERE event_id='confirm'"));
        assertEquals(0, count("payment.payment_outbox"));
        jdbc.execute("DROP TRIGGER fail_payment_outbox ON payment.payment_outbox");
        var confirmed = restart().applyWebhook(payment);
        assertEquals(captured.version() + 1, confirmed.version());
        assertEquals(11L, confirmed.providerEventCursor());
        assertEquals(captured.capturedAmount(), confirmed.capturedAmount());
        assertEquals(confirmed, authority.applyWebhook(payment));
        assertEquals(confirmed, authority.verifyPayment(poll));
        assertEquals(1, provider.verifyCalls.get());
        assertEquals(1, count("payment.provider_webhook_receipt WHERE event_id='confirm' AND processing_outcome='PROJECTED'"));
        assertEquals(1, count("payment.payment_outbox WHERE dispatched_at IS NULL"));
        assertEquals(confirmed, authority.applyWebhook(webhook(confirmed, "another", 12,
                PaymentState.SETTLED, "d", confirmed.version())));
        assertEquals(1, count("payment.payment_outbox"));
    }

    @Test
    void concurrentDistinctConfirmationsAfterPollingEnqueueExactlyOnce() throws Exception {
        var pending = pendingPayment(checkout("tenant-a", "txn-race", "cs-race", "create", 750));
        var capture = authority.verifyPayment(verify(pending, pending.principal(), pending.providerReference()));
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                start.await();
                return authority.applyWebhook(webhook(capture, "one", 1, PaymentState.SETTLED, "a", capture.version()));
            });
            var b = pool.submit(() -> {
                start.await();
                return restart().applyWebhook(webhook(capture, "two", 2, PaymentState.SETTLED, "b", capture.version()));
            });
            start.countDown();
            assertEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        }
        assertEquals(2, count("payment.provider_webhook_receipt"));
        assertEquals(1, count("payment.provider_webhook_receipt WHERE processing_outcome='PROJECTED'"));
        assertEquals(1, count("payment.payment_outbox"));
    }

    @Test
    void webhookExactReplayMismatchAndConcurrentDuplicateProduceOneReceiptProjectionAndOutbox() throws Exception {
        PaymentTransaction pending = pendingPayment(
                checkout("tenant-a", "txn-webhook", "checkout-webhook", "webhook-key", 800));
        ApplyWebhookCommand event = webhook(pending, "evt-concurrent", 1,
                PaymentState.SETTLED, "same-digest", pending.version());
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        var one = pool.submit(() -> { start.await(); return authority.applyWebhook(event); });
        var two = pool.submit(() -> { start.await(); return authority.applyWebhook(event); });
        start.countDown();
        assertEquals(PaymentState.SETTLED, one.get(10, TimeUnit.SECONDS).state());
        assertEquals(PaymentState.SETTLED, two.get(10, TimeUnit.SECONDS).state());
        pool.shutdownNow();
        assertEquals(1, count("payment.provider_webhook_receipt"));
        assertEquals(1, count("payment.payment_outbox"));
        assertEquals(pending.version() + 1,
                jdbc.queryForObject("SELECT version FROM payment.payment_transaction WHERE id='txn-webhook'", Long.class));
        assertThrows(IllegalStateException.class, () -> authority.applyWebhook(webhook(
                pending, "evt-concurrent", 1, PaymentState.FAILED, "different-digest", pending.version())));
    }

    @Test
    void webhookReceiptProjectionAndOutboxRollBackTogether() {
        PaymentTransaction pending = pendingPayment(
                checkout("tenant-a", "txn-rollback", "checkout-rollback", "rollback-key", 900));
        installFailureTrigger("fail_payment_outbox", "payment_outbox", "BEFORE", "INSERT");
        assertThrows(RuntimeException.class, () -> authority.applyWebhook(webhook(
                pending, "evt-rollback", 1, PaymentState.SETTLED, "digest-rollback", pending.version())));
        assertEquals(0, count("payment.provider_webhook_receipt"));
        assertEquals(PaymentState.PENDING,
                authority.find(principal("tenant-a"), "txn-rollback").orElseThrow().state());
    }

    @Test
    void durableCheckoutBindingSurvivesAuthorityRestartAndIsTenantScoped() {
        PaymentTransaction created = pendingPayment(
                checkout("tenant-a", "txn-restart", "checkout-restart", "restart-key", 100));
        PaymentTransactionAuthority restarted = restart();
        assertEquals(created.transactionId(), restarted.findByCheckout(
                principal("tenant-a"), "checkout-restart").orElseThrow().transactionId());
        assertEquals(0, restarted.findByCheckout(principal("tenant-b"), "checkout-restart").stream().count());
    }

    @Test
    void refundReplayCurrencyAndCumulativeGuardsAndProviderFailure() {
        PaymentTransaction settled = settle("txn-refund", "checkout-refund", 1000);
        RefundPaymentCommand refund = refund(settled, "refund-one", 400, "USD", settled.version());
        assertEquals(400, authority.refund(refund).refundedAmount().amountMinor());
        assertEquals(400, authority.refund(refund).refundedAmount().amountMinor());
        assertEquals(1, provider.refundCalls.get());
        assertThrows(IllegalStateException.class, () -> authority.refund(
                refund(settled, "refund-one", 401, "USD", settled.version())));
        assertThrows(IllegalArgumentException.class, () -> authority.refund(
                refund(authority.find(principal("tenant-a"), "txn-refund").orElseThrow(),
                        "refund-eur", 1, "EUR", authority.find(principal("tenant-a"), "txn-refund")
                                .orElseThrow().version())));
        PaymentTransaction current = authority.find(principal("tenant-a"), "txn-refund").orElseThrow();
        assertThrows(IllegalStateException.class, () -> authority.refund(
                refund(current, "refund-over", 601, "USD", current.version())));

        PaymentTransaction failTarget = settle("txn-refund-fail", "checkout-refund-fail", 500);
        provider.failRefund = true;
        assertThrows(IllegalStateException.class, () -> authority.refund(
                refund(failTarget, "refund-provider-fail", 200, "USD", failTarget.version())));
        assertEquals(0, authority.find(principal("tenant-a"), "txn-refund-fail")
                .orElseThrow().refundedAmount().amountMinor());
    }

    @Test
    void concurrentRefundsCannotExceedCapturedAmount() throws Exception {
        PaymentTransaction settled = settle("txn-concurrent-refund", "checkout-concurrent-refund", 1000);
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        var one = pool.submit(() -> executeRefund(start,
                refund(settled, "refund-a", 700, "USD", settled.version())));
        var two = pool.submit(() -> executeRefund(start,
                refund(settled, "refund-b", 700, "USD", settled.version())));
        start.countDown();
        int successes = (one.get(10, TimeUnit.SECONDS) ? 1 : 0) + (two.get(10, TimeUnit.SECONDS) ? 1 : 0);
        pool.shutdownNow();
        assertEquals(1, successes);
        assertEquals(700, authority.find(principal("tenant-a"), "txn-concurrent-refund")
                .orElseThrow().refundedAmount().amountMinor());
    }

    @Test
    void concurrentExactRefundDuplicateClaimsOneProviderCall() throws Exception {
        PaymentTransaction settled = settle("txn-duplicate-refund", "checkout-duplicate-refund", 1000);
        RefundPaymentCommand command = refund(settled, "refund-duplicate", 300, "USD", settled.version());
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        var one = pool.submit(() -> executeRefund(start, command));
        var two = pool.submit(() -> executeRefund(start, command));
        start.countDown();
        int successes = (one.get(10, TimeUnit.SECONDS) ? 1 : 0) + (two.get(10, TimeUnit.SECONDS) ? 1 : 0);
        pool.shutdownNow();
        org.junit.jupiter.api.Assertions.assertTrue(successes >= 1);
        assertEquals(1, provider.refundCalls.get());
        assertEquals(1, count("payment.payment_refund"));
        assertEquals(300, authority.refund(command).refundedAmount().amountMinor());
    }

    @Test
    void refundProjectionRollbackKeepsCapturedAuthorityAndRetryReusesDurableIntent() {
        PaymentTransaction settled = settle("txn-refund-rollback", "checkout-refund-rollback", 500);
        RefundPaymentCommand command = refund(settled, "refund-rollback", 200, "USD", settled.version());
        installFailureTrigger("fail_payment_refund_projection", "payment_transaction", "BEFORE", "UPDATE");
        assertThrows(RuntimeException.class, () -> authority.refund(command));
        assertEquals(0, authority.find(principal("tenant-a"), "txn-refund-rollback")
                .orElseThrow().refundedAmount().amountMinor());
        assertEquals("PROVIDER_CALLING", jdbc.queryForObject(
                "SELECT refund_state FROM payment.payment_refund WHERE idempotency_key='refund-rollback'", String.class));
        assertEquals("refund-ref-refund-rollback", jdbc.queryForObject(
                "SELECT provider_refund_reference FROM payment.payment_refund WHERE idempotency_key='refund-rollback'", String.class));
        assertEquals(1, provider.refundCalls.get());
        jdbc.execute("DROP TRIGGER fail_payment_refund_projection ON payment.payment_transaction");
        var recovered = new PaymentTransactionAuthority(java.util.List.of(), new PaymentTransactionJdbcRepository(jdbc),
                context.getBean(PlatformTransactionManager.class));
        assertThrows(IllegalStateException.class, () -> authority.refund(
                refund(settled, "competing", 100, "USD", settled.version())));
        var result = recovered.refund(command);
        assertEquals(200, result.refundedAmount().amountMinor());
        assertEquals(result, restart().refund(command));
        assertEquals(1, provider.refundCalls.get());
        assertEquals(1, count("payment.payment_refund WHERE refund_state='SUCCEEDED'"));
        assertEquals(1, count("payment.payment_command WHERE command_type='REFUND'"));
    }

    @Test
    void lostReplyAndLegacyFailureRequireReconciliationEvenUnderANewKey() {
        var settled = settle("txn-unknown", "checkout-unknown", 500);
        var command = refund(settled, "lost", 200, "USD", settled.version());
        provider.failRefund = true;
        assertThrows(IllegalStateException.class, () -> authority.refund(command));
        provider.failRefund = false;
        assertEquals(1, count("payment.payment_refund WHERE refund_state='PROVIDER_CALLING' AND provider_refund_reference IS NULL"));
        assertThrows(IllegalStateException.class, () -> restart().refund(command));
        assertThrows(IllegalStateException.class, () -> authority.refund(
                refund(settled, "different", 100, "USD", settled.version())));
        // Earlier writers used FAILED for both unknown replies and local projection failures.
        jdbc.update("UPDATE payment.payment_refund SET refund_state='FAILED' WHERE idempotency_key='lost'");
        assertThrows(IllegalStateException.class, () -> restart().refund(command));
        assertThrows(IllegalStateException.class, () -> authority.refund(
                refund(settled, "different", 100, "USD", settled.version())));
        assertEquals(1, count("payment.payment_refund WHERE refund_state='FAILED'"));
        assertEquals(1, provider.refundCalls.get());
        assertEquals(settled, authority.find(settled.principal(), settled.transactionId()).orElseThrow());
    }

    @Test
    void pendingProviderResponseAndAcknowledgementWriteFailureCannotReleaseOrRepeatAClaim() {
        var first = settle("txn-pending", "checkout-pending", 500);
        var command = refund(first, "not-complete", 200, "USD", first.version());
        provider.pendingRefund = true;
        assertThrows(IllegalStateException.class, () -> authority.refund(command));
        provider.pendingRefund = false;
        assertThrows(IllegalStateException.class, () -> restart().refund(command));
        assertEquals(1, provider.refundCalls.get());
        var other = settle("txn-write", "checkout-write", 500);
        var second = refund(other, "lost-ack", 200, "USD", other.version());
        installFailureTrigger("fail_refund_ack", "payment_refund", "BEFORE", "UPDATE");
        try {
            assertThrows(org.springframework.dao.DataAccessException.class, () -> authority.refund(second));
        } finally {
            jdbc.execute("DROP TRIGGER fail_refund_ack ON payment.payment_refund");
        }
        assertThrows(IllegalStateException.class, () -> restart().refund(second));
        assertEquals(2, provider.refundCalls.get());
        assertEquals(2, count("payment.payment_refund WHERE refund_state='PROVIDER_CALLING' AND provider_refund_reference IS NULL"));
        assertEquals(0, count("payment.payment_transaction WHERE refunded_amount_minor <> 0"));
    }

    @Test
    void refundReplaysTheOriginalReceiptAfterAnotherPartialRefundAndRejectsAmbientRollback() {
        var payment = settle("txn-two", "checkout-two", 500);
        var command = refund(payment, "partial-a", 200, "USD", payment.version());
        var tx = new org.springframework.transaction.support.TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> {
            assertThrows(IllegalStateException.class, () -> authority.refund(command));
            status.setRollbackOnly();
        });
        assertEquals(0, provider.refundCalls.get());
        assertEquals(0, count("payment.payment_refund"));
        var first = authority.refund(command);
        var second = authority.refund(refund(payment, "partial-b", 300, "USD", first.transactionVersion()));
        assertEquals(PaymentState.REFUNDED, second.transactionState());
        assertEquals(500, second.refundedAmount().amountMinor());
        assertEquals(PaymentState.PARTIALLY_REFUNDED, first.transactionState());
        assertEquals(first, restart().refund(command));
        assertEquals(2, provider.refundCalls.get());
    }

    @Test
    void tenantAndFullPrincipalScopeAreMandatoryForReadsAndMutations() {
        PaymentTransaction created = pendingPayment(
                checkout("tenant-a", "txn-isolation", "checkout-isolation", "isolation-key", 100));
        assertEquals(0, authority.find(principal("tenant-b"), created.transactionId()).stream().count());
        PrincipalRef otherWorkspace = new PrincipalRef("tenant-a", PrincipalType.USER,
                "user-1", "workspace-other", null);
        assertEquals(0, authority.find(otherWorkspace, created.transactionId()).stream().count());
        assertThrows(IllegalStateException.class, () -> authority.applyWebhook(new ApplyWebhookCommand(
                otherWorkspace, created.transactionId(), "stripe", "evt-scope", created.providerReference(),
                "payment.succeeded", 1, PaymentState.SETTLED, "digest-scope", created.version(),
                "webhook", "provider event", "trace-scope", NOW, NOW, true)));
    }

    private static boolean executeRefund(CountDownLatch start, RefundPaymentCommand command) throws Exception {
        start.await();
        try { authority.refund(command); return true; }
        catch (IllegalStateException expected) { return false; }
    }

    private static PaymentTransaction seedReceipt(InitiateCheckoutCommand request, PaymentState state) {
        var owner = request.principal();
        jdbc.update("""
                INSERT INTO payment.payment_transaction
                (id, tenant_id, principal_type, principal_id, workspace_id, order_id, checkout_session_id,
                 provider_code, amount_minor, currency_code, transaction_state, version, source, trace_id,
                 created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, now(), now())
                """, request.transactionId(), owner.tenantId(), owner.principalType().name(), owner.principalId(),
                owner.workspaceId(), request.orderId(), request.checkoutSessionId(), request.providerCode(),
                request.amount().amountMinor(), request.amount().currency(), state.name(), request.source(), request.traceId());
        context.getBean(PaymentTransactionJdbcRepository.class).saveCommand(owner, request.idempotencyKey(),
                "INITIATE", request.transactionId(), request.fingerprint(), null, PaymentState.INITIATED, 1,
                request.source(), request.reason(), request.traceId(), request.occurredAt());
        return authority.readCheckoutReceipt(request);
    }

    private static PaymentTransaction pendingPayment(InitiateCheckoutCommand request) {
        var initial = seedReceipt(request, PaymentState.INITIATED);
        return authority.bindProviderResult(commandForBind(initial, "stripe-ref-" + request.checkoutSessionId(),
                "https://pay/" + request.checkoutSessionId()));
    }

    private static PaymentTransaction settle(String transactionId, String checkoutId, long amount) {
        PaymentTransaction pending = pendingPayment(
                checkout("tenant-a", transactionId, checkoutId, "key-" + transactionId, amount));
        return authority.applyWebhook(webhook(pending, "evt-" + transactionId, 1,
                PaymentState.SETTLED, "digest-" + transactionId, pending.version()));
    }

    private static InitiateCheckoutCommand checkout(
            String tenant, String transactionId, String checkoutId, String key, long amount) {
        return new InitiateCheckoutCommand(transactionId, principal(tenant), "order-" + checkoutId,
                checkoutId, "stripe", new Money(amount, "USD"), "product-ref",
                "https://ok", "https://cancel", key, "commerce", "checkout",
                "trace-" + checkoutId, NOW);
    }

    private static com.example.platform.payment.domain.BindProviderResultCommand commandForBind(
            PaymentTransaction transaction, String providerReference, String redirectUrl) {
        return new com.example.platform.payment.domain.BindProviderResultCommand(
                transaction.principal(), transaction.transactionId(), "stripe", providerReference,
                redirectUrl, PaymentState.PENDING, transaction.version(),
                "bind:" + transaction.transactionId(), "provider", "bind result",
                transaction.traceId(), NOW);
    }

    private static ApplyWebhookCommand webhook(PaymentTransaction transaction, String eventId,
                                                long cursor, PaymentState state, String digest,
                                                long expectedVersion) {
        return new ApplyWebhookCommand(transaction.principal(), transaction.transactionId(), "stripe",
                eventId, transaction.providerReference(), "payment.succeeded", cursor, state, digest,
                expectedVersion, "webhook", "provider event", "trace-webhook", NOW, NOW, true);
    }

    private static RefundPaymentCommand refund(PaymentTransaction transaction, String key,
                                                long amount, String currency, long version) {
        return new RefundPaymentCommand(transaction.principal(), transaction.transactionId(),
                transaction.providerReference(), new Money(amount, currency), version, key,
                "api", "customer refund", "trace-refund", NOW);
    }

    private static PrincipalRef principal(String tenant) {
        return new PrincipalRef(tenant, PrincipalType.USER, "user-1", "workspace-1", null);
    }

    private static int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static void installFailureTrigger(String trigger, String table, String timing, String operation) {
        jdbc.execute("CREATE OR REPLACE FUNCTION payment.fail_payment_test() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'forced'; END $$");
        jdbc.execute("CREATE TRIGGER " + trigger + " " + timing + " " + operation + " ON payment." + table
                + " FOR EACH ROW EXECUTE FUNCTION payment.fail_payment_test()");
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfiguration {
        static DataSource dataSource;
        @Bean DataSource dataSource() { return dataSource; }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean PaymentTransactionJdbcRepository repository(JdbcTemplate jdbc) {
            return new PaymentTransactionJdbcRepository(jdbc);
        }
        @Bean RecordingProvider provider() { return new RecordingProvider(); }
        @Bean PaymentTransactionAuthority authority(RecordingProvider provider,
                PaymentTransactionJdbcRepository repository, PlatformTransactionManager transactions) {
            return new PaymentTransactionAuthority(java.util.List.of(provider), repository, transactions);
        }
    }

    static final class RecordingProvider implements PaymentProvider {
        final AtomicInteger verifyCalls = new AtomicInteger();
        final AtomicInteger refundCalls = new AtomicInteger();
        volatile boolean failRefund;
        volatile boolean pendingRefund;

        volatile boolean verified;

        void reset() {
            verifyCalls.set(0);
            refundCalls.set(0);
            failRefund = false;
            pendingRefund = false;
            verified = true;
        }
        @Override public ProviderCode code() { return new ProviderCode("stripe"); }
        @Override public PaymentVerificationResult verifyPayment(ProviderVerificationRequest command) {
            verifyCalls.incrementAndGet();
            return new PaymentVerificationResult(verified, "succeeded", PaymentState.SETTLED);
        }
        @Override public ProviderRefundResult refund(ProviderRefundRequest command) {
            refundCalls.incrementAndGet();
            if (failRefund) throw new IllegalStateException("provider refund failed");
            if (pendingRefund) return new ProviderRefundResult(false, "pending-ref", "pending");
            return new ProviderRefundResult(true, "refund-ref-" + command.idempotencyKey(), "succeeded");
        }
        @Override public WebhookParseResult parseWebhook(Map<String, String> headers, String body) {
            throw new UnsupportedOperationException();
        }
    }
}
