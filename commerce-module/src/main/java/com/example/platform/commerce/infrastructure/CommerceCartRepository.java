package com.example.platform.commerce.infrastructure;

import com.example.platform.commerce.domain.CartLineItem;
import com.example.platform.commerce.domain.CommerceCart;
import com.example.platform.shared.web.TenantGuard;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Record;
import com.example.platform.commerce.domain.AuthorityReference;

import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.commerce.tables.CommerceCart.COMMERCE_CART;
import static com.example.platform.typedschema.jooq.generated.commerce.tables.CommerceCartLine.COMMERCE_CART_LINE;


@Repository

public class CommerceCartRepository {

    private final DSLContext dsl;

    public CommerceCartRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public Optional<CommerceCart> findById(String cartId) {
        Record header = dsl.select()
                .from(COMMERCE_CART)
                .where(COMMERCE_CART.ID.eq(cartId))
                .and(tenantPredicate())
                .fetchOne();
        if (header == null) {
            return Optional.empty();
        }
        List<CartLineItem> lines = dsl.select()
                .from(COMMERCE_CART_LINE)
                .where(COMMERCE_CART_LINE.CART_ID.eq(cartId))
                .fetch(r -> new CartLineItem(r.get(COMMERCE_CART_LINE.PRODUCT_CODE, String.class),
                        r.get(COMMERCE_CART_LINE.QUANTITY, Integer.class), r.get("product_id", String.class),
                        r.get("offering_id", String.class), r.get("offering_version", Long.class),
                        new AuthorityReference(r.get("commercial_price_ref", String.class), r.get("commercial_price_version", Long.class)),
                        r.get("amount_minor_snapshot", Long.class), r.get("currency_code_snapshot", String.class)));
        return Optional.of(new CommerceCart(
                cartId,
                header.get(COMMERCE_CART.TENANT_ID, String.class),
                header.get(COMMERCE_CART.USER_ID, String.class),
                List.copyOf(lines),
                toInstant(header.get(COMMERCE_CART.CREATED_AT, LocalDateTime.class)),
                toInstant(header.get(COMMERCE_CART.UPDATED_AT, LocalDateTime.class))));
    }

    private static org.jooq.Condition tenantPredicate() {
        return COMMERCE_CART.TENANT_ID.eq(TenantGuard.requireTenantId());
    }

    private static Instant toInstant(LocalDateTime value) {
        return value != null ? value.toInstant(ZoneOffset.UTC) : Instant.now();
    }
}
