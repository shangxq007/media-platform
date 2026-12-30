package com.example.platform.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.runtime.shot.ShotWorkflowWorker;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.workflow.WorkflowTimerAssertions;
import io.temporal.client.WorkflowClient;
import io.temporal.worker.WorkerFactory;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * The API admits a real member request. The separate non-web worker owns its projections.
 */
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles({"test", "preview", "temporal"})
@TestPropertySource(
        properties = {
            "spring.temporal.connection.target=${EP07_TEMPORAL_TARGET:127.0.0.1:17233}",
            "spring.temporal.namespace=default",
            "app.temporal.namespace=default",
            "app.temporal.fail-on-missing-worker=true",
            "app.outbox.dispatcher-enabled=false",
            "storage.s3.enabled=false"
        })
class WorkflowProductionAssemblyTest extends PostgresTestContainerSupport {
    @Autowired private ApplicationContext context;
    @Autowired private WorkflowClient client;

    @Test
    void productionProfileDiscoversAndExecutesItsPersistedPlan() throws Exception {
        assertThat(context.getBeansOfType(WorkerFactory.class)).isEmpty();
        assertThat(context.getEnvironment().getProperty("platform.runtime.role")).isEqualTo("API");
        try (var worker = startWorker()) {
            assertThat(worker.getParent()).isNull();
            assertThat(worker.getEnvironment().getProperty("platform.runtime.role")).isEqualTo("WORKFLOW_WORKER");
            assertThat(worker.getBeansOfType(WorkerFactory.class)).hasSize(1);
            var workers = worker.getBean(WorkerFactory.class);
            assertThat(PlatformFfmpegWorkerQueueSetTest.registeredQueues(workers))
                    .containsExactlyInAnyOrder("shot-delivery-v1", "creative-process-v1", "workflow-process");
            assertThat(workers.getWorker("workflow-process")).isNotNull();
            assertThat(workers.getWorker("shot-delivery-v1")).isNotNull();
            assertThat(workers.getWorker("creative-process-v1")).isNotNull();
            assertThat(workers.tryGetWorker("media-platform-tasks")).isNull();
            assertThat(workers.isStarted()).isTrue();
            context.getAutowireCapableBeanFactory().createBean(WorkflowTimerAssertions.class)
                    .verifyTimer(worker);
        }
    }

    @Test
    void independentWorkerRecoversTheSameApprovalAfterRestart() throws Exception {
        assertThat(context.getBeansOfType(WorkerFactory.class)).isEmpty();
        context.getAutowireCapableBeanFactory().createBean(WorkflowTimerAssertions.class)
                .verifyApprovalRestart(this::startWorker);
    }

    private ConfigurableApplicationContext startWorker() {
        var target = context.getEnvironment().getRequiredProperty("spring.temporal.connection.target");
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("isolatedWorker", Map.of(
                "spring.datasource.url", jdbcUrl(),
                "spring.datasource.username", username(),
                "spring.datasource.password", password(),
                "spring.datasource.hikari.maximum-pool-size", manualMaxPoolSize(),
                "spring.datasource.hikari.minimum-idle", 0,
                "TEMPORAL_NAMESPACE", client.getOptions().getNamespace(),
                "TEMPORAL_TARGET", target)));
        return ShotWorkflowWorker.application().environment(env).registerShutdownHook(false).run();
    }
}
