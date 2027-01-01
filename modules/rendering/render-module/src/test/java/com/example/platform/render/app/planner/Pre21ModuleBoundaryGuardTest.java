package com.example.platform.render.app.planner;

import static com.example.platform.render.app.planner.PlanningSources.*;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PRE-#21 W3 — module boundary guard (C6).
 *
 * CRITICAL_CROSS_MODULE_INTERNAL_ACCESS_COUNT = 0 for the retired
 * timeline.internal package (renamed to timeline.diff.merge in W3). Any
 * reference to the old internal package name fails the guard.
 *
 * Also asserts the static Modulith snapshot has been retired (no stale
 * generated snapshot posing as verification authority).
 */
class Pre21ModuleBoundaryGuardTest {

    @Test
    void renderDoesNotChooseExecutionLocation() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "com.example.platform.render.infrastructure.ExecutionMode", false, getClass().getClassLoader()));
    }

    @Test
    void noReferenceToRetiredTimelineInternalPackage() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path f : allJavaFiles()) {
            if (f.getFileName().toString().equals("Pre21ModuleBoundaryGuardTest.java")) {
                continue; // guard test itself references the retired name in assertions
            }
            List<String> lines = Files.readAllLines(f);
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (t.startsWith("//") || t.startsWith("*")) {
                    continue;
                }
                if (t.contains("com.example.platform.timeline.internal")
                        || t.contains("timeline.internal.")) {
                    violations.add(f.getFileName() + ":" + (i + 1) + ": " + t);
                }
            }
        }
        assertEquals(List.of(), violations,
                "CRITICAL_CROSS_MODULE_INTERNAL_ACCESS_COUNT must be 0 — timeline.internal is retired");
    }

    @Test
    void staticModulithSnapshotIsNotCommitted() throws IOException {
        // ModulithDocumentationGenerationTest regenerates the architecture map
        // at test time; the committed static snapshot (91 files) was retired.
        // Guard: no generated/modulith file may be git-tracked.
        var process = new ProcessBuilder("git", "-C", repoRoot().toString(), "ls-files",
                "applications/platform-app/docs/architecture/maps/generated/modulith")
                .redirectErrorStream(true).start();
        String out;
        try (var input = process.getInputStream()) {
            out = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        try {
            assertEquals(0, process.waitFor(), "Unable to inspect tracked snapshots");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        assertTrue(out.isBlank(), "Retired application-local snapshot is tracked " + out);
    }

    @Test
    void mergeSemanticSurfaceIsInDiffMergePackage() throws IOException {
        Path mergePkg = repoRoot().resolve("modules/editing/timeline-module/src/main/java/com/example/platform/timeline/diff/merge");
        assertTrue(Files.isDirectory(mergePkg), "timeline.diff.merge package must exist");
        for (String type : List.of("EntityKind", "EntityRef", "ReviewDecision", "ReviewThread", "SemanticChange",
                "SemanticChangeType", "SemanticDiffResult", "TimelineComment", "TimelineConflict",
                "TimelineConflictType", "TimelineMergeRequest", "TimelineMergeResult", "TimelineMergeSide",
                "TimelineMergeSummary", "TimelineResolutionIntent", "TimelineReview")) {
            var file = mergePkg.resolve(type + ".java");
            assertTrue(Files.readString(file).contains("package com.example.platform.timeline.diff.merge;"), type);
        }
        try (Stream<Path> walk = Files.walk(mergePkg)) {
            long n = walk.filter(Files::isRegularFile).count();
            assertTrue(n >= 16, "expected the 16 semantic merge types, found " + n);
        }
    }
}
