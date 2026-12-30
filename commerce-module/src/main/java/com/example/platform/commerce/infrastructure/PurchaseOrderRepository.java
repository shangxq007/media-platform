package com.example.platform.commerce.infrastructure;

import static com.example.platform.typedschema.jooq.generated.commerce.tables.PurchaseOrder.PURCHASE_ORDER;

import com.example.platform.commerce.domain.AuthorityReference;
import com.example.platform.commerce.domain.CheckoutSession;
import com.example.platform.commerce.domain.PurchaseOrderCreatedEvent;
import com.example.platform.shared.web.TenantGuard;
import com.example.platform.typedschema.jooq.generated.commerce.tables.records.PurchaseOrderRecord;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

/** Historical tenant orders. A partial or contradictory amount cannot prove settlement. */
@Repository
public class PurchaseOrderRepository {
    private final DSLContext dsl;

    public PurchaseOrderRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void save(CheckoutSession session, PurchaseOrderCreatedEvent receipt) {
        TenantGuard.assertSameTenant(session.tenantId());
        TenantGuard.assertSameTenant(receipt.tenantId());
        var p = PURCHASE_ORDER;
        dsl.insertInto(p)
                .columns(p.ID, p.TENANT_ID, p.CHECKOUT_SESSION_ID, p.CANONICAL_PRODUCT_CODE, p.PRODUCT_ID,
                        p.OFFERING_ID, p.OFFERING_VERSION, p.COMMERCIAL_PRICE_REF, p.COMMERCIAL_PRICE_VERSION,
                        p.AMOUNT_MINOR_SNAPSHOT, p.CURRENCY_CODE_SNAPSHOT, p.ORDER_STATUS,
                        p.TOTAL_AMOUNT_MINOR, p.CURRENCY_CODE, p.CREATED_AT)
                .values(receipt.orderId(), session.tenantId(), session.checkoutSessionId(),
                        receipt.canonicalProductCode(), session.productId(), receipt.offeringId(),
                        receipt.offeringVersion(), receipt.commercialPriceReference().key(),
                        receipt.commercialPriceReference().version(), receipt.amountMinorSnapshot(),
                        receipt.currencyCodeSnapshot(), receipt.orderStatus(), receipt.amountMinorSnapshot(),
                        receipt.currencyCodeSnapshot(), LocalDateTime.now(ZoneOffset.UTC))
                .execute();
    }

    public List<PurchaseOrderCreatedEvent> findRecentByTenant(String tenantId, int limit) {
        TenantGuard.assertSameTenant(tenantId);
        var p = PURCHASE_ORDER;
        return dsl.selectFrom(p).where(p.TENANT_ID.eq(tenantId))
                .orderBy(p.CREATED_AT.desc(), p.ID.desc()).limit(limit)
                .fetch(PurchaseOrderRepository::receipt);
    }

    public long sumConfirmedRevenueMinor(String tenantId) {
        TenantGuard.assertSameTenant(tenantId);
        var p = PURCHASE_ORDER;
        var invalid = p.TOTAL_AMOUNT_MINOR.isDistinctFrom(p.AMOUNT_MINOR_SNAPSHOT)
                .or(p.CURRENCY_CODE.isDistinctFrom(p.CURRENCY_CODE_SNAPSHOT));
        var totals = dsl.select(p.CURRENCY_CODE_SNAPSHOT, DSL.sum(p.AMOUNT_MINOR_SNAPSHOT),
                        DSL.count().filterWhere(invalid))
                .from(p).where(p.TENANT_ID.eq(tenantId)).and(p.ORDER_STATUS.eq("CONFIRMED"))
                .groupBy(p.CURRENCY_CODE_SNAPSHOT).limit(2).fetch();
        if (totals.isEmpty()) return 0;
        if (totals.size() != 1 || totals.getFirst().value3() != 0) {
            throw new IllegalStateException("Revenue requires one currency and matching order snapshots");
        }
        var total = totals.getFirst();
        java.util.Currency.getInstance(total.value1());
        return total.value2().longValueExact();
    }

    public Optional<PurchaseOrderCreatedEvent> findByCheckoutSession(CheckoutSession session) {
        TenantGuard.assertSameTenant(session.tenantId());
        var p = PURCHASE_ORDER;
        return dsl.selectFrom(p).where(p.TENANT_ID.eq(session.tenantId()))
                .and(p.CHECKOUT_SESSION_ID.eq(session.checkoutSessionId()))
                .fetchOptional().map(row -> {
                    if (!session.productId().equals(row.getProductId())) {
                        throw new IllegalStateException("Order does not match checkout product");
                    }
                    return receipt(row);
                });
    }

    private static PurchaseOrderCreatedEvent receipt(PurchaseOrderRecord row) {
        if (!row.getAmountMinorSnapshot().equals(row.getTotalAmountMinor())
                || !row.getCurrencyCodeSnapshot().equals(row.getCurrencyCode())) {
            throw new IllegalStateException("Order totals differ from the recorded snapshot");
        }
        return new PurchaseOrderCreatedEvent(row.getId(), row.getTenantId(), row.getCanonicalProductCode(),
                row.getOrderStatus(), row.getOfferingId(), row.getOfferingVersion(),
                new AuthorityReference(row.getCommercialPriceRef(), row.getCommercialPriceVersion()),
                row.getAmountMinorSnapshot(), row.getCurrencyCodeSnapshot());
    }
}
