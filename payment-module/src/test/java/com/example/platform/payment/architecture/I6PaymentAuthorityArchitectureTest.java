package com.example.platform.payment.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class I6PaymentAuthorityArchitectureTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

    @Test
    void schemaDefinesCanonicalAuthorityWithoutRawPayloadColumns() throws Exception {
        String schema = Files.readString(ROOT.resolve(
                "platform-app/src/main/resources/db/migration/V1__baseline.sql"));
        String domains = Files.readString(ROOT.resolve(
                "platform-app/src/main/resources/db/migration/V2__domain_schemas.sql"));
        for (String table : List.of("payment_transaction", "payment_command", "provider_webhook_receipt",
                "payment_refund", "payment_outbox")) {
            assertTrue(schema.contains("create table " + table + " ("), table);
            assertTrue(domains.contains("ALTER TABLE public.\"" + table + "\" SET SCHEMA payment;"), table);
        }
        assertTrue(domains.contains("ALTER TABLE public.\"subscription_contract\" SET SCHEMA billing;"));
        assertFalse(schema.contains("create table payment_attempt"));
        assertFalse(schema.contains("create table provider_webhook_event"));
        String paymentSchema = schema.substring(schema.indexOf("create table payment_transaction ("),
                schema.indexOf("create table subscription_contract ("));
        assertFalse(paymentSchema.contains("request_payload"));
        assertFalse(paymentSchema.contains("response_payload"));
        assertFalse(paymentSchema.contains("raw_payload"));
    }

    @Test
    void paymentHasOneWriterNoMapBindingNoHeuristicsAndNoCommercialAuthorityImports() throws Exception {
        Path main = ROOT.resolve("payment-module/src/main/java");
        var sources = new java.util.LinkedHashMap<Path, String>();
        try (var files = Files.walk(main)) {
            for (Path path : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                sources.put(path, Files.readString(path));
            }
        }
        String all = String.join("\n", sources.values());
        assertTrue(all.contains("class PaymentTransactionAuthority"));
        assertTrue(all.contains("class PaymentTransactionJdbcRepository"));
        assertFalse(all.contains("CheckoutPaymentBindingRegistry"));
        assertFalse(all.contains("@Autowired(required = false)"));
        assertFalse(all.contains("contains(\"hs\")"));
        assertFalse(all.contains("startsWith(\"hs\")"));
        assertFalse(all.contains("findById(String"));
        assertFalse(all.contains("loadAll("));
        assertFalse(all.contains("com.example.platform.entitlement"));
        assertFalse(all.contains("com.example.platform.billing.domain.Subscription"));
        assertFalse(all.contains("RuntimeEligibility"));
        assertFalse(all.matches("(?s).*\\b(?:double|Double|float|Float)\\s+\\w*(?:amount|price|refund|capture).*"));

        List<Path> writers = sources.keySet().stream().filter(path -> {
            String source = sources.get(path);
            return source.contains("INSERT INTO payment.payment_transaction")
                    || source.contains("UPDATE payment.payment_transaction")
                    || source.contains("INSERT INTO payment.provider_webhook_receipt")
                    || source.contains("INSERT INTO payment.payment_refund")
                    || source.contains("INSERT INTO payment.payment_outbox");
        }).toList();
        assertEquals(java.util.List.of(main.resolve(
                "com/example/platform/payment/infrastructure/PaymentTransactionJdbcRepository.java")), writers);

        String authority = sources.get(main.resolve(
                "com/example/platform/payment/app/PaymentTransactionAuthority.java"));
        assertFalse(authority.contains("PaymentSettlementProjectionPort"));
    }
}
