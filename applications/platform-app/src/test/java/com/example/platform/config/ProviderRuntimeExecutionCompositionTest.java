package com.example.platform.config;

import com.example.platform.providerplugin.execution.RuntimeExecutionBackends;
import com.example.platform.sandbox.execution.ExecutionRequest;
import com.example.platform.sandbox.execution.ExecutionBackendRegistry;
import com.example.platform.sandbox.execution.TaskCapability;
import java.nio.file.Path;
import com.example.platform.providerplugin.ProviderPluginCatalog;
import com.example.platform.bmfprovider.BmfProviderExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;

class ProviderRuntimeExecutionCompositionTest {
    @TempDir Path plugins;
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void platformOwnsOneRuntimeAndRejectsAsrWithoutExplicitWorkingDirectory(boolean bmfEnabled) {
        new ApplicationContextRunner()
                .withUserConfiguration(ProviderPluginManagerConfiguration.class)
                .withPropertyValues("app.extensions.plugins-dir=" + plugins,
                        "platform.bmf-provider.enabled=" + bmfEnabled)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ExecutionBackendRegistry.class);
                    var registrations = context.getBean(com.example.platform.extension.api.port.PluginRegistrationPort.class);
                    assertThat(context.getBean(com.example.platform.extension.api.port.PluginRegistryPort.class))
                            .isSameAs(registrations);
                    assertThat(context.getBean(com.example.platform.extension.api.port.CapabilityRegistryPort.class))
                            .isSameAs(registrations);
                    assertThat(context).hasSingleBean(com.example.platform.extension.api.port.CompatibleRegistration.class);
                    var registry = context.getBean(ExecutionBackendRegistry.class);
                    assertThat(registry).isInstanceOf(RuntimeExecutionBackends.class);
                    var catalog = context.getBean(ProviderPluginCatalog.class);
                    var binding = new BmfProviderExtension().providerBindingPin();
                    if (bmfEnabled) {
                        assertThat(catalog.find(binding)).hasValueSatisfying(provider ->
                                assertThat(provider).isInstanceOf(BmfProviderExtension.class));
                    } else {
                        assertThat(catalog.find(binding)).isEmpty();
                    }
                    for (var cap : java.util.List.of(TaskCapability.MEDIA_PIPELINE, TaskCapability.TRANSCODE,
                            TaskCapability.FRAME_EXTRACTION, TaskCapability.FILTER, TaskCapability.THUMBNAIL)) {
                        assertThat(registry.resolve(cap)).as("No task-level fallback for %s", cap).isEmpty();
                    }
                    assertNoMediaDispatch(registry, "job", "task");
                    assertNoMediaDispatch(registry, "", "task");
                    assertNoMediaDispatch(registry, "job", "");
                    try {
                        Thread.currentThread().interrupt();
                        assertNoMediaDispatch(registry, "job", "task");
                        assertThat(Thread.currentThread().isInterrupted()).isTrue();
                    } finally {
                        Thread.interrupted();
                    }
                    var refused = registry.resolve(TaskCapability.ASR).orElseThrow().execute(
                            ExecutionRequest.of("job", "task", TaskCapability.ASR,
                                    java.util.List.of("whisper", "unused.wav"), 1));
                    assertThat(refused.success()).isFalse();
                    assertThat(refused.errorCode()).isEqualTo("SANDBOX_POLICY_UNSATISFIABLE");
                    assertThat(refused.errorMessage()).contains("Explicit working directory");
                });
    }

    private static void assertNoMediaDispatch(ExecutionBackendRegistry registry, String job, String task) {
        var request = ExecutionRequest.of(job, task, TaskCapability.MEDIA_PIPELINE, java.util.List.of(), 30);
        assertThat(registry.resolve(request.taskCapability()).map(backend -> backend.execute(request))).isEmpty();
    }
}
