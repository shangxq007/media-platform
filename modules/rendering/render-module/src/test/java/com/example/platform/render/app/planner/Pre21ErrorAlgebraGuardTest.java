package com.example.platform.render.app.planner;

import static com.example.platform.render.app.planner.PlanningSources.*;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PRE-#21 W5 — error algebra ownership validation (C12).
 *
 * Verified ownership model:
 * - domain/orchestration modules own semantic failure categories (module-local
 *   ErrorCode enums: ArtifactErrorCode, ExecutionPlanErrorCode, TimelineError,
 *   OperationErrorCode, ...)
 * - provider adapters map provider-native errors at their storage and transport boundaries
 * - API layer owns transport mapping (GlobalExceptionHandler)
 *
 * Guards: no global mega ErrorCode type; no semantic switch inside the
 * provider-native code types stay in provider modules.
 */
class Pre21ErrorAlgebraGuardTest {

    @Test
    void noGlobalMegaErrorCodeAuthorityExists() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path f : productionJavaFiles()) {
            String name = f.getFileName().toString();
            if (name.matches("(?:Global|Mega|Universal)ErrorCode.*\\.java")) {
                violations.add(f.toString());
            }
        }
        assertEquals(List.of(), violations,
                "GLOBAL_MEGA_ERROR_CODE_AUTHORITY_COUNT must be 0 — no Global/Mega/Universal ErrorCode type");
    }

    @Test
    void semanticFailureCategoriesAreModuleOwned() throws IOException {
        // each module's ErrorCode enum lives in its own module (no single owner)
        List<String> moduleErrorCodes = new ArrayList<>();
        for (Path f : productionJavaFiles()) {
            String name = f.getFileName().toString();
            if (name.endsWith("ErrorCode.java") && !name.startsWith("Configurable")) {
                String p = f.toString();
                moduleErrorCodes.add(p.replace(repoRoot() + "/", "").split("/src/main/java/", 2)[0]);
            }
        }
        assertTrue(moduleErrorCodes.size() >= 6,
                "expected multiple module-owned ErrorCode enums, found " + moduleErrorCodes.size());
        assertTrue(moduleErrorCodes.stream().distinct().count() >= 5,
                "error codes must be spread across modules, not centralized");
    }

    @Test
    void providerNativeErrorMappersExistInProviderAdapters() throws IOException {
        boolean storageMapper = false;
        boolean restMapper = false;
        for (Path f : productionJavaFiles()) {
            String name = f.getFileName().toString();
            if (name.equals("S3BlobStorageProvider.java")) {
                String source = Files.readString(f);
                storageMapper = source.contains("isObjectNotFound(failure)") && source.contains("throw failure;");
            }
            if (name.equals("GlobalExceptionHandler.java")) restMapper = true;
        }
        assertTrue(storageMapper, "S3 must distinguish absence from native errors");
        assertTrue(restMapper, "API transport mapping must exist (GlobalExceptionHandler)");
    }

    @Test
    void semanticErrorAuthorityDoesNotImportProviderNativeTypes() throws IOException {
        // RED-6 detector: semantic failure authority layers must not import
        // provider-native packages (storage providers, render providers,
        // outbox coordination). Provider-native codes stay in adapters.
        List<String> violations = new ArrayList<>();
        for (Path f : productionJavaFiles()) {
            String p = f.toString();
            // semantic/domain error authorities: error type files only
            String name = f.getFileName().toString();
            boolean isSemanticAuthority = name.endsWith("ErrorCode.java")
                    || name.endsWith("Errors.java")
                    || (name.endsWith("Error.java") && !name.startsWith("Configurable"))
                    || name.equals("IrErrorCode.java");
            if (!isSemanticAuthority) {
                continue;
            }
            List<String> lines = Files.readAllLines(f);
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (!t.startsWith("import com.example.platform.")) {
                    continue;
                }
                if (t.contains(".storageprovider.") || t.contains(".provider.")
                        || t.contains("outbox.coordination") || t.contains("infrastructure.")) {
                    violations.add(f.getFileName() + ":" + (i + 1) + ": " + t);
                }
            }
        }
        assertEquals(List.of(), violations,
                "provider-native types must not be imported into semantic failure authority layers");
    }

    @Test
    void extentFailurePathUsesTypedReasonNotFreeTextAuthority() throws IOException {
        // The removed orchestrator no longer produces runtime facts. Keep the typed vocabulary
        // and verify the actual planning refusal as well as absence of legacy string factories.
        Path render = repoRoot().resolve("modules/rendering/render-module/src/main/java/com/example/platform/render");
        assertFalse(Files.exists(render.resolve("infrastructure/RenderOrchestrator.java")));
        String reason = Files.readString(render.resolve("infrastructure/RenderResultFailureReason.java"));
        assertTrue(reason.contains("enum RenderResultFailureReason"));
        assertTrue(reason.contains("RENDER_EXTENT_UNPROVEN"));
        assertTrue(reason.contains("RENDER_EXTENT_NOT_ACHIEVED"));
        String planner = Files.readString(render.resolve("domain/renderplan/DefaultRenderPlanner.java"));
        assertTrue(planner.contains("RenderPlanningDiagnosticCode.INVALID_RENDER_EXTENT"));
        for (var path : productionJavaFiles()) {
            if (!path.startsWith(render)) continue;
            String code = Files.readString(path);
            assertFalse(code.contains("failed(String jobId, String error)"), path::toString);
            assertFalse(code.contains("failed(String jobId, String error, RenderExecutionTrace"), path::toString);
            assertFalse(code.contains("hitReason.contains(") && code.contains("extent"), path::toString);
        }
    }

    @Test
    void typedFailureReasonHasNoProviderNativeImports() throws IOException {
        Path reason = repoRoot().resolve(
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/RenderResultFailureReason.java");
        assertTrue(Files.exists(reason), "RenderResultFailureReason must exist");
        String c = Files.readString(reason);
        assertFalse(c.contains("import com.example.platform.outbox"),
                "typed failure reason must not depend on outbox coordination");
        assertFalse(c.contains("import com.example.platform.storage"),
                "typed failure reason must not depend on storage providers");
        assertFalse(c.contains("import com.example.platform.render.infrastructure.provider"),
                "typed failure reason must not depend on provider runtime");
    }
}
