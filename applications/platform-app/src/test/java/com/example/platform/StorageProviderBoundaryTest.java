package com.example.platform;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageProviderBoundaryTest {

    private static Path repoRoot() {
        Path p = Paths.get("").toAbsolutePath();
        while (p != null && !Files.isRegularFile(p.resolve("settings.gradle.kts"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("repo root not found (settings.gradle.kts)");
        }
        return p;
    }

    private static List<String> filesUnder(String module, String subPath) {
        Path dir = repoRoot().resolve(module).resolve(subPath);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .map(Path::toString)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String buildFile(String module) {
        return repoRoot().resolve(module).resolve("build.gradle.kts").toString();
    }

    @Test
    void odl1StorageModuleHasNoLegacyOpenDalPoc() {
        List<String> poc = filesUnder("modules/assets/storage-module", "src/main/java")
                .stream()
                .filter(p -> p.contains("experimental/opendal"))
                .toList();
        assertTrue(poc.isEmpty(), "ODL-1: legacy OpenDAL POC must be retired, found: " + poc);
    }

    @Test
    void odl2StorageModuleHasNoDirectOpendalDependency() {
        try {
            String build = Files.readString(Path.of(buildFile("modules/assets/storage-module")));
            assertFalse(build.contains("org.apache.opendal"),
                    "ODL-2: storage-module must not depend on opendal-java");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void retiredProviderHasNoRegistrationSourcesOrRuntimeBinding() throws IOException {
        assertFalse(Files.exists(Path.of(buildFile("storage-provider-opendal"))));
        assertTrue(filesUnder("storage-provider-opendal", "src").isEmpty());
        assertFalse(Files.readString(repoRoot().resolve("settings.gradle.kts")).contains("storage-provider-opendal"));
        assertFalse(Files.readString(Path.of(buildFile("modules/assets/storage-module"))).contains("project(\":render-module\")"));
        for (String retired : List.of("org.apache.opendal.Operator",
                "com.example.platform.storage.opendal.OpenDalStorageProvider",
                "com.example.platform.storage.contract.StorageProvider")) {
            org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                    () -> Class.forName(retired, false, getClass().getClassLoader()));
        }
    }

    @Test
    void authorityRenderOwnsNoCanonicalStorageContracts() {
        // Remaining storage contracts (namespace/error/provider/read/write/lease/...) must
        // all have left render authority — render/domain/storage must be empty.
        List<String> remaining = filesUnder("modules/rendering/render-module", "src/main/java/com/example/platform/render/domain/storage");
        assertTrue(remaining.isEmpty(),
                "All canonical storage contracts must leave render authority, remaining: " + remaining);
    }
}
