package com.example.platform.commerce.infrastructure;

import com.example.platform.commerce.domain.CheckoutSession;
import com.example.platform.shared.web.TenantGuard;
import java.util.Optional;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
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
                .and(tenantPredicate())
                .forUpdate()
                .fetchOptional(this::mapRecord);
    }

    public void closePending(String id, String status) {
        int changed = dsl.update(CHECKOUT_SESSION)
                .set(CHECKOUT_SESSION.SESSION_STATUS, status)
                .where(CHECKOUT_SESSION.ID.eq(id))
                .and(tenantPredicate())
                .and(CHECKOUT_SESSION.SESSION_STATUS.eq("PENDING"))
                .execute();
        if (changed != 1) throw new IllegalStateException("Checkout is no longer pending");
    }

    public long countActiveForTenant(String tenantId) {
        String effectiveTenant = TenantGuard.tenantOrDefault(tenantId);
        return dsl.fetchCount(
                dsl.selectFrom(CHECKOUT_SESSION)
                        .where(CHECKOUT_SESSION.TENANT_ID.eq(effectiveTenant))
                        .and(CHECKOUT_SESSION.SESSION_STATUS.eq("PENDING")));
    }

    private CheckoutSession mapRecord(Record record) {
        return new CheckoutSession(
                record.get(CHECKOUT_SESSION.ID, String.class),
                record.get(CHECKOUT_SESSION.TENANT_ID, String.class),
                record.get("canonical_product_code", String.class),
                record.get("product_id", String.class), record.get("offering_id", String.class),
                record.get("offering_version", Long.class),
                new AuthorityReference(record.get("commercial_price_ref", String.class), record.get("commercial_price_version", Long.class)),
                new Money(record.get("amount_minor_snapshot", Long.class), record.get("currency_code_snapshot", String.class)),
                record.get(CHECKOUT_SESSION.USER_ID),
                record.get(CHECKOUT_SESSION.CART_ID),
                record.get(CHECKOUT_SESSION.SESSION_STATUS));
    }

    private static Condition tenantPredicate() {
        return CHECKOUT_SESSION.TENANT_ID.eq(TenantGuard.requireTenantId());
    }
}
