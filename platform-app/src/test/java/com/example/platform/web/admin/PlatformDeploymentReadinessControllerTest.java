package com.example.platform.web.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.platform.workflow.WorkflowReadinessFixture;
import org.junit.jupiter.api.Test;

class PlatformDeploymentReadinessControllerTest {
    @Test
    void administrationReportsTheLiveWorkflowOwnerDecision() {
        var worker = mock(io.temporal.worker.WorkerFactory.class);
        var workflow = new WorkflowReadinessFixture(worker);
        var admin = new PlatformDeploymentReadinessController(
                () -> new com.example.platform.storage.api.StorageReadiness.Snapshot(false, "test", "unused"),
                mock(com.example.platform.app.ai.TenantLitellmKeyService.class),
                mock(com.example.platform.app.ai.TenantLitellmKeyVaultMigrationService.class), workflow.owner());
        var pending = admin.readiness();
        assertThat(pending.temporal()).containsEntry("failOnMissingWorker", true)
                .containsEntry("workerHealthy", false).containsEntry("workerFactoryPresent", true);
        assertThat(pending.checks().temporalConfigured()).isFalse();
        org.mockito.Mockito.when(worker.isStarted()).thenReturn(true);
        assertThat(admin.readiness().checks().temporalConfigured()).isTrue();
        org.mockito.Mockito.when(worker.isShutdown()).thenReturn(true);
        assertThat(admin.readiness().checks().temporalConfigured()).isFalse();
        workflow.disable();
        assertThat(admin.readiness().checks().temporalConfigured()).isTrue();
    }
}
