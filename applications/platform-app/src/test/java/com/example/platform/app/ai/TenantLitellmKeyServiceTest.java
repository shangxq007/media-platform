package com.example.platform.app.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.secrets.api.port.SecretRefRegistryPort;
import com.example.platform.secrets.api.port.SecretResolver;
import com.example.platform.secrets.api.port.SecretsConfigPort;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class TenantLitellmKeyServiceTest extends PostgresTestContainerSupport {

    private TenantLitellmKeyService service;
    private TenantLitellmKeyCredentialService credentialService;
    private DSLContext dsl;

    @BeforeEach
    void setUp() {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource();
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setUrl(jdbcUrl());
        ds.setUsername(username());
        ds.setPassword(password());
        var jdbc = new JdbcTemplate(ds);
        
        jdbc.execute("CREATE TABLE IF NOT EXISTS infrastructure.tenant_litellm_virtual_key ("
                + "tenant_id VARCHAR(64) PRIMARY KEY,"
                + "virtual_key VARCHAR(512),"
                + "vault_ref VARCHAR(512),"
                + "key_alias VARCHAR(128),"
                + "enabled BOOLEAN NOT NULL,"
                + "created_at TIMESTAMP NOT NULL,"
                + "updated_at TIMESTAMP NOT NULL)");

        dsl = DSL.using(ds, org.jooq.SQLDialect.POSTGRES);

        SecretResolver secretResolver = mock(SecretResolver.class);
        SecretRefRegistryPort registry = mock(SecretRefRegistryPort.class);
        SecretsConfigPort secretsConfig = mock(SecretsConfigPort.class);
        when(secretsConfig.inlineCredentialsEnabled()).thenReturn(true);

        credentialService = new TenantLitellmKeyCredentialService(secretResolver, registry, secretsConfig);
        ReflectionTestUtils.setField(credentialService, "tenantKeysVaultBacked", false);

        service = new TenantLitellmKeyService(new TenantLitellmKeyRepository(dsl), credentialService);
        ReflectionTestUtils.setField(service, "tenantVirtualKeysEnabled", true);
    }

    @Test
    void tenantViewsMaskInlineValuesAndDoNotSubstitutePlatformCredentials() {
        service.upsert("tenant-a", "sk-tenant-a", "alias-a", true);
        var view = service.getView("tenant-a").orElseThrow();
        assertEquals(TenantLitellmKeyService.maskKey("sk-tenant-a"), view.maskedVirtualKey());
        assertFalse(view.toString().contains("sk-tenant-a"));
        assertTrue(service.getView("tenant-x").isEmpty());
    }

    @Test
    void vaultViewsDoNotReadSecretMaterial() {
        SecretResolver secretResolver = mock(SecretResolver.class);

        SecretRefRegistryPort registry = mock(SecretRefRegistryPort.class);
        SecretsConfigPort secretsConfig = mock(SecretsConfigPort.class);
        when(secretsConfig.inlineCredentialsEnabled()).thenReturn(true);

        TenantLitellmKeyCredentialService vaultCredentials =
                new TenantLitellmKeyCredentialService(secretResolver, registry, secretsConfig);

        TenantLitellmKeyRepository repository = new TenantLitellmKeyRepository(dsl);
        repository.upsert("tenant-v", null, "vault:secret/data/ai-litellm/tenants/t1/litellm", "alias", true);

        TenantLitellmKeyService vaultService = new TenantLitellmKeyService(repository, vaultCredentials);
        ReflectionTestUtils.setField(vaultService, "tenantVirtualKeysEnabled", true);

        var view = vaultService.getView("tenant-v").orElseThrow();
        assertEquals("vault", view.storageBackend());
        assertEquals("****", view.maskedVirtualKey());
        org.mockito.Mockito.verifyNoInteractions(secretResolver);
    }

    @Test
    void masksKeyForView() {
        assertEquals("****", TenantLitellmKeyService.maskKey("12345678"));
        assertFalse(new TenantLitellmKeyCredentialService.StoredLitellmKey("private-marker", null,
                TenantLitellmKeyCredentialService.StorageBackend.INLINE)
                .toString().contains("private-marker"));
        assertEquals("sk-1...-xyz", TenantLitellmKeyService.maskKey("sk-12345-xyz"));
    }

    @Test
    void viewShowsVaultStorageBackend() {
        service.upsert("tenant-b", "sk-tenant-b", "alias-b", true);
        var view = service.getView("tenant-b").orElseThrow();
        assertEquals("inline", view.storageBackend());
    }
}
