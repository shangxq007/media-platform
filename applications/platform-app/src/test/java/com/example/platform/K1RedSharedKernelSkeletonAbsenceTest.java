package com.example.platform;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * K1 RED absence guards (K1-RED-01..04). Source-scanning: the legacy pre-PRV2
 * capability/runtime skeleton must be ABSENT from the repository's src/main.
 *
 * <p>These are RED on the deleted skeleton (commit 1); they only turn GREEN once
 * the legacy capability family is fully retired and its spring stereotypes are
 * gone from shared-kernel.</p>
 */
class K1RedSharedKernelSkeletonAbsenceTest {

    static final Path ROOT = repositoryRoot();

    private static Path repositoryRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isRegularFile(p.resolve("settings.gradle.kts"))) p = p.getParent();
        if (p == null) throw new IllegalStateException("settings.gradle.kts not found");
        return p;
    }

    private static final List<Path> SOURCES = productionSources();

    private static List<Path> productionSources() {
        // Include the optional adapter and nested graph project as well as default projects.
        var files = new java.util.ArrayList<Path>();
        try (var builds = Files.find(ROOT, 4, (path, attrs) -> attrs.isRegularFile()
                && path.endsWith("build.gradle.kts"))) {
            for (var build : builds.sorted().toList()) {
                Path dir = build.resolveSibling("src/main/java");
                if (!Files.isDirectory(dir)) continue;
                try (Stream<Path> entries = Files.walk(dir)) {
                    entries.filter(Files::isRegularFile).filter(f -> f.toString().endsWith(".java"))
                            .map(ROOT::relativize).forEach(files::add);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (String project : List.of("applications/platform-app", "foundation/shared-kernel", "modules/rendering/render-module", "foundation/platform-algorithms/graph")) {
            assertTrue(files.stream().anyMatch(path -> path.startsWith(project)), "No production Java in " + project);
        }
        System.out.println("K1 production Java files scanned " + files.size());
        return List.copyOf(files);
    }

    private static final List<String> RETIRED = List.of(
            "shared.capability.AutomationFlow", "AutomationFlowDryRun", "AutomationExecutionTrace",
            "AutomationFlowValidation", "shared.capability.registry", "shared.capability.InvocationContext",
            "shared.capability.ProviderCapabilities", "shared.capability.ExtensionProvider",
            "shared.capability.ArtifactRef");
    private static final java.util.Map<String, List<Path>> HITS = scan();

    private static java.util.Map<String, List<Path>> scan() {
        var hits = new java.util.HashMap<String, List<Path>>();
        for (Path file : SOURCES) {
            String source = read(file);
            for (String token : RETIRED) {
                if (source.contains(token)) hits.computeIfAbsent(token, ignored -> new java.util.ArrayList<>()).add(file);
            }
        }
        return hits;
    }

    private static String read(Path file) {
        try {
            return Files.readString(ROOT.resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void assertAbsent(String... tokens) {
        for (String token : tokens) {
            assertTrue(RETIRED.contains(token), "Token absent from scan " + token);
            assertTrue(!HITS.containsKey(token), () -> token + " still occurs in " + HITS.get(token));
        }
    }

    /** K1-RED-01: legacy AutomationFlow family absent from src/main. */
    @Test
    void k1Red01_automationFlowFamilyAbsent() {
        assertAbsent("shared.capability.AutomationFlow", "AutomationFlowDryRun",
                "AutomationExecutionTrace", "AutomationFlowValidation");
    }

    /** K1-RED-02: legacy capability registries absent from src/main. */
    @Test
    void k1Red02_capabilityRegistriesAbsent() {
        assertAbsent("shared.capability.registry");
    }

    /** K1-RED-03: duplicate invocation/runtime vocabulary absent from src/main. */
    @Test
    void k1Red03_invocationRuntimeVocabularyAbsent() {
        assertAbsent("shared.capability.InvocationContext", "shared.capability.ProviderCapabilities",
                "shared.capability.ExtensionProvider");
    }

    /** K1-RED-04: no application/runtime SKELETON authority in shared-kernel. */
    @Test
    void k1Red04_noSkeletonAuthorityInSharedKernel() {
        Pattern stereotype = Pattern.compile("@(?:org\\.springframework\\.[\\w.]+\\.)?(?:Component|Service|RestController|Repository)");
        var nonRetained = SOURCES.stream().filter(path -> path.startsWith("foundation/shared-kernel"))
                .filter(path -> stereotype.matcher(read(path)).find()).toList();
        assertTrue(nonRetained.isEmpty(),
                "K1-RED-04: shared-kernel must contain no skeleton spring beans; unexpected: " + nonRetained);
    }
}
