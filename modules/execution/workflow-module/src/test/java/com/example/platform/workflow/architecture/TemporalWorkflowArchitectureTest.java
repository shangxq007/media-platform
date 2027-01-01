package com.example.platform.workflow.architecture;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/** Parse the actual production inputs, including the application adapters, without linking
 * workflow-module back to platform-app. Parse only, with no processors or class generation. */
class TemporalWorkflowArchitectureTest {
    private static final Path ROOT = root();
    private static final Path WF = source("modules/execution/workflow-module", "workflow");
    private static final Path TEMPORAL = WF.resolve("temporal");
    private static final Path MEDIA = TEMPORAL.resolve("mediatask");
    private static final Path APP = ROOT.resolve("applications/platform-app/src/main/java/com/example/platform/runtime");
    private static final Path ADAPTER = APP.resolve("mediatask");
    private static final Path RENDER = source("modules/rendering/render-module", "render");
    private static final Path CAPABILITIES = ROOT.resolve("foundation/contracts/media-capability-contracts/src/main/java");
    private static final Path EXTENSION = source("providers/provider-plugin-runtime-module", "extension");
    private static final List<Path> WORKFLOWS = List.of(
            TEMPORAL.resolve("PlanWalkWorkflowImpl.java"),
            MEDIA.resolve("MediaTaskWorkflowImpl.java"),
            MEDIA.resolve("CapabilityExecutionWorkflowImpl.java"));

    private static Path root() {
        Path here = Path.of("").toAbsolutePath().normalize();
        Path dir = here.endsWith("workflow-module") ? here.resolve("../../..").normalize() : here;
        assertTrue(Files.isRegularFile(dir.resolve("settings.gradle.kts"))
                && Files.isRegularFile(dir.resolve("modules/execution/workflow-module/build.gradle.kts")),
                "Run from repository root or workflow-module, got " + here);
        return dir;
    }

    private static Path source(String module, String pkg) {
        return ROOT.resolve(module + "/src/main/java/com/example/platform/" + pkg);
    }

    private static String read(Path path) throws IOException {
        assertTrue(Files.isRegularFile(path), "Missing mandatory source " + path);
        String text = Files.readString(path);
        assertFalse(text.isBlank(), "Empty source " + path);
        return text;
    }

    private record Source(Path file, String code, ClassTree type) {
        void require(String fragment) {
            assertTrue(code.contains(fragment), file + " must contain " + fragment);
        }

        void reject(String rule, String regex) {
            var match = Pattern.compile(regex).matcher(code);
            if (match.find()) fail(rule + " forbidden edge in " + file + " at " + match.group());
        }
    }

    private static Source parse(Path file) throws IOException {
        read(file);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Architecture checks require a JDK");
        var errors = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(errors, null, null)) {
            var parser = (JavacTask) compiler.getTask(null, files, errors, List.of("-proc:none"),
                    null, files.getJavaFileObjects(file));
            var unit = parser.parse().iterator().next();
            assertTrue(errors.getDiagnostics().isEmpty(), file + " " + errors.getDiagnostics());
            String name = file.getFileName().toString().replace(".java", "");
            var type = unit.getTypeDecls().stream().filter(ClassTree.class::isInstance)
                    .map(ClassTree.class::cast).filter(t -> t.getSimpleName().contentEquals(name))
                    .findFirst().orElseThrow(() -> new AssertionError("Missing declaration " + file));
            // A configuration-only type can register properties without declaring methods.
            if (type.getMembers().isEmpty()) {
                assertTrue(name.equals("TemporalWorkflowStarter")
                        && type.getModifiers().toString().contains("@EnableConfigurationProperties"),
                        "No members in " + file);
            }
            return new Source(file, unit.getImports() + "\n" + unit.getTypeDecls(), type);
        }
    }

    private static final String PERSISTENCE = "\\.infrastructure\\.|org\\.springframework\\.(data|jdbc)"
            + "|org\\.jooq|java\\.sql|jakarta\\.persistence|\\w*Repository\\b|\\b(DSLContext|JdbcTemplate|EntityManager)\\b";
    private static final String EDIT = "Timeline|\\.timeline\\.|ProductRuntimeService|\\.product\\.|applyCommand\\(";
    private static final String IMPLEMENTATION = "\\.render\\.(app|infrastructure|domain)\\.";

    @Test
    void arT1_workflowImpls_doNotImportRepositories() throws IOException {
        for (Path path : WORKFLOWS) {
            Source workflow = parse(path);
            workflow.require("@WorkflowImpl");
            workflow.require("Workflow.newActivityStub");
            workflow.require("implements " + workflow.type().getSimpleName().toString().replace("Impl", ""));
            workflow.reject("AR-T1", PERSISTENCE + "|WorkflowRunStore");
        }
    }

    @Test
    void arT2_workflowImpls_noNetworkFilesystemProcessIo() throws IOException {
        for (Path path : WORKFLOWS) {
            // The retry policy names one exception class. No concurrent primitive is permitted.
            parse(path).reject("AR-T2", "java\\.(net|io|nio\\.file)\\.|\\b(ProcessBuilder|Runtime|Thread)\\b"
                    + "|java\\.util\\.concurrent\\.(?!CancellationException\\.class\\.getName\\(\\))");
        }
    }

    @Test
    void arT3_workflowImpls_noRenderImplementationDependency() throws IOException {
        for (Path path : WORKFLOWS) parse(path).reject("AR-T3", IMPLEMENTATION);
    }

    @Test
    void arT4_workflowImpls_noTimelineOrProductWrites() throws IOException {
        for (Path path : WORKFLOWS) parse(path).reject("AR-T4", EDIT + "|OperationInvocationPort");
    }

    @Test
    void arT5_activities_usePortsOnly() throws IOException {
        for (Path path : List.of(ADAPTER.resolve("MediaTaskActivitiesAdapter.java"),
                ADAPTER.resolve("CapabilityExecutionActivity.java"), ADAPTER.resolve("MediaTaskActivity.java"),
                WF.resolve("run/WorkflowActivities.java"), WF.resolve("run/CreativeResults.java"),
                WF.resolve("run/WorkflowRunProjections.java"), APP.resolve("shot/ShotWorkflowWorker.java"))) {
            parse(path).reject("AR-T5", PERSISTENCE + "|" + EDIT + "|" + IMPLEMENTATION);
        }
        var adapter = parse(ADAPTER.resolve("MediaTaskActivitiesAdapter.java"));
        adapter.require("implements MediaTaskActivities");
        adapter.require("render.api.GraphRenderLifecycle");
        adapter.require("ArtifactApplicationQuery");
        parse(ADAPTER.resolve("CapabilityExecutionActivity.java")).require("CapabilityExecutionCompletionPort");
        parse(WF.resolve("run/WorkflowActivities.java")).require("OperationInvocationPort");
        parse(WF.resolve("run/CreativeResults.java")).require("implements PlanWalkActivities");
    }

    private static List<Path> sources(Path dir) throws IOException {
        assertTrue(Files.isDirectory(dir), "Missing source root " + dir);
        try (var paths = Files.walk(dir)) {
            var files = paths.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            assertTrue(files.stream().anyMatch(p -> !p.endsWith("package-info.java")), "No Java sources in " + dir);
            return files;
        }
    }

    @Test
    void arT6_temporalSdk_doesNotLeakIntoUnrelatedDomains() throws IOException {
        for (Path dir : List.of(RENDER, EXTENSION, CAPABILITIES, WF.resolve("definition/domain"))) {
            for (Path file : sources(dir)) assertFalse(read(file).contains("io.temporal"), "AR-T6 " + file);
        }
    }

    @Test
    void arT7_workflowModule_exposesNoBusinessAuthorityTypes() throws IOException {
        for (Path path : sources(TEMPORAL)) {
            if (!path.endsWith("package-info.java")) {
                parse(path).reject("AR-T7", IMPLEMENTATION + "|" + EDIT + "|PluginRegistry");
            }
        }
        parse(MEDIA.resolve("MediaTaskWorkflow.java")).require("BoundGraphReference");
        parse(MEDIA.resolve("PreparedTaskRef.java")).require("GraphRenderLifecycle.Execution");
    }

    @Test
    void arT8_extensionModule_hasNoTemporalDependency() throws IOException {
        for (Path file : sources(CAPABILITIES)) assertFalse(read(file).contains("io.temporal"), "AR-T8 " + file);
        assertFalse(read(ROOT.resolve("foundation/contracts/media-capability-contracts/build.gradle.kts")).contains("io.temporal"), "AR-T8 build");
        for (Path file : sources(EXTENSION)) assertFalse(read(file).contains("io.temporal"), "AR-T8 " + file);
        assertFalse(read(ROOT.resolve("providers/provider-plugin-runtime-module/build.gradle.kts")).contains("io.temporal"), "AR-T8 build");
    }

    @Test
    void arT9_w2UserWorkflowDefinition_absent() throws IOException {
        // The W1-only package remains prohibited. The accepted W2 owner is definition/domain.
        assertFalse(Files.exists(WF.resolve("userdefinition")), "AR-T9 duplicate definition authority");
        parse(WF.resolve("definition/domain/UserWorkflowDefinition.java")).require("version");
        parse(WF.resolve("definition/app/UserWorkflowDefinitionService.java")).require("UserWorkflowDefinitionRepository");
    }

    @Test
    void arT10_noRawTimelineOrLargeDocumentsInWorkflowSignatures() throws IOException {
        var files = sources(TEMPORAL);
        for (Path path : files) {
            if (path.endsWith("package-info.java")) continue;
            parse(path).reject("AR-T10", "(?i)timelineJson|TimelineDocument|RenderExecutionPlan|byte\\s*\\[|org\\.jooq"
                    + "|graphJson|rawPayload|mediaBytes|documentJson");
        }
        // Plan/cursor/result JSON belong only to the accepted process contract.
        contract(TEMPORAL, "PlanWalkWorkflow", "execute", "release", "cancelRun");
        contract(TEMPORAL, "PlanWalkActivities", "invoke", "waiting", "stepCompleted", "terminal");
        contract(TEMPORAL, "ShotResultActivities", "stepCompleted", "terminal");
        contract(MEDIA, "MediaTaskWorkflow", "run");
        contract(MEDIA, "MediaTaskActivities", "prepareTask", "locateRender", "executeTask",
                "completeTask", "failPlacement", "failTask");
        contract(MEDIA, "CapabilityExecutionWorkflow", "run");
        contract(MEDIA, "CapabilityExecutionActivities", "locateCapability", "executeCapability", "failCapability");
        MediaReferenceBoundary.check(ROOT);
        parse(source("modules/rendering/media-execution-plan-module", "execution/binding/BoundGraphReference.java"))
                .reject("AR-T10", "(?i)Json|byte\\s*\\[|Document|Payload");
    }

    private static void contract(Path dir, String name, String... methods) throws IOException {
        Source api = parse(dir.resolve(name + ".java"));
        api.require(name.endsWith("Workflow") ? "@WorkflowInterface" : "@ActivityInterface");
        var declarations = api.type().getMembers().stream().filter(MethodTree.class::isInstance)
                .map(MethodTree.class::cast).toList();
        assertEquals(methods.length, declarations.size(), name);
        assertEquals(Set.of(methods), declarations.stream().map(m -> m.getName().toString()).collect(Collectors.toSet()), name);
        for (var method : declarations) {
            for (var parameter : method.getParameters()) {
                String argument = parameter.getName().toString();
                if (argument.endsWith("Json")) {
                    assertTrue(dir.equals(TEMPORAL) && switch (method.getName().toString()) {
                        case "execute" -> Set.of("planJson", "cursorJson").contains(argument);
                        case "invoke" -> argument.equals("planJson");
                        case "stepCompleted" -> argument.equals("resultJson");
                        default -> false;
                    }, "AR-T10 unapproved inline content in " + method);
                }
            }
        }
        if (dir.equals(MEDIA)) api.reject("AR-T10", "(?i)json|document|payload|\\bObject\\b|\\bMap\\b");
    }

    @Test
    void arT10b_dormantPipelineRawJsonStaysExcludedAndUnregistered() throws IOException {
        for (Path dir : List.of(WF, APP)) {
            for (Path file : sources(dir)) {
                assertFalse(file.endsWith("RenderPipelineWorkflowImpl.java"), "AR-T10b " + file);
                assertFalse(read(file).contains("RenderPipelineWorkflow"), "AR-T10b registration " + file);
            }
        }
    }

    @Test
    void mediaBoundaryRejectsMissingRootsAndUnresolvedResults(@org.junit.jupiter.api.io.TempDir Path empty)
            throws IOException {
        var wrong = assertThrows(AssertionError.class, () -> MediaReferenceBoundary.check(empty));
        assertTrue(wrong.getMessage().contains("AR-T10 missing source root"));
        for (Path dir : MediaReferenceBoundary.sourceRoots(empty)) Files.createDirectories(dir);
        var destination = Files.createDirectories(empty.resolve(ROOT.relativize(MEDIA)));
        try (var sources = Files.list(MEDIA)) {
            for (var source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (!source.endsWith("MediaTaskWorkflowResult.java"))
                    Files.copy(source, destination.resolve(source.getFileName()));
            }
        }
        var unresolved = assertThrows(AssertionError.class, () -> MediaReferenceBoundary.check(empty));
        assertTrue(unresolved.getMessage().contains("AR-T10 unresolved media contract"));
        assertTrue(unresolved.getMessage().contains("MediaTaskWorkflowResult"));
    }
}
