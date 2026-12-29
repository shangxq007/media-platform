package com.example.platform.billing.architecture;

import static com.example.platform.billing.architecture.BillingSchemaAssertions.ROOT;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.assertSoleWriter;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.baseline;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Set;
import org.junit.jupiter.api.Test;

class I5InvoiceLedgerArchitectureTest {

    @Test
    void invoiceAndLedgerSchemaAreTenantScopedVersionedExactAndIdempotent() throws IOException {
        String schema = baseline();
        String invoice = table(schema, "billing_invoice");
        String lines = table(schema, "invoice_line_item");
        String ledger = table(schema, "billing_ledger_entry");
        assertTrue(invoice.contains("tenant_id varchar(64) not null"));
        assertTrue(invoice.contains("version bigint not null"));
        assertTrue(table(schema, "billing_invoice_command").contains("unique (tenant_id, idempotency_key)"));
        assertTrue(lines.contains("rated_usage_id varchar(64)"));
        assertTrue(lines.contains("quantity_base_units bigint not null"));
        assertFalse(lines.contains("double precision"));
        assertTrue(ledger.contains("idempotency_key varchar(255) not null"));
        assertTrue(ledger.contains("payload_fingerprint varchar(64) not null"));
        assertTrue(ledger.contains("unique (tenant_id, reference_type, reference_id, entry_type)"));
        assertTrue(ledger.contains("check (entry_type in"));
        assertTrue(ledger.contains("entry_type = 'ADJUSTMENT' or amount_minor >= 0"));
    }

    @Test
    void writerDetectionSeparatesCommandFromInvoiceAndIncludesQualifiedAndDslWrites() {
        assertEquals(Set.of("billing_invoice_command"), BillingSchemaAssertions.writtenTables(
                "insert into billing.billing_invoice_command (id) values (?)"));
        assertEquals(Set.of("billing_invoice", "credit_wallet", "invoice_line_item", "billing_ledger_entry"),
                BillingSchemaAssertions.writtenTables("""
                        UPDATE "billing"."billing_invoice" SET version = ?
                        delete from credit_wallet WHERE id = ?
                        dsl.insertInto(Tables.INVOICE_LINE_ITEM)
                        dsl.update(BILLING_LEDGER_ENTRY)
                        """));
    }

    @Test
    void invoiceAndLedgerHaveOneWriterAndNoUnscopedLoadAll() throws IOException {
        assertSoleWriter("BillingInvoiceRepository", "billing_invoice", "invoice_line_item", "billing_invoice_command");
        assertSoleWriter("BillingLedgerJdbcRepository", "billing_ledger_entry");
        String ledgerRepository = Files.readString(ROOT.resolve(
                "billing-module/src/main/java/com/example/platform/billing/infrastructure/BillingLedgerJdbcRepository.java"));
        String invoiceRepository = Files.readString(ROOT.resolve(
                "billing-module/src/main/java/com/example/platform/billing/infrastructure/BillingInvoiceRepository.java"));
        assertFalse(ledgerRepository.contains("loadAll"));
        assertFalse(invoiceRepository.contains("findById("));
        assertFalse(invoiceRepository.contains("findByContractId("));
    }
}
