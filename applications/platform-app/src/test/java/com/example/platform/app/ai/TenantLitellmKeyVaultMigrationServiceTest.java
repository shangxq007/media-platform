package com.example.platform.app.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.platform.secrets.api.port.SecretRefRegistryPort;
import com.example.platform.secrets.api.port.SecretResolver;
import com.example.platform.secrets.api.port.SecretsConfigPort;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.OffsetDateTime;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

class TenantLitellmKeyVaultMigrationServiceTest extends PostgresTestContainerSupport {

    private TenantLitellmKeyVaultMigrationService migrationService;
    private TenantLitellmKeyCredentialService credentialService;
    private SecretResolver secretResolver;
    private DSLContext dsl;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource();
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setUrl(jdbcUrl());
        ds.setUsername(username());
        ds.setPassword(password());
        jdbc = new JdbcTemplate(ds);
        
        jdbc.execute("CREATE TABLE IF NOT EXISTS infrastructure.tenant_litellm_virtual_key ("
                + "tenant_id VARCHAR(64) PRIMARY KEY,"
                + "virtual_key VARCHAR(512),"
                + "vault_ref VARCHAR(512),"
                + "key_alias VARCHAR(128),"
                + "enabled BOOLEAN NOT NULL,"
                + "created_at TIMESTAMP NOT NULL,"
                + "updated_at TIMESTAMP NOT NULL)");
        
        // Clean up any existing data
        jdbc.execute("DELETE FROM infrastructure.tenant_litellm_virtual_key");

        dsl = DSL.using(ds, org.jooq.SQLDialect.POSTGRES);
        
        OffsetDateTime now = OffsetDateTime.now();
        dsl.insertInto(DSL.table("infrastructure.tenant_litellm_virtual_key"))
                .columns(
                        DSL.field("tenant_id"),
                        DSL.field("virtual_key"),
                        DSL.field("vault_ref"),
                        DSL.field("key_alias"),
                        DSL.field("enabled"),
                        DSL.field("created_at"),
                        DSL.field("updated_at"))
                .values("ten-inline", "sk-inline", null, "alias", true, now, now)
                .execute();

        secretResolver = mock(SecretResolver.class);
        when(secretResolver.storeCredentialMap(eq("ai-litellm"), eq("tenants/ten-inline/litellm"), any()))
                .thenReturn("vault:secret/data/platform/ai-litellm/tenants/ten-inline/litellm");

        SecretsConfigPort secretsConfig = mock(SecretsConfigPort.class);
        when(secretsConfig.vaultEnabled()).thenReturn(true);
        when(secretsConfig.inlineCredentialsEnabled()).thenReturn(false);
        credentialService = new TenantLitellmKeyCredentialService(
                secretResolver, mock(SecretRefRegistryPort.class), secretsConfig);
        ReflectionTestUtils.setField(credentialService, "tenantKeysVaultBacked", true);

        migrationService = new TenantLitellmKeyVaultMigrationService(
                new TenantLitellmKeyRepository(dsl), credentialService);
    }

    @Test
    void migrationFailureWithUnknownOutcomeDoesNotExposeDetailsOrEraseSource() {
        org.mockito.Mockito.doThrow(new IllegalStateException("private-marker")).when(secretResolver)
                .storeCredentialMap(eq("ai-litellm"), eq("tenants/ten-inline/litellm"), any());
        var report = migrationService.migrateInlineKeysToVault(false);
        assertEquals(0, report.migratedCount());
        assertEquals(1, report.failedCount());
        assertEquals(java.util.List.of("ten-inline:migration-unconfirmed"), report.failed());
        assertEquals(1, jdbc.queryForObject("select count(*) from infrastructure.tenant_litellm_virtual_key "
                + "where tenant_id='ten-inline' and virtual_key is not null and vault_ref is null", Integer.class));
        verify(secretResolver).storeCredentialMap(eq("ai-litellm"), eq("tenants/ten-inline/litellm"), any());
    }

    @Test
    void dryRunDoesNotWriteVault() {
        var report = migrationService.migrateInlineKeysToVault(true);
        assertEquals(1, report.migratedCount());
        assertEquals("ten-inline", report.migratedTenantIds().get(0));
        org.mockito.Mockito.verifyNoInteractions(secretResolver);
    }

    @Test
    void migrateWritesVaultRef() {
        var report = migrationService.migrateInlineKeysToVault(false);
        assertEquals(1, report.migratedCount());
        assertEquals(0, report.failedCount());
        assertEquals(1, jdbc.queryForObject("select count(*) from infrastructure.tenant_litellm_virtual_key "
                + "where tenant_id='ten-inline' and virtual_key is null and vault_ref is not null", Integer.class));
    }

    @Test
    void requiresVaultBackedMode() {
        ReflectionTestUtils.setField(credentialService, "tenantKeysVaultBacked", false);
        assertThrows(IllegalStateException.class, () -> migrationService.migrateInlineKeysToVault(true));
    }
}
