package com.example.platform.web.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.platform.workflow.WorkflowReadinessFixture;
import org.junit.jupiter.api.Test;

class PlatformDeploymentReadinessControllerTest {
    @Test
    void globalActionsRequireAPersistedPlatformGrantBeforeConsultingOwners() {
        var storage = mock(com.example.platform.storage.api.StorageReadiness.class);
        var keys = mock(com.example.platform.app.ai.TenantLitellmKeyService.class);
        var migration = mock(com.example.platform.app.ai.TenantLitellmKeyVaultMigrationService.class);
        var workflow = mock(com.example.platform.workflow.WorkflowReadiness.class);
        var admin = new PlatformDeploymentReadinessController(storage, keys, migration, workflow);
        var caller = new org.springframework.mock.web.MockHttpServletRequest();
        caller.addUserRole("ADMIN");
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> admin.readiness(caller));
        caller.setAttribute("identity.platformAdministrator", false);
        for (boolean dry : new boolean[]{true, false}) {
            org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> admin.migrateLitellmKeysToVault(dry, caller));
        }
        org.mockito.Mockito.verifyNoInteractions(storage, keys, migration, workflow);
        caller.setAttribute("identity.platformAdministrator", true);
        admin.migrateLitellmKeysToVault(true, caller);
        org.mockito.Mockito.verify(migration).migrateInlineKeysToVault(true);
    }

    @Test
    void administrationReportsTheLiveWorkflowOwnerDecision() {
        var worker = mock(io.temporal.worker.WorkerFactory.class);
        var workflow = new WorkflowReadinessFixture(worker);
        var admin = new PlatformDeploymentReadinessController(
                () -> new com.example.platform.storage.api.StorageReadiness.Snapshot(false, "test", "unused"),
                mock(com.example.platform.app.ai.TenantLitellmKeyService.class),
                mock(com.example.platform.app.ai.TenantLitellmKeyVaultMigrationService.class), workflow.owner());
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("identity.platformAdministrator", true);
        var pending = admin.readiness(request);
        assertThat(pending.checks().aiLitellm()).isTrue();
        org.springframework.test.util.ReflectionTestUtils.setField(admin, "legacyProviderRequested", true);
        assertThat(admin.readiness(request).checks().aiLitellm()).isFalse();
        assertThat(admin.readiness(request).ai()).containsEntry("openaiProviderEnabled", true);
        assertThat(pending.temporal()).containsEntry("failOnMissingWorker", true)
                .containsEntry("workerHealthy", false).containsEntry("workerFactoryPresent", true);
        assertThat(pending.checks().temporalConfigured()).isFalse();
        org.mockito.Mockito.when(worker.isStarted()).thenReturn(true);
        assertThat(admin.readiness(request).checks().temporalConfigured()).isTrue();
        org.mockito.Mockito.when(worker.isShutdown()).thenReturn(true);
        assertThat(admin.readiness(request).checks().temporalConfigured()).isFalse();
        workflow.disable();
        assertThat(admin.readiness(request).checks().temporalConfigured()).isTrue();
    }
}
