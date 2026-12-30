package com.example.platform.web.admin;

import com.example.platform.app.ai.TenantLitellmKeyService;
import com.example.platform.app.ai.TenantLitellmKeyVaultMigrationService;
import com.example.platform.storage.api.StorageReadiness;
import com.example.platform.workflow.WorkflowReadiness;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pre-deploy / post-deploy readiness snapshot (Temporal namespace, R2 cache, storage).
 */
@RestController
@RequestMapping("/api/admin/platform")
@Tag(name = "Platform Admin", description = "部署就绪与集成验收")
public class PlatformDeploymentReadinessController {

    private final StorageReadiness storageReadiness;
    private final WorkflowReadiness readiness;
    private final TenantLitellmKeyService litellmKeyService;
    private final TenantLitellmKeyVaultMigrationService litellmKeyVaultMigrationService;

    @Value("${platform.environment:dev}")
    private String platformEnvironment;

    @Value("${app.ai.providers.openai.enabled:false}")
    private boolean openAiProviderEnabled;

    public PlatformDeploymentReadinessController(
            StorageReadiness storageReadiness,
            TenantLitellmKeyService litellmKeyService,
            TenantLitellmKeyVaultMigrationService litellmKeyVaultMigrationService,
            WorkflowReadiness readiness) {
        this.storageReadiness = storageReadiness;
        this.litellmKeyService = litellmKeyService;
        this.litellmKeyVaultMigrationService = litellmKeyVaultMigrationService;
        this.readiness = readiness;
    }

    @PostMapping("/migrate/litellm-keys-to-vault")
    @Operation(summary = "迁移 LiteLLM 租户密钥到 Vault", description = "将 DB 明文 virtual_key 写入 Vault 并改为 vault_ref；先 dryRun=true 预检")
    public TenantLitellmKeyVaultMigrationService.MigrationReport migrateLitellmKeysToVault(
            @RequestParam(defaultValue = "true") boolean dryRun, HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        return litellmKeyVaultMigrationService.migrateInlineKeysToVault(dryRun);
    }

    @GetMapping("/readiness")
    @Operation(summary = "部署就绪检查", description = "返回 Temporal / S3 R2 / 段缓存配置快照，供发布前清单勾选")
    public ReadinessReport readiness(HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        var temporal = readiness.current();
        var snapshot = storageReadiness.deployment();

        Map<String, Object> storage = new LinkedHashMap<>();
        storage.put("s3Enabled", snapshot.enabled());
        storage.put("compatibility", snapshot.compatibility());
        storage.put("defaultBucket", snapshot.defaultBucket());

        Map<String, Object> ai = new LinkedHashMap<>();
        ai.put("openaiProviderEnabled", openAiProviderEnabled);
        ai.put("tenantVirtualKeysEnabled", litellmKeyService.isTenantVirtualKeysEnabled());
        ai.put("tenantKeysVaultBacked", litellmKeyService.isTenantKeysVaultBacked());
        ai.put("vaultAvailableForLitellmKeys", litellmKeyService.isVaultAvailable());

        boolean storageReady = snapshot.enabled();
        // W1-GAP-002: when Temporal is enabled, temporalConfigured requires a
        // healthy started worker; when disabled, it is trivially satisfied.
        boolean temporalReady = !temporal.enabled() || temporal.workerHealthy();
        boolean aiReady = !openAiProviderEnabled || litellmKeyService.isTenantVirtualKeysEnabled();

        return new ReadinessReport(
                platformEnvironment,
                Map.of("enabled", temporal.enabled(), "namespace", temporal.namespace(), "taskQueue", temporal.taskQueue(),
                        "workerRequired", temporal.workerRequired(), "failOnMissingWorker", temporal.failOnMissingWorker(),
                        "executionModeHint", temporal.executionModeHint(), "workerHealthy", temporal.workerHealthy(),
                        "workerFactoryPresent", temporal.workerFactoryPresent()),
                storage,
                ai,
                new Checks(storageReady, temporalReady, aiReady));
    }

    private static void requirePlatformAdministrator(HttpServletRequest caller) {
        if (!Boolean.TRUE.equals(caller.getAttribute("identity.platformAdministrator"))) {
            throw new org.springframework.security.access.AccessDeniedException("Platform administration required");
        }
    }

    public record Checks(boolean storageS3, boolean temporalConfigured, boolean aiLitellm) {}

    public record ReadinessReport(
            String platformEnvironment,
            Map<String, Object> temporal,
            Map<String, Object> storage,
            Map<String, Object> ai,
            Checks checks) {}
}
