package com.example.platform.payment;

import com.example.platform.commerce.api.checkout.CheckoutOrderPort.Settlement;
import com.example.platform.commerce.api.checkout.CheckoutOrderPort;
import com.example.platform.commerce.app.CheckoutOrchestrator;
import com.example.platform.commerce.app.PurchaseFulfillmentPort;
import com.example.platform.payment.app.*;
import com.example.platform.payment.domain.*;
import com.example.platform.shared.commercial.*;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"platform.payment.outbox.dispatch-delay-ms=3600000"})
@ActiveProfiles({"test","preview"})
class CommercePaymentPortIntegrationTest extends PostgresTestContainerSupport {
    @Autowired
    CommercePaymentPortIntegrationTest(
            CheckoutOrderPort orders,
            CheckoutOrchestrator checkout,
            PaymentTransactionAuthority authority,
            PaymentOutboxDispatcher dispatcher,
            JdbcTemplate jdbc,
            ApplicationContext context) {
        this.orders = orders;
        this.checkout = checkout;
        this.authority = authority;
        this.dispatcher = dispatcher;
        this.jdbc = jdbc;
        this.context = context;
    }

    private final CheckoutOrderPort orders;
    private final CheckoutOrchestrator checkout;
    private final PaymentTransactionAuthority authority;
    private final PaymentOutboxDispatcher dispatcher;
    private final JdbcTemplate jdbc;
    private final ApplicationContext context;
    @MockitoSpyBean PurchaseFulfillmentPort wired;
    private PurchaseFulfillmentPort fulfillment;
    @BeforeEach void observeFulfillment() {
        fulfillment = AopTestUtils.getUltimateTargetObject(wired);
    }
    @AfterEach void clear(){TenantContext.clear();}

    @Test void subscriptionHistoryRemainsReadableWithoutCancellationOrCycleWrites() {
        var mappings = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        var routes = mappings.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream()).toList();
        assertTrue(routes.stream().anyMatch(path -> path.endsWith("/billing/subscriptions/current")));
        assertTrue(routes.stream().anyMatch(path -> path.endsWith("/billing/subscriptions/effective-quota")));
        assertFalse(routes.stream().anyMatch(path -> path.contains("/billing/cycles/")
                || path.endsWith("/billing/subscriptions/cancel")));
        assertFalse(context.containsBean("billingCycleService"));
        verifyNoInteractions(fulfillment);
    }

    @Test void onlySignedHistoricalCallbacksRemainMountedForPaymentWrites() {
        var mappings = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        var paths = mappings.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream()).toList();
        assertFalse(paths.stream().anyMatch(path -> path.equals("/api/payments") || path.startsWith("/api/payments/")));
        assertTrue(paths.contains("/api/webhooks/payments/{providerCode}"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.example.platform.payment.api.PaymentController"));
        assertFalse(context.containsBean("noopStripePaymentProvider"));
        assertFalse(context.containsBean("noopHyperswitchPaymentProvider"));
        verifyNoInteractions(fulfillment);
    }

    private InitiateCheckoutCommand historicalPayment(String id, String tenant, String actor, long amount, Instant at) {
        return new InitiateCheckoutCommand("ptx_" + id, PrincipalRef.tenantScoped(tenant, PrincipalType.USER, actor),
                null, id, "ep11-test", new Money(amount, "USD"), "pro_monthly", "https://test.invalid/success",
                null, id, "commerce", "initiate checkout", id, at);
    }

    private void seedBoundPayment(InitiateCheckoutCommand request) {
        var owner = request.principal();
        jdbc.update("""
                INSERT INTO payment.payment_transaction
                (id, tenant_id, principal_type, principal_id, checkout_session_id, provider_code,
                 provider_reference, amount_minor, currency_code, transaction_state, version, source,
                 trace_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 2, ?, ?, now(), now())
                """, request.transactionId(), owner.tenantId(), owner.principalType().name(), owner.principalId(),
                request.checkoutSessionId(), request.providerCode(), "ref-" + request.checkoutSessionId(),
                request.amount().amountMinor(), request.amount().currency(), request.source(), request.traceId());
        context.getBean(com.example.platform.payment.infrastructure.PaymentTransactionJdbcRepository.class)
                .saveCommand(owner, request.idempotencyKey(), "INITIATE", request.transactionId(), request.fingerprint(),
                        null, PaymentState.INITIATED, 1, request.source(), request.reason(), request.traceId(), request.occurredAt());
    }

    private String pending(String tenant, String actor) {
        String id = "ep11-" + UUID.randomUUID();
        jdbc.update("""
                insert into commerce.checkout_session
                    (id,checkout_session_code,tenant_id,user_id,product_id,canonical_product_code,offering_id,
                     offering_version,commercial_price_ref,commercial_price_version,amount_minor_snapshot,
                     currency_code_snapshot,session_status,created_at)
                values (?,?,?,?,'seed-product-pro','pro_monthly','seed-offer-pro',1,'price-pro',1,9999,'USD','PENDING',now())
                """, id, id, tenant, actor);
        return id;
    }

    @Test void retiredSalesPortIsAbsentAndHistoricalPaymentIdentityStillRejectsChangedPayload() {
        String id = "ep11-" + UUID.randomUUID();
        Instant at = Instant.now();
        var request = historicalPayment(id, "ep11", "actor", 9999, at);
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.example.platform.commerce.api.checkout.CheckoutPaymentPort"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.example.platform.payment.commerce.CheckoutPaymentPortAdapter"));
        assertEquals(1, context.getBeansOfType(CheckoutOrderPort.class).size());
        assertThrows(NoSuchMethodException.class, () -> PaymentProvider.class.getMethod(
                "createCheckout", InitiateCheckoutCommand.class));
        assertThrows(NoSuchMethodException.class, () -> PaymentTransactionAuthority.class.getMethod(
                "initiateCheckout", InitiateCheckoutCommand.class));
        assertThrows(IllegalStateException.class, () -> authority.readCheckoutReceipt(request));
        assertEquals(0, jdbc.queryForObject("select count(*) from payment.payment_transaction where checkout_session_id=?", Integer.class, id));
        seedBoundPayment(request);
        var first = authority.readCheckoutReceipt(request);
        assertEquals(first.transactionId(), authority.readCheckoutReceipt(request).transactionId());
        assertEquals("ref-" + id, first.providerReference());
        assertEquals(1,jdbc.queryForObject("select count(*) from payment.payment_transaction where checkout_session_id=?",Integer.class,id));
        assertEquals("actor",jdbc.queryForObject("select principal_id from payment.payment_transaction where checkout_session_id=?",String.class,id));
        assertThrows(IllegalStateException.class, () -> authority.readCheckoutReceipt(historicalPayment(id, "ep11", "actor", 10000, at)));
        assertEquals(9999,jdbc.queryForObject("select amount_minor from payment.payment_transaction where checkout_session_id=?",Long.class,id));
    }

    @Test void handoffCannotSelectAForeignCheckoutOrOverrideAnExistingTenantContext() {
        String tenant="ep11-"+UUID.randomUUID(); TenantContext.set(tenant);
        var sessionId = pending(tenant, "owner");
        assertEquals(1, checkout.getActiveSessionsCount(tenant));
        var consumer=context.getBean(PaymentSettlementProjectionPort.class);
        var wrong=new PaymentSettledEvent("event","transaction",
                PrincipalRef.tenantScoped("foreign",PrincipalType.USER,"owner"),
                "ep11-test","ref",sessionId,"trace",null,new Money(9999,"USD"));
        assertThrows(RuntimeException.class,()->consumer.onPaymentSettled(wrong));
        assertEquals(tenant,TenantContext.get());
        TenantContext.clear();
        assertThrows(IllegalArgumentException.class,()->consumer.onPaymentSettled(wrong));
        assertNull(TenantContext.get());
        assertEquals(0,jdbc.queryForObject("select count(*) from commerce.purchase_order where checkout_session_id=?",Integer.class,sessionId));
        assertEquals("owner",jdbc.queryForObject("select user_id from commerce.checkout_session where id=?",String.class,sessionId));
        verifyNoInteractions(fulfillment);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void uncertainRefundAndChangedReferencesKeepTheOutboxPending() {
        String tenant = "ep11-" + UUID.randomUUID();
        var session = pending(tenant, "actor");
        var payment = historicalPayment(session, tenant, "actor", 9999, Instant.now());
        seedBoundPayment(payment);
        String tx = payment.transactionId();
        var now = Instant.now();
        authority.applyWebhook(new ApplyWebhookCommand(payment.principal(), tx, "ep11-test",
                "evt-" + UUID.randomUUID(), "ref-" + session, "settled", 1, PaymentState.SETTLED, "digest",
                2, "test", "test", "test", now, now, true));
        jdbc.update("UPDATE payment.payment_outbox SET provider_reference='other' WHERE aggregate_id=?", tx);
        assertFalse(dispatcher.dispatchNext());
        jdbc.update("UPDATE payment.payment_outbox SET provider_reference=? WHERE aggregate_id=?", "ref-" + session, tx);
        jdbc.update("UPDATE payment.payment_transaction SET captured_amount_minor=9998 WHERE id=?", tx);
        assertFalse(dispatcher.dispatchNext());
        jdbc.update("UPDATE payment.payment_transaction SET captured_amount_minor=9999 WHERE id=?", tx);
        jdbc.update("""
                INSERT INTO payment.payment_refund
                (id,tenant_id,transaction_id,original_capture_reference,amount_minor,currency_code,
                 refund_state,idempotency_key,payload_fingerprint,source,reason,trace_id,created_at,updated_at)
                VALUES (?,?,?, ?,1,'USD','PROVIDER_CALLING','refund','fingerprint','test','test','test',now(),now())
                """, "prf-" + UUID.randomUUID(), tenant, tx, "ref-" + session);
        assertFalse(dispatcher.dispatchNext());
        verifyNoInteractions(fulfillment);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM payment.payment_outbox WHERE aggregate_id=? AND dispatched_at IS NULL", Integer.class, tx));
        jdbc.update("UPDATE payment.payment_refund SET refund_state='FAILED' WHERE transaction_id=?", tx);
        assertTrue(dispatcher.dispatchNext());
        verify(fulfillment).fulfill(argThat(command -> command.userId().equals("actor")));
    }

    @Test void durableSettlementRetriesThroughTheCommercePublicOrderPortWithoutPartialOrder() {
        String tenant="ep11-"+UUID.randomUUID();TenantContext.set(tenant);
        var sessionId = pending(tenant, "persisted-actor");
        seedBoundPayment(historicalPayment(sessionId, tenant, "persisted-actor", 9999, Instant.now()));
        var row=jdbc.queryForMap("select * from payment.payment_transaction where checkout_session_id=?",sessionId);
        Instant now=Instant.now();
        var command=new ApplyWebhookCommand(PrincipalRef.tenantScoped(tenant,PrincipalType.USER,"persisted-actor"),
                (String)row.get("id"),"ep11-test","evt-"+UUID.randomUUID(),(String)row.get("provider_reference"),"settled",1,
                PaymentState.SETTLED,"test-digest",((Number)row.get("version")).longValue(),"test","test","test",now,now,true);
        authority.applyWebhook(command);authority.applyWebhook(command);
        TenantContext.clear(); // scheduled dispatch has no HTTP/request tenant context
        doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("controlled downstream rejection");
        }).when(fulfillment).fulfill(any());
        assertThrows(IllegalStateException.class,dispatcher::dispatchNext);
        assertNull(TenantContext.get());
        assertEquals(0,jdbc.queryForObject("select count(*) from commerce.purchase_order where checkout_session_id=?",Integer.class,sessionId));
        assertEquals(1,jdbc.queryForObject("select count(*) from payment.payment_outbox where checkout_session_id=? and dispatched_at is null",Integer.class,sessionId));
        assertEquals("PENDING",jdbc.queryForObject("select session_status from commerce.checkout_session where id=?",String.class,sessionId));
        assertFulfillment(tenant, 0);
        doCallRealMethod().when(fulfillment).fulfill(any());
        assertTrue(dispatcher.dispatchNext()); assertFalse(dispatcher.dispatchNext());
        assertNull(TenantContext.get());
        assertEquals(1,jdbc.queryForObject("select count(*) from commerce.purchase_order where checkout_session_id=?",Integer.class,sessionId));
        assertEquals(0,jdbc.queryForObject("select count(*) from payment.payment_outbox where checkout_session_id=? and dispatched_at is null",Integer.class,sessionId));
        assertEquals("COMPLETED",jdbc.queryForObject("select session_status from commerce.checkout_session where id=?",String.class,sessionId));
        assertFulfillment(tenant, 1);
        verify(fulfillment,times(2)).fulfill(argThat(c->"persisted-actor".equals(c.userId())&&tenant.equals(c.tenantId())));
        clearInvocations(fulfillment);
        TenantContext.set(tenant);
        assertEquals(0, checkout.getActiveSessionsCount(tenant));
        var payer = PrincipalRef.tenantScoped(tenant, PrincipalType.USER, "persisted-actor");
        var captured = new Money(9999, "USD");
        var payment = new Settlement(sessionId, payer, null, captured);
        var prior = orders.confirmCheckout(payment);
        assertThrows(IllegalStateException.class, () -> orders.confirmCheckout(
                new Settlement(sessionId, payer, null, new Money(9998, "USD"))));
        assertEquals("CONFIRMED", prior.orderStatus());
        assertEquals(9999, prior.orderValueMinor());
        assertEquals("USD", prior.currencyCodeSnapshot());
        assertEquals("seed-offer-pro", prior.offeringId());
        assertEquals(1, prior.offeringVersion());
        assertEquals("price-pro", prior.commercialPriceReference().key());
        assertEquals(prior, orders.confirmCheckout(payment));
        assertFulfillment(tenant, 1);
        assertEquals(java.util.List.of(prior), checkout.getRecentEvents(tenant, 10));
        assertEquals(9999, checkout.getTotalRevenueForTenant(tenant));
        assertThrows(IllegalStateException.class, () -> checkout.cancelCheckout(sessionId, "persisted-actor"));
        verifyNoInteractions(fulfillment);
        TenantContext.set("foreign");
        assertThrows(IllegalArgumentException.class, () -> orders.confirmCheckout(payment));
        verifyNoInteractions(fulfillment);
    }

    private void assertFulfillment(String tenant, int expected) {
        assertEquals(expected, jdbc.queryForObject("""
                SELECT count(*) FROM billing.subscription_contract
                WHERE tenant_id=? AND subject_type='ORGANIZATION' AND subject_id=?
                  AND contract_role='BASE' AND contract_state='ACTIVE' AND plan_key='pro_monthly'
                """, Integer.class, tenant, tenant));
        assertEquals(expected, jdbc.queryForObject("""
                SELECT count(*) FROM entitlement.entitlement_grant
                WHERE tenant_id=? AND subject_type='ORGANIZATION' AND subject_id=?
                  AND source_type='COMMERCE_PURCHASE' AND bundle_code='default_features'
                  AND quota_profile_code='pro_quota' AND grant_status='ACTIVE'
                  AND expires_at=effective_at + interval '30 days'
                """, Integer.class, tenant, tenant));
        assertEquals(expected, jdbc.queryForObject("""
                SELECT count(*) FROM billing.billing_ledger_entry
                WHERE tenant_id=? AND principal_id='persisted-actor' AND reference_type='PURCHASE'
                  AND currency_code='USD' AND amount_minor=0
                """, Integer.class, tenant));
    }

    private void historicalOrder(String tenant, String session, String status, String product,
            long snapshot, String currency, Long total, String actualCurrency) {
        jdbc.update("""
                insert into commerce.purchase_order
                    (id,checkout_session_id,tenant_id,canonical_product_code,product_id,offering_id,offering_version,
                     commercial_price_ref,commercial_price_version,amount_minor_snapshot,currency_code_snapshot,
                     order_status,total_amount_minor,currency_code,created_at)
                values (?,?,?,'pro_monthly',?,'seed-offer-pro',1,'price-pro',1,?,?,?,?,?,now())
                """, "ord-" + UUID.randomUUID(), session, tenant, product, snapshot, currency, status, total, actualCurrency);
    }

    @Test void revenueOnlyAddsConfirmedAmountsOfOneCurrencyWithoutRoundingOrOverflow() {
        String tenant = "amount-" + UUID.randomUUID();
        TenantContext.set(tenant);
        historicalOrder(tenant, null, "CREATED", "seed-product-pro", 200, "JPY", 200L, "JPY");
        historicalOrder(tenant, null, "CONFIRMED", "seed-product-pro", 10, "USD", 10L, "USD");
        historicalOrder(tenant, null, "CONFIRMED", "seed-product-pro", 15, "USD", 15L, "USD");
        assertEquals(25, checkout.getTotalRevenueForTenant(tenant));
        assertThrows(IllegalArgumentException.class, () -> checkout.getRecentEvents(tenant, 0));
        assertEquals(1, checkout.getRecentEvents(tenant, 1).size());
        historicalOrder(tenant, null, "CONFIRMED", "seed-product-pro", 20, "JPY", 20L, "JPY");
        assertThrows(IllegalStateException.class, () -> checkout.getTotalRevenueForTenant(tenant));
        String large = "large-" + UUID.randomUUID();
        TenantContext.set(large);
        historicalOrder(large, null, "CONFIRMED", "seed-product-pro", Long.MAX_VALUE, "JPY", Long.MAX_VALUE, "JPY");
        assertEquals(Long.MAX_VALUE, checkout.getTotalRevenueForTenant(large));
        historicalOrder(large, null, "CONFIRMED", "seed-product-pro", 1, "JPY", 1L, "JPY");
        assertThrows(ArithmeticException.class, () -> checkout.getTotalRevenueForTenant(large));
        verifyNoInteractions(fulfillment);
    }

    @Test void inconsistentHistoryCannotProveASettlementOrTriggerNewFulfillment() {
        for (String conflict : java.util.List.of("product", "amount", "currency", "missing")) {
            String tenant = "prior-" + UUID.randomUUID();
            TenantContext.set(tenant);
            String session = pending(tenant, "owner");
            assertEquals(1, jdbc.update("""
                    update commerce.checkout_session set session_status='COMPLETED' where tenant_id=? and id=?
                    """, tenant, session));
            historicalOrder(tenant, session, "CONFIRMED",
                    conflict.equals("product") ? "seed-product-basic" : "seed-product-pro",
                    conflict.equals("amount") ? 1 : 9999, conflict.equals("currency") ? "EUR" : "USD",
                    conflict.equals("missing") ? null : 9999L, "USD");
            var payer = PrincipalRef.tenantScoped(tenant, PrincipalType.USER, "owner");
            var payment = new Settlement(session, payer, null, new Money(9999, "USD"));
            assertThrows(IllegalStateException.class, () -> orders.confirmCheckout(payment), conflict);
            if (!conflict.equals("product")) {
                assertThrows(IllegalStateException.class, () -> checkout.getTotalRevenueForTenant(tenant), conflict);
                assertThrows(IllegalStateException.class, () -> checkout.getRecentEvents(tenant, 10), conflict);
            }
            assertEquals(1, jdbc.queryForObject(
                    "select count(*) from commerce.purchase_order where checkout_session_id=?", Integer.class, session));
            assertFulfillment(tenant, 0);
        }
        verifyNoInteractions(fulfillment);
    }

    @Test void outstandingSessionsRejectUnattributedSettlementAndPreserveCancellation() {
        String tenant="ep11-"+UUID.randomUUID();
        TenantContext.set(tenant);
        var payer = PrincipalRef.tenantScoped(tenant, PrincipalType.USER, "owner");
        var captured = new Money(9999, "USD");
        String missing=pending(tenant, null);
        assertThrows(IllegalStateException.class, () -> orders.confirmCheckout(new Settlement(missing, payer, null, captured)));
        assertEquals(0,jdbc.queryForObject("select count(*) from commerce.purchase_order where checkout_session_id=?",Integer.class,missing));
        String cancelled=pending(tenant,"owner");
        assertThrows(com.example.platform.shared.web.PlatformException.class,
                () -> checkout.cancelCheckout(missing, "owner"));
        assertThrows(com.example.platform.shared.web.PlatformException.class,
                () -> checkout.cancelCheckout(cancelled, "other"));
        assertEquals(2, checkout.getActiveSessionsCount(tenant));
        assertEquals(0, checkout.getRecentEvents(tenant, 10).size());
        var receipt=checkout.cancelCheckout(cancelled, "owner");
        assertEquals(receipt, checkout.cancelCheckout(cancelled, "owner"));
        assertThrows(com.example.platform.shared.web.PlatformException.class,
                () -> checkout.cancelCheckout(cancelled, "other"));
        assertEquals(0,receipt.orderValueMinor());
        assertEquals(0,checkout.getTotalRevenueForTenant(tenant));
        assertThrows(IllegalStateException.class, () -> orders.confirmCheckout(new Settlement(cancelled, payer, null, captured)));
        assertEquals(1,checkout.getActiveSessionsCount(tenant));
        assertEquals(1,checkout.getRecentEvents(tenant,10).size());
        verifyNoInteractions(fulfillment);
    }
}
