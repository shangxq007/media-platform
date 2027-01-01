package com.example.platform.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.workflow.temporal.mediatask.MediaTaskWorkflowImpl;
import io.temporal.spring.boot.autoconfigure.template.WorkersTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * P0-5T.2: direct verification that the Temporal Spring Boot worker registers the media-task
 * workflow implementation and the media-task activity types on the canonical queue.
 *
 * <p>This inspects the starter's own registration state ({@link WorkersTemplate#getRegisteredInfo()})
 * — i.e. what the framework actually registered on the worker — rather than annotations, YAML
 * discovery entries or package allowlists. An in-process Temporal test server is used so no external
 * Temporal service is required.
 *
 * <p>This is <b>registration</b> evidence only. It does not prove that a business workflow executes
 * successfully.
 */
@SpringBootTest(
        classes = PlatformFfmpegWorkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.temporal.test-server.enabled=true", "spring.temporal.start-workers=true"})
@ActiveProfiles({"test", "temporal", "ffmpeg-worker"})
class P0_5WorkflowActivityRegistrationTest extends ControlledWorkerContext {
    private static final String CANONICAL_QUEUE = "media-platform-tasks";

    @Autowired WorkersTemplate workersTemplate;

    @Test
    void mediaTaskWorkflowIsRegisteredOnTheCanonicalQueue() {
        var info = canonicalQueueInfo();
        assertThat(workersTemplate.getRegisteredInfo()).containsKey(CANONICAL_QUEUE);
        assertThat(info).isNotNull();

        assertThat(info.isWorkflowRegistered(MediaTaskWorkflowImpl.class))
                .as("MediaTaskWorkflowImpl must be registered as a workflow implementation on "
                        + CANONICAL_QUEUE)
                .isTrue();
        assertThat(info.getRegisteredWorkflowInfo())
                .extracting(r -> r.getClassName())
                // The framework records the workflow INTERFACE FQN (…mediatask.MediaTaskWorkflow)
                // for the registered implementation, so match on the media-task workflow identity
                // rather than the impl class name.
                .as("the registered workflow set must contain the media-task workflow")
                .anyMatch(className -> className.contains("MediaTaskWorkflow"));
    }

    @Test
    void mediaTaskActivityTypesAreRegisteredOnTheCanonicalQueue() {
        var info = canonicalQueueInfo();

        var activityInfo = info.getRegisteredActivityInfo();
        assertThat(activityInfo)
                .as("the media-task activity implementation must be registered on " + CANONICAL_QUEUE)
                .anyMatch(r -> r.getClassName().contains("MediaTaskActivities")
                        || (r.getBeanName() != null && r.getBeanName().contains("MediaTaskActivities")));
    }

    @Test
    void workerIsAssociatedWithTheCanonicalQueue() {
        assertThat(workersTemplate.getWorkerFactory().tryGetWorker(CANONICAL_QUEUE))
                .as("a worker must exist for the canonical queue")
                .isNotNull();
        assertThat(workersTemplate.getWorkerFactory().tryGetWorker("no-such-task-queue"))
                .as("negative control: an unknown queue must have no worker")
                .isNull();
    }

    @Test
    void negativeControlsDetectUnregisteredWorkflowAndActivityTypes() {
        var info = canonicalQueueInfo();

        assertThat(info.isActivityRegistered("definitely-not-a-registered-activity"))
                .as("the activity registration check must detect an unregistered type")
                .isFalse();
        assertThat(info.getRegisteredWorkflowInfo())
                .extracting(r -> r.getClassName())
                .as("an unregistered workflow implementation must not appear")
                .doesNotContain("com.example.platform.DefinitelyNotARegisteredWorkflowImpl");
    }

    private WorkersTemplate.RegisteredInfo canonicalQueueInfo() {
        return java.util.Objects.requireNonNull(
                workersTemplate.getRegisteredInfo().get(CANONICAL_QUEUE),
                "no registration info for the canonical queue " + CANONICAL_QUEUE);
    }
}
