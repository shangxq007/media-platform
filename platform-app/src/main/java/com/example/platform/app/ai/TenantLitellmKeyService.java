package com.example.platform.app.ai;

import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Maintains tenant key references and exposes masked administrative views only. */
@Service
public class TenantLitellmKeyService {

    private final TenantLitellmKeyRepository repository;
    private final TenantLitellmKeyCredentialService credentialService;

    @Value("${app.ai.providers.openai.tenant-virtual-keys-enabled:false}")
    private boolean tenantVirtualKeysEnabled;

    public TenantLitellmKeyService(
            TenantLitellmKeyRepository repository, TenantLitellmKeyCredentialService credentialService) {
        this.repository = repository;
        this.credentialService = credentialService;
    }

    public boolean isTenantVirtualKeysEnabled() {
        return tenantVirtualKeysEnabled;
    }

    public boolean isTenantKeysVaultBacked() {
        return credentialService.isVaultBackedMode();
    }

    public boolean isVaultAvailable() {
        return credentialService.isVaultAvailable();
    }

    public Optional<TenantLitellmKeyView> getView(String tenantId) {
        return repository.findByTenantId(tenantId).map(this::toView);
    }

    public TenantLitellmKeyView upsert(String tenantId, String virtualKey, String keyAlias, boolean enabled) {
        TenantLitellmKeyCredentialService.StoredLitellmKey stored =
                credentialService.persist(tenantId, virtualKey, null);
        repository.upsert(
                tenantId,
                stored.inlineVirtualKey(),
                stored.vaultRef(),
                keyAlias,
                enabled);
        return getView(tenantId).orElseThrow();
    }

    public void remove(String tenantId) {
        repository.findByTenantId(tenantId).ifPresent(r -> credentialService.revoke(r.vaultRef()));
        repository.delete(tenantId);
    }

    private TenantLitellmKeyView toView(TenantLitellmKeyRepository.TenantLitellmKeyRecord r) {
        boolean vaultStored = r.vaultRef() != null && !r.vaultRef().isBlank();
        String masked = vaultStored
                ? "****"
                : maskKey(r.virtualKey());
        String storageBackend = vaultStored ? "vault" : "inline";
        return new TenantLitellmKeyView(
                r.tenantId(),
                masked,
                r.keyAlias(),
                r.enabled(),
                storageBackend,
                r.updatedAt() != null ? r.updatedAt().toString() : null);
    }

    static String maskKey(String key) {
        if (key == null || key.length() <= 8) {
            return "****";
        }
        return key.substring(0, 4) + "..." + key.substring(key.length() - 4);
    }

    public record TenantLitellmKeyView(
            String tenantId,
            String maskedVirtualKey,
            String keyAlias,
            boolean enabled,
            String storageBackend,
            String updatedAt) {}
}
