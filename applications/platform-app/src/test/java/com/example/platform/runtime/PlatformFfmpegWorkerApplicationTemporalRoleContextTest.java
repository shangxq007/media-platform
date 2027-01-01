package com.example.platform.runtime;

import static com.example.platform.runtime.PlatformFfmpegWorkerQueueSetTest.registeredQueues;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.runtime.nodes.WorkerNodeStore;
import com.example.platform.workerfabric.domain.LocalHostRegistrationLoop;
import io.temporal.client.WorkflowClient;
import io.temporal.spring.boot.autoconfigure.template.WorkersTemplate;
import io.temporal.worker.WorkerFactory;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Controller;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.RestController;

/**
 * Real worker context baseline for the runtime-grouped ffmpeg worker
 * (COVER-THUMBNAIL-REBUILD-001, action 3). Merges the retired
 * {@code CoverImageWorkerApplicationTemporalRoleContextTest} and
 * {@code ThumbnailWorkerApplicationTemporalRoleContextTest}: one worker process hosts both ffmpeg
 * capabilities, exposes no controller bean, is web-disabled, owns exactly one {@link WorkerFactory}
 * with the shared media queue. It must never poll
 * {@code workflow-process} or any other process queue.
 *
 * <p>The worker role also imports {@code PlatformRuntimeRoleGuard}, which fails closed unless the
 * discovery packages are the ffmpeg capability packages, the queue stays canonical, HTTP is disabled
 * and the sandbox executables exist — so a successful boot here is itself the role-guard proof.
 *
 * <p>Gated on {@code FFMPEG_WORKER_CONTEXT=true}: booting this role requires a reachable Temporal
 * endpoint, so the test is skipped (not silently passing) in the ordinary suite.
 */
@EnabledIfEnvironmentVariable(named = "FFMPEG_WORKER_CONTEXT", matches = "true")
@SpringBootTest(
        classes = PlatformFfmpegWorkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles({"test", "temporal", "ffmpeg-worker"})
class PlatformFfmpegWorkerApplicationTemporalRoleContextTest extends ControlledWorkerContext {

    @Autowired ApplicationContext context;

    @Test
    void workerContextHasNoControllersAndOnlyTheSharedQueue() {
        assertThat(context.getBeansWithAnnotation(RestController.class)).isEmpty();
        assertThat(context.getBeansWithAnnotation(Controller.class)).isEmpty();
        assertThat(context.getBeansOfType(WorkflowClient.class)).hasSize(1);
        assertThat(context.getBeansOfType(WorkerFactory.class)).hasSize(1);
        assertThat(context.getBeansOfType(WorkersTemplate.class)).hasSize(1);
        assertThat(context.getEnvironment().getProperty("spring.main.web-application-type"))
                .isEqualTo("none");

        WorkerFactory factory = context.getBean(WorkerFactory.class);
        assertThat(factory.isStarted()).isTrue();
        var client = context.getBean(WorkflowClient.class);
        for (var type : Set.of(io.temporal.api.enums.v1.TaskQueueType.TASK_QUEUE_TYPE_WORKFLOW,
                io.temporal.api.enums.v1.TaskQueueType.TASK_QUEUE_TYPE_ACTIVITY)) {
            var request = io.temporal.api.workflowservice.v1.DescribeTaskQueueRequest.newBuilder()
                    .setNamespace(client.getOptions().getNamespace()).setTaskQueueType(type)
                    .setTaskQueue(io.temporal.api.taskqueue.v1.TaskQueue.newBuilder().setName("media-platform-tasks")).build();
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(() ->
                    assertThat(client.getWorkflowServiceStubs().blockingStub().describeTaskQueue(request).getPollersList())
                            .anyMatch(poller -> poller.getIdentity().equals(client.getOptions().getIdentity())));
        }
        var loop = context.getBean(LocalHostRegistrationLoop.class);
        String incarnation = loop.workerRuntimeIncarnationId().value();
        assertThat(incarnation).startsWith("native-");
        var store = context.getBean(WorkerNodeStore.class);
        var own = store.ownEnrollment().orElseThrow();
        assertThat(own.id()).isEqualTo(loop.workerRuntimeId().value()).isEqualTo("local-ffmpeg");
        assertThat(own.tenant()).isEqualTo(TENANT);
        assertThat(own.workspace()).isEqualTo("workspace-fr-e2e");
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(() -> {
            var node = store.find(own.tenant(), own.workspace(), own.id()).orElseThrow();
            assertThat(node.applied()).isTrue();
            assertThat(node.incarnation()).isEqualTo(incarnation);
        });
        assertThat(registeredQueues(factory)).isEqualTo(Set.of("media-platform-tasks"));
        assertThat(factory.tryGetWorker(incarnation)).isNull();
        assertThat(factory.tryGetWorker("media-platform-tasks")).isNotNull();
        assertThat(factory.tryGetWorker("workflow-process")).isNull();
    }

    @Test
    void workerUsesTheCatalogNativeRuntimeAndSharedArtifactMaterializer() {
        var catalog=context.getBean(com.example.platform.providerplugin.ProviderPluginCatalog.class);
        var capabilities=catalog.contributions().stream().flatMap(c->c.pluginDescriptor().capabilities().stream())
                .map(com.example.platform.extension.domain.CapabilityDescriptor::capabilityId).toList();
        assertThat(capabilities).contains("media.cover-image","media.thumbnail");
        assertThat(context.getBeansOfType(com.example.platform.workerfabric.reuse.RuntimeClosedLoopOrchestrator.class)).hasSize(1);
        assertThat(context.getBeansOfType(com.example.platform.workerfabric.reuse.ArtifactMaterializerPort.class)).hasSize(1);
        assertThat(context.getBeansOfType(com.example.platform.runtime.mediatask.CapabilityExecutionActivity.class)).hasSize(1);
        assertThat(context.getBeansOfType(com.example.platform.runtime.mediatask.MediaTaskActivitiesAdapter.class)).hasSize(1);
    }
}
