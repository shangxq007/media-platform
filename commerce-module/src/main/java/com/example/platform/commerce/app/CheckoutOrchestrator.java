package com.example.platform.commerce.app;

import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.commerce.api.checkout.CheckoutOrderPort;
import com.example.platform.commerce.domain.*;
import com.example.platform.commerce.infrastructure.CheckoutSessionRepository;
import com.example.platform.commerce.infrastructure.PurchaseOrderRepository;
import com.example.platform.commerce.infrastructure.PurchaseOrderRepository.PurchaseOrderRecord;
import com.example.platform.shared.web.TenantGuard;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Existing payment outbox obligations only. Never creates a checkout or initiates payment. */
@Service
public class CheckoutOrchestrator implements CheckoutOrderPort {
    private final CommerceCatalogService catalog;
    private final CommerceCartService carts;
    private final CheckoutSessionRepository sessions;
    private final PurchaseOrderRepository orders;
    private final PurchaseFulfillmentPort fulfillment;
    private final Counter orderConfirmedCounter;
    private final Counter orderCancelledCounter;
    private final Timer checkoutDurationTimer;
    private final Timer revenueCalculationTimer;

    public CheckoutOrchestrator(CommerceCatalogService catalog, CommerceCartService carts,
            CheckoutSessionRepository sessions, PurchaseOrderRepository orders,
            PurchaseFulfillmentPort fulfillment, MeterRegistry meterRegistry) {
        this.catalog = catalog;
        this.carts = carts;
        this.sessions = sessions;
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.orderConfirmedCounter = Counter.builder("commerce.orders.confirmed")
                .description("Number of orders confirmed")
                .register(meterRegistry);
        this.orderCancelledCounter = Counter.builder("commerce.orders.cancelled")
                .description("Number of orders cancelled")
                .register(meterRegistry);
        this.checkoutDurationTimer = Timer.builder("commerce.checkout.duration")
                .description("Duration of checkout operations")
                .register(meterRegistry);
        this.revenueCalculationTimer = Timer.builder("commerce.revenue.calculation")
                .description("Duration of revenue calculation operations")
                .register(meterRegistry);
    }

    @Override
    @Transactional
    public PurchaseOrderCreatedEvent confirmCheckout(String sessionId, PrincipalRef payer,
                                                       String cartId, Money captured) {
        Timer.Sample sample = Timer.start();
        try {
            var session = lockSession(sessionId);
            if (session.userId() == null || session.userId().isBlank()
                    || !PrincipalRef.tenantScoped(session.tenantId(), PrincipalType.USER, session.userId()).equals(payer)
                    || !java.util.Objects.equals(session.cartId(), cartId)
                    || captured == null || captured.amountMinor() <= 0
                    || !session.amountSnapshot().currency().equals(captured.currency())) {
                throw new IllegalStateException("Payment does not match checkout scope");
            }
            var existing = orders.findByCheckoutSessionId(sessionId);
            if (existing.isPresent()) {
                var prior = event(session.tenantId(), existing.get());
                if (!"COMPLETED".equals(session.status()) || !prior.equals(receipt(session, prior.orderId(), "CONFIRMED", captured.amountMinor()))) {
                    throw new IllegalStateException("Conflicting settlement history");
                }
                return prior;
            }
            var offering = catalog.requireHistorical(CatalogReadScope.tenant(session.tenantId()),
                    session.offeringId(), session.offeringVersion());
            if (!session.productId().equals(offering.productId())
                    || !session.canonicalProductCode().equals(offering.productCode())
                    || !session.commercialPriceReference().equals(offering.commercialPriceReference())
                    || !session.amountSnapshot().equals(offering.priceSnapshot())) {
                throw new IllegalStateException("Checkout snapshot differs from pinned offering");
            }
            var products = session.cartId() == null ? List.of(CommerceCatalogService.project(offering))
                    : carts.resolveLines(session.cartId(), session.userId());
            Money total = new Money(0, captured.currency());
            for (var product : products) {
                total = total.add(new Money(product.priceMinor(), product.currencyCode()));
            }
            if (!total.equals(captured)) {
                throw new IllegalStateException("Captured amount differs from pinned terms");
            }
            var order = recordOrder(session, "CONFIRMED", total.amountMinor());
            for (var product : products) {
                fulfillment.fulfill(toFulfillmentCommand(order.orderId(), session.tenantId(), session.userId(), product));
            }
            orderConfirmedCounter.increment();
            return order;
        } finally {
            sample.stop(checkoutDurationTimer);
        }
    }

    @Transactional
    public PurchaseOrderCreatedEvent cancelCheckout(String sessionId) {
        var session = lockSession(sessionId);
        var existing = orders.findByCheckoutSessionId(sessionId);
        if (existing.isPresent()) {
            var prior = event(session.tenantId(), existing.get());
            if (prior.equals(receipt(session, prior.orderId(), "CANCELLED", 0))) return prior;
            throw new IllegalStateException("Conflicting checkout history");
        }
        var order = recordOrder(session, "CANCELLED", 0);
        orderCancelledCounter.increment();
        return order;
    }

    private CheckoutSession lockSession(String id) {
        var session = sessions.lockForSettlement(id)
                .orElseThrow(() -> new IllegalArgumentException("Checkout unavailable"));
        TenantGuard.assertSameTenant(session.tenantId());
        return session;
    }

    private PurchaseOrderCreatedEvent recordOrder(CheckoutSession session, String status, long amountMinor) {
        var result = receipt(session, "ord_" + java.util.UUID.randomUUID().toString().replace("-", ""), status, amountMinor);
        sessions.closePending(session.checkoutSessionId(), status.equals("CONFIRMED") ? "COMPLETED" : "CANCELLED");
        orders.save(result.orderId(), session.tenantId(), session.checkoutSessionId(), session.canonicalProductCode(),
                status, result.amountMinorSnapshot(), result.currencyCodeSnapshot(), session.productId(),
                session.offeringId(), session.offeringVersion(), session.commercialPriceReference().key(),
                session.commercialPriceReference().version());
        return result;
    }

    private static PurchaseOrderCreatedEvent receipt(CheckoutSession session, String orderId, String status, long amountMinor) {
        return new PurchaseOrderCreatedEvent(orderId, session.tenantId(), session.canonicalProductCode(), status,
                session.offeringId(), session.offeringVersion(), session.commercialPriceReference(),
                amountMinor, session.amountSnapshot().currency());
    }

    private static PurchaseOrderCreatedEvent event(String tenant, PurchaseOrderRecord record) {
        return new PurchaseOrderCreatedEvent(record.id(), tenant, record.canonicalProductCode(), record.orderStatus(),
                record.offeringId(), record.offeringVersion(),
                new AuthorityReference(record.commercialPriceRef(), record.commercialPriceVersion()),
                record.totalAmountMinor(), record.currencyCode());
    }

    public List<PurchaseOrderCreatedEvent> getRecentEvents(String tenantId, int limit) {
        TenantGuard.assertSameTenant(tenantId);
        return orders.findRecentByTenant(tenantId, limit).stream().map(order -> event(tenantId, order)).toList();
    }

    public long getTotalRevenueForTenant(String tenantId) {
        TenantGuard.assertSameTenant(tenantId);
        return revenueCalculationTimer.record(() -> orders.sumConfirmedRevenueMinor(tenantId));
    }

    public long getActiveSessionsCount(String tenantId) {
        TenantGuard.assertSameTenant(tenantId);
        return sessions.countActiveForTenant(tenantId);
    }

    private static PurchaseFulfillmentCommand toFulfillmentCommand(
            String orderId, String tenantId, String userId, CanonicalProduct product) {
        return new PurchaseFulfillmentCommand(
                orderId,
                tenantId,
                userId,
                product.productCode(),
                product.purchaseModeName(),
                product.lineType().name(),
                product.planKey(),
                product.tierKey(),
                product.bundleKey(),
                product.quotaProfileCode(),
                product.creditAmountMinor(),
                product.includedSeats(),
                product.seatFeatureKey(),
                30,
                java.time.Instant.now());
    }
}
