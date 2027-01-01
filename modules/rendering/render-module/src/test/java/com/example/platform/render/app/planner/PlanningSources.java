package com.example.platform.render.app.planner;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Use the active checkout only. A missing planner must fail the structural checks. */
final class PlanningSources {
    private PlanningSources() {}

    private static final Path ROOT = findRoot();
    private static final List<Path> JAVA = sources();
    private static final List<Path> PRODUCTION = JAVA.stream()
            .filter(path -> path.toString().replace('\\', '/').contains("/src/main/java/")).toList();

    private static Path findRoot() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.exists(p.resolve(".git")) && Files.isRegularFile(p.resolve("settings.gradle.kts"))) return p;
        }
        throw new IllegalStateException("Repository root not found");
    }

    private static List<Path> sources() {
        try (var files = Files.walk(ROOT)) {
            return files.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.startsWith(ROOT.resolve(".worktrees")))
                    .filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path repoRoot() { return ROOT; }
    static List<Path> allJavaFiles() { return JAVA; }

    static List<Path> productionJavaFiles() {
        assertTrue(PRODUCTION.stream().anyMatch(path -> path.endsWith("DefaultRenderPlanner.java")));
        return PRODUCTION;
    }

    static List<Path> plannerProductionFiles() {
        var render = ROOT.resolve("modules/rendering/render-module/src/main/java/com/example/platform/render");
        var contracts = ROOT.resolve("foundation/contracts/render-plan-contracts/src/main/java/com/example/platform/render/domain/renderplan");
        var sources = productionJavaFiles().stream()
                .filter(path -> path.startsWith(render.resolve("domain/renderplan"))
                        || path.startsWith(render.resolve("app/renderplan"))
                        || path.startsWith(render.resolve("app/planner")) || path.startsWith(contracts)).toList();
        for (var path : List.of(render.resolve("domain/renderplan/DefaultRenderPlanner.java"),
                render.resolve("domain/renderplan/RenderPlanningInput.java"),
                render.resolve("app/renderplan/RenderPlanningEntryService.java"), contracts.resolve("RenderNode.java"))) {
            assertTrue(sources.contains(path), () -> "Missing planning source " + ROOT.relativize(path));
        }
        return sources;
    }
}
