package com.example.platform.commerce.infrastructure;

import com.example.platform.commerce.domain.*;
import com.example.platform.shared.commercial.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import com.example.platform.shared.web.TenantGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Only exact, scoped reads of historical terms are required by outstanding settlements. */
@Repository
public class ProductCatalogJdbcRepository {
    private final JdbcTemplate jdbc;

    public ProductCatalogJdbcRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public CommercialOffering requireHistorical(CatalogReadScope scope, String id, long offeringVersion) {
        TenantGuard.assertSameTenant(scope.tenantId());
        return jdbc.query("""
                SELECT o.*,p.product_code,p.product_line_type,p.display_name FROM commerce.commercial_offering o JOIN commerce.commerce_product p ON p.id=o.product_id
                WHERE o.id=? AND o.offering_version=? AND (o.tenant_scope='GLOBAL' OR o.tenant_scope=?)
                """, this::mapOffering, id, offeringVersion, scope.tenantId()).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Historical offering not found"));
    }

    private CommercialOffering mapOffering(ResultSet rs, int row) throws SQLException {
        return new CommercialOffering(rs.getString("id"), rs.getString("product_id"), rs.getString("product_code"),
                ProductLineType.valueOf(rs.getString("product_line_type")), rs.getString("display_name"),
                rs.getString("offering_key"), rs.getLong("offering_version"),
                OfferingLifecycleState.valueOf(rs.getString("lifecycle_state")), rs.getLong("row_version"),
                PurchaseMode.valueOf(rs.getString("purchase_mode")), rs.getString("tenant_scope"), rs.getString("market_scope"),
                instant(rs, "valid_from"), nullableInstant(rs, "valid_to"),
                reference(rs, "entitlement_bundle_ref", "entitlement_bundle_version"),
                reference(rs, "quota_profile_ref", "quota_profile_version"),
                reference(rs, "subscription_plan_ref", "subscription_plan_version"),
                new AuthorityReference(rs.getString("commercial_price_ref"), rs.getLong("commercial_price_version")),
                new Money(rs.getLong("amount_minor_snapshot"), rs.getString("currency_code_snapshot")),
                nullableLong(rs, "credit_quantity_minor"), nullableInteger(rs, "seat_quantity"), rs.getString("seat_feature_key"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static AuthorityReference reference(ResultSet rs, String key, String version) throws SQLException {
        String value = rs.getString(key); return value == null ? null : new AuthorityReference(value, rs.getLong(version));
    }
    private static Instant instant(ResultSet rs, String name) throws SQLException { return rs.getTimestamp(name).toInstant(); }
    private static Instant nullableInstant(ResultSet rs, String name) throws SQLException { Timestamp value=rs.getTimestamp(name); return value==null?null:value.toInstant(); }
    private static Long nullableLong(ResultSet rs, String name) throws SQLException { long value=rs.getLong(name); return rs.wasNull()?null:value; }
    private static Integer nullableInteger(ResultSet rs, String name) throws SQLException { int value=rs.getInt(name); return rs.wasNull()?null:value; }
}
