package com.example.platform.commerce.architecture;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import org.junit.jupiter.api.Test;

class I7ProductCatalogArchitectureTest {
    private static final Path ROOT = repositoryRoot();

    @Test void historicalCatalogHasNoWriterOrProcessLocalAuthority() throws Exception {
        String main = readTree(ROOT.resolve("commerce-module/src/main/java"));
        assertFalse(hasCatalogWriter(main));
        assertTrue(hasCatalogWriter("INSERT INTO commerce.commercial_offering(id) VALUES (?)"));
        assertTrue(hasCatalogWriter("update commerce.commerce_product set version = 1"));
        assertTrue(hasCatalogWriter("DELETE FROM provider_product_mapping"));
        assertTrue(hasCatalogWriter("dsl.update(PRODUCT_CATALOG_COMMAND)"));
        assertTrue(main.contains("o.offering_version=?"));
        assertFalse(main.contains("private final List<CanonicalProduct> products"));
        assertFalse(main.contains("enterprise_monthly\".equals"));
    }

    @Test void commerceHasNoFloatingMoneyExecutionCostH1OrPlanCapabilitySemantics() throws Exception {
        String main = readTree(ROOT.resolve("commerce-module/src/main/java"));
        assertFalse(main.matches("(?s).*\\b(?:double|Double|float|Float)\\s+\\w*(?:amount|price|cost|credit|balance).*"));
        assertFalse(main.contains("ExecutionCost"));
        assertFalse(main.contains("com.example.platform.execution.compatibility"));
        assertFalse(main.contains("com.example.platform.workerfabric"));
        assertFalse(main.contains("ProTimeline") || main.contains("EnterpriseRenderGraph") || main.contains("Capability.proOnly"));
    }

    @Test void v1AndSnapshotsExposeVersionedAuthorityFields() throws Exception {
        String schema = Files.readString(ROOT.resolve("platform-app/src/main/resources/db/migration/V1__baseline.sql"));
        String relocation = Files.readString(ROOT.resolve("platform-app/src/main/resources/db/migration/V2__domain_schemas.sql"));
        for (String table : new String[]{"commerce_product", "commercial_offering", "provider_product_mapping", "product_catalog_command"}) {
            assertTrue(relocation.contains("ALTER TABLE public.\"" + table + "\" SET SCHEMA commerce;"), table);
        }
        for (String token : new String[]{"create table commercial_offering", "create table product_catalog_command",
                "offering_version", "commercial_price_ref", "amount_minor_snapshot", "currency_code_snapshot",
                "tenant_scope", "market_scope", "payload_fingerprint"}) assertTrue(schema.contains(token), token);
    }

    private static Path repositoryRoot() {
        Path candidate = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (candidate != null && !(Files.isRegularFile(candidate.resolve("settings.gradle.kts"))
                && Files.isDirectory(candidate.resolve("commerce-module")))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) throw new IllegalStateException("repository root not found");
        return candidate;
    }

    private static String readTree(Path root) throws Exception {
        StringBuilder out = new StringBuilder();
        try (var paths = Files.walk(root)) {
            for (Path p : paths.filter(p -> p.toString().endsWith(".java")).sorted().toList()) out.append(Files.readString(p));
        }
        return out.toString();
    }
    private static boolean hasCatalogWriter(String source) {
        return java.util.regex.Pattern.compile(
                "(?i)(?:\\b(?:insert\\s+into|update|delete\\s+from|truncate(?:\\s+table)?)\\s+(?:commerce\\.)?"
                + "|\\.(?:insertInto|update|deleteFrom)\\s*\\(\\s*(?:[\\w.]*\\.)?)"
                + "(?:commerce_product|commercial_offering|product_catalog_command|provider_product_mapping)\\b")
                .matcher(source).find();
    }
}
