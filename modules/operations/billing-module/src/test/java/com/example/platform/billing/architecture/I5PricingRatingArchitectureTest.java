package com.example.platform.billing.architecture;

import static com.example.platform.billing.architecture.BillingSchemaAssertions.ROOT;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.assertNoWriter;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.baseline;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.table;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;

class I5PricingRatingArchitectureTest {

    @Test
    void pricingAndRatingServicesAreAbsent() {
        var root = ROOT.resolve("modules/operations/billing-module/src/main/java/com/example/platform/billing/app");
        assertFalse(Files.exists(root.resolve("PricingRuleService.java")));
        assertFalse(Files.exists(root.resolve("RatingEngine.java")));
    }

    @Test
    void schemaUsesVersionedExactPricingAndDurableRatedUsage() throws IOException {
        String schema = baseline();
        assertTrue(schema.contains("rule_version bigint not null"));
        assertTrue(schema.contains("discount_numerator bigint"));
        assertTrue(schema.contains("discount_denominator bigint"));
        assertTrue(schema.contains("payload_fingerprint varchar(64) not null"));
        assertTrue(table(schema, "rated_usage_record")
                .contains("unique (tenant_id, billable_usage_id, pricing_rule_id, pricing_rule_version)"));
        assertTrue(table(schema, "pricing_rule").contains("rule_version bigint not null"));
        assertFalse(table(schema, "custom_pricing_rule").contains("double precision"));
        String discount = table(schema, "discount_policy");
        assertFalse(discount.contains("double precision"));
        assertTrue(discount.contains("tenant_id varchar(64) not null"));
        assertTrue(discount.contains("meter_key varchar(128) not null"));
        assertTrue(discount.contains("rule_version bigint not null"));
        assertTrue(discount.contains("currency_code varchar(3) not null"));
    }

    @Test
    void pricingAndRatingTablesHaveNoSqlWriter() throws IOException {
        assertNoWriter("pricing_rule", "custom_pricing_rule", "discount_policy");
        assertNoWriter("rated_usage_record");
    }

    @Test
    void pricingApiAndQuoteTypesAreAbsent() {
        for (String retired : List.of("PricingRuleController", "dto.CreatePricingRuleRequest",
                "dto.PricingRuleResponse", "dto.QuoteRequest", "dto.QuoteResponse")) {
            org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.billing.api." + retired));
        }
    }
}
