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
        assertTrue(sources.stream().anyMatch(source -> source.containsProperty("app.cli-tools.tools.melt.executable-key")));
        for (var source : sources) {
            assertFalse(source.containsProperty("app.cli-tools.tools.noop.executable-key"));
            assertFalse(source.containsProperty("app.cli-tools.executables.binary-true"));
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

    /** PMPR-S1-AR-REGISTRY-01: ExtensionRegistryService exposes no effect-execution authority. */
    @Test
    void registryHasNoEffectExecutionAuthority() {
        String reg = read("extension-module/src/main/java/com/example/platform/extension/app/ExtensionRegistryService.java");
        assertFalse(reg.contains("public ExtensionResult executeProvider("),
                "executeProvider must be removed from ExtensionRegistryService");
        assertFalse(reg.contains("public ExtensionResult executePromptExtension("),
                "executePromptExtension must be removed (no production callers)");
        assertFalse(reg.contains("public ExtensionResult executeWorkflowStep("),
                "executeWorkflowStep must be removed (no production callers)");
        assertFalse(reg.contains("sandboxExecutionService"),
                "registry must not hold a sandbox execution service");
    }

    /** PMPR-S1-AR-RUNTIME-02: production consumers execute only through PluginRuntime. */
    @Test
    void productionConsumersUsePluginRuntimeOnly() throws IOException {
        Path providers = repoRoot().resolve(
                "render-module/src/main/java/com/example/platform/render/infrastructure/asset/provider");
        try (var files = Files.walk(providers)) {
            var consumers = files.filter(f -> f.toString().endsWith(".java")).toList();
            assertFalse(consumers.isEmpty(), "expected render asset providers");
            for (var file : consumers) {
                String src = Files.readString(file);
                assertFalse(src.contains("legacy-media-disabled"), file::toString);
                if (src.contains(".executeProvider(")) {
                    assertFalse(src.replace("pluginRuntime.executeProvider(", "").contains(".executeProvider("),
                            file::toString);
                }
            }
        }
        String ctrl = read("extension-module/src/main/java/com/example/platform/extension/api/ExtensionController.java");
        assertFalse(ctrl.contains("executeProvider("));
        assertFalse(ctrl.contains("PluginRuntime"));
        var endpoints = java.util.Arrays.stream(com.example.platform.extension.api.ExtensionController.class.getDeclaredMethods())
                .map(method -> org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(
                        method, org.springframework.web.bind.annotation.RequestMapping.class))
                .filter(java.util.Objects::nonNull)
                .flatMap(route -> java.util.Arrays.stream(route.path()).map(path -> route.method()[0].name() + " " + path))
                .collect(java.util.stream.Collectors.toSet());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("GET /catalog", "GET /{key}", "GET /{key}/history",
                "GET /cli-tools", "POST /cli-tools/{toolKey}/run",
                "GET /{key}/audit-events", "GET /audit-events/recent"), endpoints);
        assertFalse(endpoints.contains("POST /tool-run"));
        assertTrue(java.util.Arrays.stream(com.example.platform.extension.api.ExtensionController.class.getDeclaredMethods())
                .flatMap(m -> java.util.Arrays.stream(m.getParameterTypes()))
                .noneMatch(com.example.platform.extension.domain.ToolRunRequest.class::equals));
        org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.example.platform.render.app.asset.AiProviderPluginRegistry"));
    }

    @Test
    void obsoleteManagementCannotDiscardAnActiveBinding() {
        var registry = com.example.platform.extension.app.ExtensionRegistryService.class;
        var removed = java.util.Set.of("createRollbackPoint", "rollbackExtension", "registerPromptExtension",
                "registerWorkflowStepExtension", "getRouter");
        assertTrue(java.util.Arrays.stream(registry.getMethods()).noneMatch(m -> removed.contains(m.getName())));
        assertTrue(java.util.Arrays.stream(com.example.platform.extension.runtime.PluginRuntime.class.getMethods())
                .noneMatch(m -> m.getName().equals("executeProvider")));
    }

    /** Registry retains registration/metadata responsibilities. */
    @Test
    void registryRetainsMetadataResponsibilities() throws ReflectiveOperationException {
        var registry = com.example.platform.extension.app.ExtensionRegistryService.class;
        var port = com.example.platform.extension.api.port.ProviderContributions.class;
        assertTrue(port.isAssignableFrom(registry));
        var binding = com.example.platform.extension.runtime.PluginRuntimeProviderBinding.class;
        assertTrue(registry.getMethod("registerProviderExtension", String.class, binding,
                com.example.platform.extension.domain.ExtensionTrustLevel.class, String.class)
                .getReturnType() == void.class);
        assertTrue(registry.getMethod("findProviderBinding", String.class).getReturnType() == binding);
    }
}
