package com.example.platform.extension.config;

import com.example.platform.extension.app.ToolRegistry;
import com.example.platform.extension.domain.ToolExecutionSafetyPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

class CliToolRegistryBootstrapTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CliToolRegistryBootstrap.class, ToolRegistry.class);

    @Test
    void bindingInstallsTheAllowlistFirstAndKeepsConfiguredRecipesAheadOfMediaDefaults() {
        runner.withPropertyValues(
                "app.cli-tools.executables.ffmpeg=/bin/media",
                "app.cli-tools.executables.ffprobe=/bin/probe",
                "app.cli-tools.tools.ffmpeg.executable-key=ffprobe",
                "app.cli-tools.tools.ffmpeg.timeout-millis=517",
                "app.cli-tools.tools.inspect.executable-key=ffprobe",
                "app.cli-tools.tools.unavailable.executable-key=absent")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    var config = context.getBean(CliToolsProperties.class);
                    assertEquals(517, config.getTools().get("ffmpeg").getTimeoutMillis());
                    var registry = context.getBean(ToolRegistry.class);
                    context.getBean(CommandLineRunner.class).run();
                    assertEquals(3, registry.listTools().size());
                    assertEquals("/bin/probe", registry.resolveExecutable("ffmpeg"));
                    assertEquals("/bin/probe", registry.resolveExecutable("inspect"));
                    assertEquals("Render media CLI", registry.findTool("ffprobe").orElseThrow().description());
                    assertTrue(registry.isAllowedExecutable("/bin/media"));
                    assertTrue(registry.findTool("unavailable").isEmpty());
                    assertTrue(registry.findTool("melt").isEmpty());
                    assertEquals(ToolExecutionSafetyPolicy.defaults(),
                            registry.findTool("inspect").orElseThrow().executionSafetyPolicy());
                });
    }

    @Test
    void missingRecipeTargetCannotActivateTheSameNamedExecutable() {
        runner.withPropertyValues(
                "app.cli-tools.executables.ffmpeg=/bin/media",
                "app.cli-tools.executables.ffprobe=/bin/probe",
                "app.cli-tools.tools.ffmpeg.executable-key=unavailable")
                .run(context -> {
                    var registry = context.getBean(ToolRegistry.class);
                    context.getBean(CommandLineRunner.class).run();
                    assertTrue(registry.isAllowedExecutable("/bin/media"));
                    assertTrue(registry.findTool("ffmpeg").isEmpty());
                    assertThrows(IllegalArgumentException.class, () -> registry.resolveExecutable("ffmpeg"));
                    assertEquals("/bin/probe", registry.resolveExecutable("ffprobe"));
                });
    }

    @Test
    void invalidConfiguredPathCannotRegisterARenderTool() {
        runner.withPropertyValues("app.cli-tools.executables.ffmpeg=relative").run(context -> {
            var registration = context.getBean(CommandLineRunner.class);
            assertThrows(IllegalArgumentException.class, registration::run);
            assertTrue(context.getBean(ToolRegistry.class).listTools().isEmpty());
        });
    }
}
