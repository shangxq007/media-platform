package com.example.platform.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.platform.workerfabric.domain.DefaultHostResourceProbe;
import com.example.platform.workerfabric.domain.LocalHostRegistrationLoop;
import com.example.platform.workerfabric.domain.PhysicalHostId;
import com.example.platform.workerfabric.domain.WorkerFabricRegistrationBoundary;
import com.example.platform.workerfabric.domain.WorkerReadinessProbe;
import java.lang.reflect.Method;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * P2-5b-2a-1-2-R6: worker-scoped bounded host registration wiring loads only for the worker role and
 * assembles the expected beans with the owner-decided values.
 */
class WorkerRegistrationConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(WorkerRegistrationConfiguration.class)
            .withBean(WorkerFabricRegistrationBoundary.class,
                    () -> mock(WorkerFabricRegistrationBoundary.class))
            .withBean(com.example.platform.runtime.nodes.WorkerNodeStore.class, () -> {
                var store=mock(com.example.platform.runtime.nodes.WorkerNodeStore.class);
                org.mockito.Mockito.when(store.ownEnrollment()).thenReturn(java.util.Optional.of(
                        new com.example.platform.runtime.admin.WorkerNodePolicy.Enrollment("native-a","studio","tenant","workspace","Worker A",null)));
                return store;
            })
            .withBean(com.example.platform.providerplugin.ProviderPluginCatalog.class, () -> mock(com.example.platform.providerplugin.ProviderPluginCatalog.class))
            .withBean(com.example.platform.runtime.mediatask.MediaTaskAdmissionEvidenceFactory.class, () -> mock(com.example.platform.runtime.mediatask.MediaTaskAdmissionEvidenceFactory.class))
            .withUserConfiguration(RuntimeBindings.class)
            .withBean(org.jooq.DSLContext.class, () -> mock(org.jooq.DSLContext.class))
            .withBean(org.springframework.transaction.PlatformTransactionManager.class, () -> mock(org.springframework.transaction.PlatformTransactionManager.class))
            .withBean(Clock.class, Clock::systemUTC);

    @org.springframework.boot.test.context.TestConfiguration
    static class RuntimeBindings {
        @org.springframework.context.annotation.Bean
        java.util.Map<com.example.platform.execution.domain.provider.ProviderBindingPin,com.example.platform.workerfabric.domain.providernative.ProviderNativeRuntimeBinding<?>> providerNativeRuntimeBindings() {
            return java.util.Map.of();
        }
    }

    @Test
    void workerProfileLoadsRegistrationBeans() {
        runner.withPropertyValues("platform.runtime.role=WORKER").run(context -> {
            assertThat(context).hasSingleBean(PhysicalHostId.class);
            assertThat(context).hasSingleBean(DefaultHostResourceProbe.class);
            assertThat(context).hasSingleBean(WorkerReadinessProbe.class);
            assertThat(context).hasSingleBean(LocalHostRegistrationLoop.class);
            assertThat(context).hasSingleBean(WorkerRegistrationConfiguration.LocalHostRegistrationScheduler.class);
            assertThat(context.getBean(PhysicalHostId.class).value())
                    .isEqualTo("studio");
        });
    }

    @Test
    void nonWorkerProfileLoadsNoRegistrationBeans() {
        runner.withPropertyValues("platform.runtime.role=API").run(context -> {
            assertThat(context).doesNotHaveBean(PhysicalHostId.class);
            assertThat(context).doesNotHaveBean(DefaultHostResourceProbe.class);
            assertThat(context).doesNotHaveBean(WorkerReadinessProbe.class);
            assertThat(context).doesNotHaveBean(LocalHostRegistrationLoop.class);
            assertThat(context).doesNotHaveBean(WorkerRegistrationConfiguration.LocalHostRegistrationScheduler.class);
        });
    }

    @Test
    void workerScratchRootIsConfigurable() {
        runner.withPropertyValues(
                        "platform.runtime.role=WORKER",
                        "platform.ffmpeg-worker.work-root=/tmp/r6-worker-scratch")
                .run(context -> assertThat(context).hasSingleBean(DefaultHostResourceProbe.class));
    }

    @Test
    void eachApplicationContextCreatesAnIndependentProcessQueue() {
        runner.withPropertyValues("platform.runtime.role=WORKER").run(first ->
            runner.withPropertyValues("platform.runtime.role=WORKER").run(second ->
                assertThat(first.getEnvironment().getProperty("platform.worker.process-queue"))
                        .isNotEqualTo(second.getEnvironment().getProperty("platform.worker.process-queue"))));
    }

    @Test
    void schedulerTickIsNoArgAndFixedDelayTenSeconds() throws Exception {
        Method tick = WorkerRegistrationConfiguration.LocalHostRegistrationScheduler.class
                .getMethod("scheduledRegister");

        assertThat(tick.getParameterCount()).isZero();
        Scheduled scheduled = tick.getAnnotation(Scheduled.class);
        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelay()).isEqualTo(10_000L);
        assertThat(scheduled.fixedRate()).isEqualTo(-1L);
    }

    @Test
    void administrationReportsTheLiveWorkflowOwnerDecision() {
        var props = new com.example.platform.workflow.temporal.AppTemporalProperties();
        props.setEnabled(true);
        props.setFailOnMissingWorker(true);
        var worker = mock(io.temporal.worker.WorkerFactory.class);
        var owner = new com.example.platform.workflow.WorkflowReadiness(
                java.util.Optional.of(props), java.util.Optional.of(worker));
        var admin = new com.example.platform.web.admin.PlatformDeploymentReadinessController(
                () -> new com.example.platform.storage.api.StorageReadiness.Snapshot(false, "test", "unused"),
                mock(com.example.platform.app.ai.TenantLitellmKeyService.class),
                mock(com.example.platform.app.ai.TenantLitellmKeyVaultMigrationService.class), owner);
        var pending = admin.readiness();
        assertThat(pending.temporal()).containsEntry("failOnMissingWorker", true)
                .containsEntry("workerHealthy", false).containsEntry("workerFactoryPresent", true);
        assertThat(pending.checks().temporalConfigured()).isFalse();
        org.mockito.Mockito.when(worker.isStarted()).thenReturn(true);
        assertThat(admin.readiness().checks().temporalConfigured()).isTrue();
        org.mockito.Mockito.when(worker.isShutdown()).thenReturn(true);
        assertThat(admin.readiness().checks().temporalConfigured()).isFalse();
        props.setEnabled(false);
        assertThat(admin.readiness().checks().temporalConfigured()).isTrue();
    }
}
