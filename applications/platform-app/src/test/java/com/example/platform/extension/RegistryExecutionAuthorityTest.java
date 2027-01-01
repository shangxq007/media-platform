package com.example.platform.extension;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PMPR-S1-CRR1 registry/runtime authority closure guards.
 * RED on historical S1 candidate ce525191, GREEN after registry execution surface removal.
 */
class RegistryExecutionAuthorityTest {

    @Test
    void packagedCliConfigurationDoesNotPublishTestExecutables() throws IOException {
        var yaml = new org.springframework.boot.env.YamlPropertySourceLoader();
        var sources = yaml.load("defaults", new org.springframework.core.io.ClassPathResource("application.yml"));
        for (var source : sources) {
            assertFalse(java.util.Arrays.stream(((org.springframework.core.env.EnumerablePropertySource<?>)
                    source).getPropertyNames()).anyMatch(name -> name.startsWith("app.cli-tools.")));
        }
    }

    private Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("settings.gradle.kts"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("settings.gradle.kts not found");
        }
        return p;
    }

    private String read(String rel) {
        try {
            return Files.readString(repoRoot().resolve(rel));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void registryHasNoEffectExecutionAuthority() {
        String registry = read("providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/app/PluginRegistryImpl.java");
        for (String forbidden : java.util.List.of("executeProvider(", "executePromptExtension(",
                "executeWorkflowStep(", "sandboxExecutionService", "processBuilder", "ProcessBuilder")) {
            assertFalse(registry.contains(forbidden), forbidden);
        }
    }

    @Test
    void assetProvidersCannotExecuteGenericPlugins() throws IOException {
        Path providers = repoRoot().resolve(
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/asset/provider");
        try (var files = Files.walk(providers)) {
            var consumers = files.filter(f -> f.toString().endsWith(".java")).toList();
            assertFalse(consumers.isEmpty(), "expected render asset providers");
            for (var file : consumers) {
                String src = Files.readString(file);
                assertFalse(src.contains("legacy-media-disabled"), file::toString);
                assertFalse(src.contains(".executeProvider("), file::toString);
            }
        }
        for (String retired : java.util.List.of("api.ExtensionController", "app.CliToolInvocationService",
                "api.port.ToolRunner", "config.CliToolRegistryBootstrap", "app.ToolRegistry")) {
            org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.extension." + retired));
        }
        org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.example.platform.render.app.asset.AiProviderPluginRegistry"));
    }

    @Test
    void obsoleteManagementCannotDiscardAnActiveBinding() {
        for (String name : java.util.List.of("app.ExtensionRegistryService", "runtime.PluginRuntime",
                "runtime.internal.DefaultPluginRuntime", "api.port.ProviderContributions", "app.PluginMatcher")) {
            org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.extension." + name));
        }
    }

    /** Registry retains registration/metadata responsibilities. */
    @Test
    void registryRetainsMetadataResponsibilities() throws ReflectiveOperationException {
        var registry = com.example.platform.extension.app.PluginRegistryImpl.class;
        assertTrue(com.example.platform.extension.api.port.PluginRegistrationPort.class.isAssignableFrom(registry));
        assertTrue(com.example.platform.extension.api.port.CapabilityRegistryPort.class.isAssignableFrom(registry));
        assertTrue(registry.getMethod("registerRuntime", com.example.platform.extension.domain.PluginDescriptor.class)
                .getReturnType() == com.example.platform.extension.api.port.PluginRegistrationPort.Registration.class);
    }
}
