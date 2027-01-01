package com.example.platform.workflow.temporal;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import com.example.platform.workflow.WorkflowReadiness;
import io.temporal.worker.WorkerFactory;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import static org.mockito.Mockito.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Worker startup, health and shutdown are separate observable obligations. */
class TemporalWorkerLifecycleContextTest {

    /**
     * RED-9 (a): verifier fail-fast when worker required but missing and
     * failOnMissingWorker=true. Current code: TemporalWorkerStartupVerifier
     * honors failOnMissingWorker (throws IllegalStateException) — this part is
     * expected GREEN for the verifier itself.
     */
    @Test
    void verifier_failFast_whenWorkerMissingAndConfigured() {
        AppTemporalProperties props = new AppTemporalProperties();
        props.setEnabled(true);
        props.setWorkerRequired(true);
        props.setFailOnMissingWorker(true);
        props.setEnvironment("dev");

        TemporalWorkerStartupVerifier verifier =
                new TemporalWorkerStartupVerifier(props, null);
        try {
            verifier.verifyOnStartup();
            fail("expected IllegalStateException when worker required but missing");
        } catch (IllegalStateException expected) {
            // GREEN: fail-fast honored
            assertTrue(expected.getMessage().contains("WorkerFactory"));
        }
    }

    @Test
    void readiness_reflectsWorkerHealth_whenTemporalEnabled() {
        var props = new AppTemporalProperties();
        props.setEnabled(true);
        props.setFailOnMissingWorker(true);
        var missing = new WorkflowReadiness(Optional.of(props), Optional.empty()).current();
        org.junit.jupiter.api.Assertions.assertFalse(missing.workerFactoryPresent());
        org.junit.jupiter.api.Assertions.assertFalse(missing.workerHealthy());
        assertTrue(missing.failOnMissingWorker());

        var factory = mock(WorkerFactory.class);
        var owner = new WorkflowReadiness(Optional.of(props), Optional.of(factory));
        assertTrue(owner.current().workerFactoryPresent());
        org.junit.jupiter.api.Assertions.assertFalse(owner.current().workerHealthy());
        when(factory.isStarted()).thenReturn(true);
        assertTrue(owner.current().workerHealthy());
        when(factory.isShutdown()).thenReturn(true);
        org.junit.jupiter.api.Assertions.assertFalse(owner.current().workerHealthy());
    }

    /**
     * RED-9 (c): shutdown contract — WorkerFactory shutdown + awaitTermination.
     * Current code implements graceful shutdown; assertion is GREEN baseline.
     */
    @Test
    void shutdown_drainsWorkerFactory() throws Exception {
        Path shutdown = Path.of("src/main/java/com/example/platform/workflow/temporal/"
                + "TemporalWorkerGracefulShutdown.java");
        String src = Files.readString(shutdown);
        assertTrue(src.contains("workerFactory.shutdown()"), "must call shutdown()");
        assertTrue(src.contains("awaitTermination"), "must await termination");
        assertTrue(src.contains("ContextClosedEvent"), "must run on context close");
    }

    @Test
    void contextClosedEvent_hasHandler() {
        var factory = mock(WorkerFactory.class);
        when(factory.isTerminated()).thenReturn(true);
        var properties = new AppTemporalProperties();
        properties.setShutdownAwaitSeconds(8);
        try (var context = new AnnotationConfigApplicationContext()) {
            org.springframework.test.context.support.TestPropertySourceUtils
                    .addInlinedPropertiesToEnvironment(context, "app.temporal.worker-required=true");
            context.registerBean(WorkerFactory.class, () -> factory);
            context.registerBean(AppTemporalProperties.class, () -> properties);
            context.register(TemporalWorkerGracefulShutdown.class);
            context.refresh();
            verify(factory, never()).shutdown();
        }
        var order = inOrder(factory);
        order.verify(factory).shutdown();
        order.verify(factory).awaitTermination(8, TimeUnit.SECONDS);
        order.verify(factory).isTerminated();
        verify(factory, never()).shutdownNow();
    }
}
