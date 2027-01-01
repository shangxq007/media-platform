package com.example.platform.workflow.architecture;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/** AR-T10. Follow the declarations on both sides of media queue boundaries.
 * Only media references belong here. PlanWalk's plan, cursor and projection results
 * are a separate process protocol checked by TemporalWorkflowArchitectureTest. */
final class MediaReferenceBoundary {
    private static final String MEDIA = "com.example.platform.workflow.temporal.mediatask.";
    private static final List<String> INTERFACES = List.of(
            "MediaTaskWorkflow", "MediaTaskActivities", "CapabilityExecutionWorkflow", "CapabilityExecutionActivities");

    private final JavacTask task;
    private final Set<String> visited = new HashSet<>();
    private final Set<String> active = new HashSet<>();

    private MediaReferenceBoundary(JavacTask task) {
        this.task = task;
    }

    static List<Path> sourceRoots(Path root) {
        return List.of("modules/execution/workflow-module", "modules/rendering/media-execution-plan-module", "modules/rendering/render-module",
                        "modules/assets/artifact-module", "foundation/shared-kernel").stream()
                .map(module -> root.resolve(module + "/src/main/java")).toList();
    }

    static void check(Path root) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "AR-T10 requires javac");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, null, null)) {
            // Match the production roots registered as temporalArchitectureSources in Gradle.
            // Do not let a previously compiled DTO satisfy a missing source.
            var roots = sourceRoots(root);
            for (Path dir : roots) assertTrue(Files.isDirectory(dir), "AR-T10 missing source root " + dir);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, roots);
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of(
                    location(io.temporal.workflow.WorkflowInterface.class)));
            var paths = INTERFACES.stream().map(name -> roots.getFirst()
                    .resolve(MEDIA.replace('.', '/') + name + ".java")).toList();
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("-proc:none", "-implicit:none"), null, files.getJavaFileObjectsFromPaths(paths));
            task.analyze();
            var errors = diagnostics.getDiagnostics().stream()
                    .filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
            assertTrue(errors.isEmpty(), () -> "AR-T10 unresolved media contract " + errors);
            var boundary = new MediaReferenceBoundary(task);
            for (String name : INTERFACES) {
                TypeElement api = task.getElements().getTypeElement(MEDIA + name);
                assertNotNull(api, "AR-T10 missing " + name);
                assertTrue(api.getInterfaces().isEmpty(), "AR-T10 uninspected superinterface " + name);
                var methods = ElementFilter.methodsIn(api.getEnclosedElements());
                assertFalse(methods.isEmpty(), "AR-T10 empty " + name);
                for (var method : methods) {
                    var at = name + "." + method.getSimpleName();
                    for (var arg : method.getParameters()) {
                        boundary.inspect(arg.asType(), arg.getSimpleName().toString(), at);
                    }
                    // The capability workflow's return is its existing completion status.
                    if (method.getReturnType().getKind() != javax.lang.model.type.TypeKind.VOID) {
                        boundary.inspect(method.getReturnType(),
                                at.equals("CapabilityExecutionWorkflow.run") ? "status" : "result", at);
                    }
                }
            }
        }
    }

    private static Path location(Class<?> dependency) {
        try {
            return Path.of(dependency.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new AssertionError("AR-T10 dependency " + dependency.getName(), e);
        }
    }

    // Long generations, cancellation flags, scoped identifiers/references, digests, and
    // the existing bounded routing/status vocabulary. No arbitrary new text leaves.
    private static boolean reference(String name) {
        return name.matches("[a-zA-Z][a-zA-Z0-9]*(Id|Digest|Ref)s?")
                || Set.of("tenant", "project", "execution", "status", "reason", "queue", "code", "failureCode")
                        .contains(name);
    }

    private void inspect(TypeMirror type, String name, String path) {
        String at = path + "." + name;
        String message = "AR-T10 unapproved media value " + type + " at " + at;
        if (type.getKind() == javax.lang.model.type.TypeKind.LONG) {
            assertTrue(name.equals("generation") || name.endsWith("Generation"), message);
            return;
        }
        if (type.getKind() == javax.lang.model.type.TypeKind.BOOLEAN) {
            assertEquals("cancelled", name, message);
            return;
        }
        var declared = assertInstanceOf(DeclaredType.class, type, message);
        var owner = (TypeElement) declared.asElement();
        var qualified = owner.getQualifiedName().toString();
        if (qualified.equals("java.lang.String")) {
            assertTrue(reference(name), message);
            return;
        }
        if (Set.of("java.util.List", "java.util.Set", "java.util.Optional").contains(qualified)) {
            assertEquals(1, declared.getTypeArguments().size(), message);
            inspect(declared.getTypeArguments().getFirst(), name, path);
            return;
        }
        assertEquals(ElementKind.RECORD, owner.getKind(), message);
        assertNotNull(Trees.instance(task).getPath(owner), "AR-T10 missing DTO source " + qualified);
        assertEquals(owner.getTypeParameters().size(), declared.getTypeArguments().size(), message);
        if (!visited.add(type.toString())) return;
        // A recurring declaration with ever-expanding generic arguments has no finite closure.
        assertTrue(active.add(qualified), "AR-T10 expanding recursive media type " + at);
        assertFalse(owner.getRecordComponents().isEmpty(), message);
        for (var field : owner.getRecordComponents()) {
            var accessor = (javax.lang.model.type.ExecutableType)
                    task.getTypes().asMemberOf(declared, field.getAccessor());
            inspect(accessor.getReturnType(), field.getSimpleName().toString(), at);
        }
        active.remove(qualified);
    }
}
