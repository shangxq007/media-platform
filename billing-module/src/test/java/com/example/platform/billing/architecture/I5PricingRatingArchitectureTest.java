package com.example.platform.billing.architecture;

import static com.example.platform.billing.architecture.BillingSchemaAssertions.ROOT;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.assertSoleWriter;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.baseline;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.table;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class I5PricingRatingArchitectureTest {

    private static final Pattern FLOAT_TYPE = Pattern.compile("\\b(?:double|Double|float|Float)\\b");

    @Test
    void pricingRatingAuthorityHasNoProcessMapOrFloatingCommercialTypes() throws IOException {
        List<Path> roots = List.of(
                ROOT.resolve("billing-module/src/main/java/com/example/platform/billing/app"),
                ROOT.resolve("billing-module/src/main/java/com/example/platform/billing/domain"),
                ROOT.resolve("billing-module/src/main/java/com/example/platform/billing/api/dto"),
                ROOT.resolve("billing-module/src/main/java/com/example/platform/billing/infrastructure"));
        List<String> commercialNames = List.of("Pricing", "Price", "Discount", "Rating", "RatedUsage");
        for (Path root : roots) {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.filter(value -> value.toString().endsWith(".java")).toList()) {
                    if (commercialNames.stream().noneMatch(name -> path.getFileName().toString().contains(name))) continue;
                    String source = Files.readString(path);
                    assertFalse(FLOAT_TYPE.matcher(source).find(), () -> "floating commercial type: " + path);
                    assertFalse(source.contains("ConcurrentHashMap"), () -> "process pricing/rating map: " + path);
                    assertFalse(source.contains("Math.round"), () -> "manual floating rounding: " + path);
                }
            }
        }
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
    void eachPricingAndRatingTableHasOneSqlWriter() throws IOException {
        assertSoleWriter("CommercialPricingJdbcRepository", "pricing_rule", "custom_pricing_rule", "discount_policy");
        assertSoleWriter("RatedUsageJdbcRepository", "rated_usage_record");
    }

    @Test
    void pricingApiCarriesStableRuleVersionAndDoesNotDefaultUnknownModels() throws ReflectiveOperationException {
        for (Class<?> dto : List.of(com.example.platform.billing.api.dto.QuoteRequest.class,
                com.example.platform.billing.api.dto.QuoteResponse.class)) {
            assertTrue(dto.getMethod("pricingRuleVersion").getReturnType() == long.class);
        }
        assertTrue(com.example.platform.billing.domain.PricingRule.class
                .getMethod("version").getReturnType() == long.class);
        for (String retired : List.of("PricingRuleController", "dto.CreatePricingRuleRequest",
                "dto.PricingRuleResponse")) {
            org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.billing.api." + retired));
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> com.example.platform.billing.domain.PricingModel.valueOf("UNKNOWN"));
    }
}
