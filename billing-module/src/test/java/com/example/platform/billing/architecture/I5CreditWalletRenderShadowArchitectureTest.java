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
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class I5CreditWalletRenderShadowArchitectureTest {
    private static final Pattern FLOAT_TYPE = Pattern.compile("\\b(?:double|Double|float|Float)\\b");

    @Test
    void walletSchemaIsVersionedTenantScopedDurableAndExact() throws IOException {
        String schema = baseline();
        String wallet = table(schema, "credit_wallet");
        String transaction = table(schema, "credit_transaction");
        assertTrue(wallet.contains("version bigint not null"));
        assertTrue(wallet.contains("check (balance_minor >= 0)"));
        assertTrue(schema.contains("create unique index uq_credit_wallet_principal"));
        assertTrue(table(schema, "credit_reservation").contains("references credit_wallet(tenant_id, id)"));
        assertTrue(table(schema, "credit_wallet_command").contains("unique (tenant_id, idempotency_key)"));
        assertTrue(transaction.contains("tenant_id varchar(64) not null"));
        assertTrue(transaction.contains("idempotency_key varchar(255) not null"));
        assertSoleWriter("CreditWalletJdbcRepository", "credit_wallet", "credit_reservation",
                "credit_transaction", "credit_wallet_command");
    }

    @Test
    void walletAuthorityHasNoProcessMapUnscopedLoadOrFloatingMoney() throws IOException {
        Path service = ROOT.resolve(
                "billing-module/src/main/java/com/example/platform/billing/app/CreditWalletService.java");
        Path repository = ROOT.resolve(
                "billing-module/src/main/java/com/example/platform/billing/infrastructure/CreditWalletJdbcRepository.java");
        String source = Files.readString(service) + Files.readString(repository);
        assertFalse(source.contains("ConcurrentHashMap"));
        assertFalse(source.contains("loadAll"));
        assertFalse(FLOAT_TYPE.matcher(source).find());
    }

    @Test
    void renderOwnsNoCreditOrCommercialPriceShadow() throws IOException {
        Path billing = ROOT.resolve("render-module/src/main/java/com/example/platform/render/infrastructure/billing");
        assertFalse(Files.exists(billing.resolve("policy/CreditSystem.java")));
        assertFalse(Files.exists(billing.resolve("policy/PricingEngine.java")));
        if (Files.exists(billing)) {
            try (var paths = Files.walk(billing)) {
                for (Path path : paths.filter(value -> value.toString().endsWith(".java")).toList()) {
                    String source = Files.readString(path);
                    assertFalse(source.contains("CreditSystem"), () -> "Render credit shadow caller: " + path);
                    assertFalse(source.contains("PricingEngine"), () -> "Render price shadow caller: " + path);
                }
            }
        }
    }
}
