package com.example.platform.runtime;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PlatformRuntimeRoleGuardTest {
    @Test
    void canonicalApiProfileDefaultsToApiWithoutForwardedRoleEnvironment() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withInitializer(new org.springframework.boot.test.context.ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PlatformRuntimeRoleGuard.class)
                .withPropertyValues("spring.profiles.active=temporal")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getProperty("platform.runtime.role")).isEqualTo("API");
                    assertThat(context).hasSingleBean(PlatformRuntimeRoleGuard.class);
                });
    }

    @Test
    void canonicalWorkerProfileOverridesTheApiDefault() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withInitializer(new org.springframework.boot.test.context.ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PlatformRuntimeRoleGuard.class)
                .withPropertyValues("spring.profiles.active=temporal,ffmpeg-worker")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getProperty("platform.runtime.role")).isEqualTo("WORKER");
                    assertThat(context).hasSingleBean(PlatformRuntimeRoleGuard.class);
                });
    }

    @Test
    void apiRoleRetainsClientButCannotStartWorkers() {
        MockEnvironment env = base("API")
                .withProperty("spring.temporal.start-workers", "false");
        assertThatCode(() -> new PlatformRuntimeRoleGuard(env)).doesNotThrowAnyException();
    }

    @Test
    void apiRoleFailsClosedWhenWorkerDiscoveryIsEnabled() {
        MockEnvironment env = base("API")
                .withProperty("spring.temporal.start-workers", "true")
                .withProperty("spring.temporal.workers-auto-discovery.packages", "com.example.platform.runtime.mediatask");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("API role");
    }

    @Test
    void workerRoleRequiresNoneWebAndCanonicalCapabilityDiscovery() {
        // Scalar discovery form must keep working (backward compatibility with the previous
        // workaround): the binder resolves a comma-separated scalar into the same single-element list.
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages", "com.example.platform.runtime.mediatask");
        assertThatCode(() -> new PlatformRuntimeRoleGuard(env)).doesNotThrowAnyException();
    }

    @Test
    void workerRoleAcceptsBothFfmpegCapabilityPackages() {
        // COVER-THUMBNAIL-REBUILD-001 (action 3): the runtime-grouped ffmpeg worker hosts both
        // capability packages in one process.
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.workflow.temporal.mediatask")
                .withProperty("spring.temporal.workers-auto-discovery.packages[1]", "com.example.platform.runtime.mediatask");
        assertThatCode(() -> new PlatformRuntimeRoleGuard(env)).doesNotThrowAnyException();
    }

    @Test
    void workerRoleRejectsNonFfmpegDiscoveryPackages() {
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.runtime.mediatask")
                .withProperty("spring.temporal.workers-auto-discovery.packages[1]", "com.example.platform.audio");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("discover only");
    }

    @Test
    void workerRoleAcceptsTheMediaTaskActivityPackage() {
        // P2-5b-2b-2a: the media task activity adapter runs on this same ffmpeg runtime.
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.workflow.temporal.mediatask")
                .withProperty("spring.temporal.workers-auto-discovery.packages[1]", "com.example.platform.runtime.mediatask")
;
        assertThatCode(() -> new PlatformRuntimeRoleGuard(env)).doesNotThrowAnyException();
    }

    @Test
    void workerRoleAcceptsYamlListDiscoveryPackages() {
        // Profile YAML lists flatten into indexed keys (packages[0], ...); the parent key does not
        // exist, which is exactly the shape a raw getProperty(key, String[].class) lookup could not
        // read. The binder must resolve it to the canonical single package.
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.runtime.mediatask");
        assertThatCode(() -> new PlatformRuntimeRoleGuard(env)).doesNotThrowAnyException();
    }

    @Test
    void workerRoleRejectsEmptyDiscoveryPackages() {
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages", "");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("discover only");
    }

    @Test
    void workerRoleRejectsMultipleDiscoveryPackages() {
        MockEnvironment env = workerBase()
                .withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.runtime.mediatask")
                .withProperty("spring.temporal.workers-auto-discovery.packages[1]", "com.example.platform.audio");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("discover only");
    }

    @Test
    void apiRoleFailsClosedWhenWorkerListIsConfigured() {
        // The binder workers binding must also gate the API role: any configured worker list fails
        // closed even when start-workers is false and the discovery list is empty.
        MockEnvironment env = base("API")
                .withProperty("spring.temporal.start-workers", "false")
                .withProperty("spring.temporal.workers[0].task-queue", "media-platform-tasks");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("API role");
    }

    @Test
    void workerRoleRejectsEveryAdditionalOrDuplicateQueueEntry() {
        MockEnvironment third = yamlListPackage(workerBase())
                .withProperty("spring.temporal.workers[1].task-queue", "media-platform-tasks")
                .withProperty("spring.temporal.workers[2].task-queue", "media-platform-tasks");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(third))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly the canonical queue");

        MockEnvironment secondQueue = yamlListPackage(workerBase())
                .withProperty("spring.temporal.workers[1].task-queue", "workflow-process");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(secondQueue))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly the canonical queue");

        MockEnvironment duplicateCanonical = yamlListPackage(workerBase())
                .withProperty("spring.temporal.workers[1].task-queue", "media-platform-tasks");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(duplicateCanonical))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly the canonical queue");
    }

    @Test
    void workerRoleRejectsMissingWorkerList() {
        MockEnvironment env = base("WORKER")
                .withProperty("spring.temporal.start-workers", "true")
                .withProperty("spring.main.web-application-type", "none")
                .withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.runtime.mediatask")
                .withProperty("platform.ffmpeg-worker.sandbox.bwrap", "/bin/true")
                .withProperty("platform.ffmpeg-worker.sandbox.ffmpeg", "/bin/true")
                .withProperty("platform.ffmpeg-worker.sandbox.ffprobe", "/bin/true");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly the canonical queue");
    }

    @Test
    void missingRoleFailsClosed() {
        MockEnvironment env = base("")
                .withProperty("spring.temporal.start-workers", "false");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("role is required");
    }

    @Test
    void workerRoleRejectsWrongQueueAndHttp() {
        MockEnvironment wrongQueue = base("WORKER")
                .withProperty("app.temporal.task-queue", "other-queue")
                .withProperty("spring.temporal.start-workers", "true")
                .withProperty("spring.main.web-application-type", "none")
                .withProperty("spring.temporal.workers-auto-discovery.packages", "com.example.platform.runtime.mediatask");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(wrongQueue))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must remain");

        MockEnvironment http = base("WORKER")
                .withProperty("spring.temporal.start-workers", "true")
                .withProperty("spring.main.web-application-type", "servlet")
                .withProperty("spring.temporal.workers-auto-discovery.packages", "com.example.platform.runtime.mediatask");
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(http))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP");
    }

    private static MockEnvironment workerBase() {
        return base("WORKER")
                .withProperty("spring.temporal.start-workers", "true")
                .withProperty("spring.main.web-application-type", "none")
                .withProperty("spring.temporal.workers[0].task-queue", "media-platform-tasks")
                .withProperty("platform.ffmpeg-worker.sandbox.bwrap", "/bin/true")
                .withProperty("platform.ffmpeg-worker.sandbox.ffmpeg", "/bin/true")
                .withProperty("platform.ffmpeg-worker.sandbox.ffprobe", "/bin/true");
    }

    /** The YAML-list discovery form, flattened exactly as Spring Boot flattens a profile list. */
    private static MockEnvironment yamlListPackage(MockEnvironment environment) {
        return environment.withProperty(
                "spring.temporal.workers-auto-discovery.packages[0]", "com.example.platform.runtime.mediatask");
    }

    private static MockEnvironment base(String role) {
        return new MockEnvironment()
                .withProperty("platform.runtime.role", role)
                .withProperty("app.temporal.enabled", "true")
                .withProperty("app.temporal.task-queue", "media-platform-tasks");
    }

    private MockEnvironment workflow() { return workflow(3); }

    private MockEnvironment workflow(int count) {
        var env = new MockEnvironment().withProperty("platform.runtime.role", "WORKFLOW_WORKER")
                .withProperty("app.temporal.task-queue", "media-platform-tasks")
                .withProperty("spring.temporal.start-workers", "true")
                .withProperty("spring.main.web-application-type", "none");
        var queues = java.util.List.of("shot-delivery-v1", "creative-process-v1", "workflow-process");
        var activities = java.util.List.of("shotResults", "creativeResults", "processResults");
        for (int i = 0; i < count; i++) {
            String key = "spring.temporal.workers[" + i + "].";
            env.withProperty(key + "task-queue", queues.get(i))
                    .withProperty(key + "activity-beans[0]", activities.get(i))
                    .withProperty(key + "workflow-classes[0]", "com.example.platform.workflow.temporal.PlanWalkWorkflowImpl");
        }
        return env;
    }

    @Test
    void onlyStandaloneWorkflowRoleAllowsThreeExplicitBindings() {
        assertThatCode(() -> new PlatformRuntimeRoleGuard(workflow())).doesNotThrowAnyException();
        for (String role : java.util.List.of("API", "WORKER", "COMBINED"))
            assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(workflow().withProperty("platform.runtime.role", role)))
                    .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(workflow(2))).isInstanceOf(IllegalStateException.class);
        for (var env : java.util.List.of(
                workflow().withProperty("spring.temporal.workers[2].task-queue", "shot-delivery-v1"),
                workflow().withProperty("spring.temporal.workers[2].activity-beans[0]", "shotResults"),
                workflow().withProperty("spring.temporal.workers[2].nexus-service-beans[0]", "extra"),
                workflow().withProperty("spring.temporal.workers[3].task-queue", "other"),
                workflow().withProperty("spring.temporal.workers-auto-discovery.packages[0]", "com.example"),
                workflow().withProperty("spring.main.web-application-type", "servlet")))
            assertThatThrownBy(() -> new PlatformRuntimeRoleGuard(env)).isInstanceOf(IllegalStateException.class);
    }
}
