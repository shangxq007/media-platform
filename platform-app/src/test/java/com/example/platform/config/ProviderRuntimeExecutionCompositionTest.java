package com.example.platform.config;

import com.example.platform.extension.api.port.PluginRegistrationPort;
import com.example.platform.providerplugin.execution.RuntimeExecutionBackends;
import com.example.platform.render.api.WhisperBoundary;
import com.example.platform.sandbox.execution.ExecutionBackendRegistry;
import com.example.platform.sandbox.execution.TaskCapability;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ProviderRuntimeExecutionCompositionTest {
    @TempDir Path plugins;
    @Test void platformOwnsOneRuntimeCompositionAndActualWhisperCallerUsesIt() {
        WhisperBoundary.install(new ApplicationContextRunner())
                .withUserConfiguration(ProviderPluginManagerConfiguration.class)
                .withPropertyValues("app.extensions.plugins-dir=" + plugins,
                        "platform.bmf-provider.enabled=true")
                .withBean(PluginRegistrationPort.class, () -> mock(PluginRegistrationPort.class))
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ExecutionBackendRegistry.class);
                    var registry = context.getBean(ExecutionBackendRegistry.class);
                    assertThat(registry).isInstanceOf(RuntimeExecutionBackends.class);
                    assertThat(registry.resolve(TaskCapability.MEDIA_PIPELINE).orElseThrow().getClass().getPackageName())
                            .isEqualTo("com.example.platform.bmf");
                    WhisperBoundary.assertMissingDirectory(context);
                });
    }
}
