package com.example.platform.commerce.infrastructure;

import com.example.platform.commerce.domain.CheckoutSession;
import com.example.platform.shared.web.TenantGuard;
import java.util.Optional;
import org.jooq.DSLContext;
import com.example.platform.typedschema.jooq.generated.commerce.tables.records.CheckoutSessionRecord;
import com.example.platform.commerce.domain.AuthorityReference;
import com.example.platform.shared.commercial.Money;

import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.commerce.tables.CheckoutSession.CHECKOUT_SESSION;


@Repository
public class CheckoutSessionRepository {

    private final DSLContext dsl;

    public CheckoutSessionRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public Optional<CheckoutSession> lockForSettlement(String id) {
        return dsl.selectFrom(CHECKOUT_SESSION)
                .where(CHECKOUT_SESSION.ID.eq(id))
                .and(CHECKOUT_SESSION.TENANT_ID.eq(TenantGuard.requireTenantId()))
                .forUpdate()
                .fetchOptional(this::mapRecord);
    }

    public void closePending(String id, String status) {
        int changed = dsl.update(CHECKOUT_SESSION)
                .set(CHECKOUT_SESSION.SESSION_STATUS, status)
                .where(CHECKOUT_SESSION.ID.eq(id))
                .and(CHECKOUT_SESSION.TENANT_ID.eq(TenantGuard.requireTenantId()))
                .and(CHECKOUT_SESSION.SESSION_STATUS.eq("PENDING"))
                .execute();
        if (changed != 1) throw new IllegalStateException("Checkout is no longer pending");
    }

    public long countActiveForTenant(String tenantId) {
        TenantGuard.assertSameTenant(tenantId);
        return dsl.fetchCount(
                dsl.selectFrom(CHECKOUT_SESSION)
                        .where(CHECKOUT_SESSION.TENANT_ID.eq(tenantId))
                        .and(CHECKOUT_SESSION.SESSION_STATUS.eq("PENDING")));
    }

    private CheckoutSession mapRecord(CheckoutSessionRecord row) {
        return new CheckoutSession(row.getId(), row.getTenantId(), row.getCanonicalProductCode(), row.getProductId(),
                row.getOfferingId(), row.getOfferingVersion(),
                new AuthorityReference(row.getCommercialPriceRef(), row.getCommercialPriceVersion()),
                new Money(row.getAmountMinorSnapshot(), row.getCurrencyCodeSnapshot()),
                row.getUserId(), row.getCartId(), row.getSessionStatus());
    }
}
