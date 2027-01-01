package com.example.platform.production;

import java.nio.file.Path;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Check the admitted API-to-worker path once at startup, never from a public health request. */
@Component
@ConditionalOnProperty(name = "app.sandbox.enabled", havingValue = "true")
final class SandboxRuntimeCheck implements ApplicationRunner {
    private final Environment environment;
    private SandboxWorkerClient.Job active;
    private boolean stopping;

    SandboxRuntimeCheck(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        String role = environment.getRequiredProperty("platform.runtime.role").trim().toUpperCase(java.util.Locale.ROOT);
        if (!"API".equals(role)) return;
        if (!"external".equals(environment.getRequiredProperty("app.sandbox.execution-mode"))
                || !org.springframework.boot.context.properties.bind.Binder.get(environment)
                        .bind("app.sandbox.allowed-languages", org.springframework.boot.context.properties.bind.Bindable.listOf(String.class))
                        .orElse(java.util.List.of()).contains("python")) {
            throw new IllegalStateException("External Python sandbox required");
        }
        try (var client = new SandboxWorkerClient(role,
                environment.getRequiredProperty("app.sandbox.worker.base-url"),
                Path.of(environment.getRequiredProperty("app.sandbox.worker.api-key-file")))) {
            var job = client.reserve();
            synchronized (this) {
                if (stopping) {
                    job.cancel();
                    throw new IllegalStateException("Sandbox startup withdrawn");
                }
                active = job;
            }
            try {
                job.verifyRuntime();
            } finally {
                synchronized (this) {
                    active = null;
                }
            }
        }
    }
    @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    synchronized void withdraw() throws Exception {
        stopping = true;
        if (active != null) active.cancel();
    }
}
