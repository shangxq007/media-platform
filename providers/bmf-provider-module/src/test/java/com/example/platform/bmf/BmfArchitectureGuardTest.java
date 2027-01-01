package com.example.platform.bmf;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import com.example.platform.workerfabric.domain.RuntimeDependencyFingerprint;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BmfArchitectureGuardTest {

    private static final List<String> CORE_MODULES = List.of(
            "applications/platform-app",
            "modules/editing/timeline-module",
            "modules/rendering/render-module",
            "modules/editing/operation-module",
            "modules/rendering/media-execution-plan-module",
            "modules/execution/worker-fabric-module",
            "foundation/contracts/media-capability-contracts",
            "providers/provider-plugin-runtime-module");

    @Test
    void production_has_no_ambient_runtime_authority_h1_shadow_or_plugin_contribution()
            throws Exception {
        Path root = repositoryRoot();
        String production = readJava(root.resolve("providers/bmf-provider-module/src/main/java"));
        String build = Files.readString(root.resolve("providers/bmf-provider-module/build.gradle.kts"));

        List<String> ambientRuntimeAuthorities = List.of(
                "ProcessBuilder",
                "Runtime.getRuntime",
                "System.getenv",
                "System.getProperty",
                "System.setProperty",
                "user.dir",
                " which ",
                "/usr/bin/ffmpeg",
                "/usr/local",
                "/opt/",
                "/nix/store",
                "RuntimeProbe",
                "runtimeProbe",
                "ExecutablePath",
                "executablePath",
                "shellCommand",
                "ProviderPluginRuntimeContext",
                "c39146c636c6b2b68ffaf741095ce737bf123254");
        long ambientAuthorityCount = ambientRuntimeAuthorities.stream()
                .filter(production::contains)
                .count();
        assertThat(ambientAuthorityCount)
                .as("forbidden ambient runtime authority token count")
                .isZero();

        long sharedShadowDeclarationCount = List.of(
                        "RuntimeDependencyRequirement",
                        "RuntimeDependencyObservation",
                        "RuntimeDependencyFingerprint",
                        "RuntimeDependencyMatcher",
                        "RuntimeDependencyMatchResult",
                        "ProviderHardwareRequirement",
                        "ProviderHardwareObservation",
                        "WorkerRuntimeId")
                .stream()
                .mapToLong(name -> declarationCount(production, name))
                .sum();
        assertThat(sharedShadowDeclarationCount)
                .as("forbidden H1 shared-type shadow declaration count")
                .isZero();

        assertThat(production)
                .doesNotContain(
                        "org.pf4j",
                        "ProviderPlugin",
                        "ProviderPluginContribution",
                        "Timeline",
                        "RenderGraph",
                        "LogicalExecutionGraph",
                        "ExecutableTaskGraph");
        assertThat(build)
                .doesNotContain("org.pf4j", "pf4j", "provider-plugin-runtime-module");
        assertThat(Files.exists(root.resolve("providers/bmf-provider-module/src/main/resources")))
                .isFalse();
    }

    @Test
    void runtime_evidence_types_claim_no_h1_or_semantic_execution_authority() throws Exception {
        Path root = repositoryRoot();
        String production = readJava(root.resolve("providers/bmf-provider-module/src/main/java"));

        List<String> forbiddenClaims = List.of(
                "ProviderRuntimeBundleId",
                "RuntimeEligibility",
                "CAN_RUN",
                "GaussianBlur",
                "Gaussian blur",
                "semantic conformance",
                "OutputEquivalence",
                "output equivalence",
                "BmfGpu",
                "GPU",
                "OpenCue");
        long forbiddenClaimCount = forbiddenClaims.stream().filter(production::contains).count();
        assertThat(forbiddenClaimCount)
                .as("forbidden bundle/eligibility/semantic/GPU/OpenCue claim token count")
                .isZero();

        List<String> forbiddenAssessmentAuthority = List.of(
                "eligibility",
                "canrun",
                "workerruntime",
                "physicalhost",
                "device",
                "capacity",
                "reservation",
                "observedusage");
        for (RecordComponent component :
                BmfCpuRuntimeDependencyAssessment.class.getRecordComponents()) {
            String signature = (component.getName() + " " + component.getType().getName())
                    .toLowerCase();
            assertThat(signature)
                    .as("provider-local assessment component authority")
                    .doesNotContain(forbiddenAssessmentAuthority.toArray(String[]::new));
        }
    }

    @Test
    void dependency_fingerprint_is_derived_from_runtime_observation_not_frozen_per_worker()
            throws Exception {
        assertThat(Arrays.stream(BmfCpuProvider.class.getDeclaredFields())
                .map(Field::getName)).doesNotContain("EXPECTED_RUNTIME_DEPENDENCY_FINGERPRINT");
        assertThat(RuntimeDependencyFingerprint.class.isRecord()).isTrue();
    }

    @Test
    void native_plan_has_no_graph_or_canonical_leak_fields() {
        List<Field> instanceFields = Arrays.stream(BmfCpuTranscodePlan.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .toList();

        assertThat(instanceFields).extracting(Field::getName)
                .containsExactlyInAnyOrder("executableTaskId", "providerBindingPin", "operation",
                        "inputId", "outputId", "sourceWindow",
                        "compositeInputs", "compositeDuration", "compositeFrameRate", "raster", "subtitles", "representation", "pictureProcessing", "stagePolicy");
        assertThat(BmfCpuTranscodePlan.class.getRecordComponents()).filteredOn(c -> c.getName().equals("representation"))
                .singleElement().satisfies(c -> assertThat(c.getType()).isEqualTo(com.example.platform.execution.planning.SourceRepresentationProfile.class));
        assertThat(BmfCpuTranscodePlan.class.getRecordComponents()).filteredOn(c -> c.getName().equals("pictureProcessing"))
                .singleElement().satisfies(c -> assertThat(c.getType()).isEqualTo(com.example.platform.execution.planning.PictureProcessing.class));

        // Only the bounded raster recipe and timing enter this provider-facing
        // plan. The canonical Timeline or text style model never crosses this seam.
        var rasterComponents = com.example.platform.render.domain.renderplan
                .TimedTextMaterializationRequirement.CueRaster.class.getRecordComponents();
        assertThat(Arrays.stream(rasterComponents).map(c -> c.getName() + ":" + c.getType().getSimpleName()))
                .containsExactly("firstFrame:long", "endFrame:long", "start:MediaTime",
                        "elapsed:MediaTime", "samples:String", "recipe:BlockRasterRecipe", "fade:FadeRaster", "decoration:DecorationRaster", "animation:AnimationRaster");
        var phases = com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.AnimationRaster.class.getRecordComponents();
        assertThat(Arrays.stream(phases).map(c -> c.getName() + ":" + c.getType().getSimpleName()))
                .containsExactly("cueDuration:MediaTime", "entranceDuration:MediaTime", "exitDuration:MediaTime",
                        "fadeIn:boolean", "slideHeightMicros:int");
        assertThat(BmfCpuTranscodePlan.class.getRecordComponents())
                .filteredOn(c -> c.getName().equals("subtitles"))
                .singleElement().satisfies(c -> assertThat(c.getGenericType().getTypeName())
                        .isEqualTo("java.util.List<" + rasterComponents[0].getDeclaringRecord().getName() + ">"));
        assertThat(BmfCpuTranscodePlan.VideoPlacement.class.getRecordComponents())
                .allSatisfy(component -> assertThat(component.getType()).isEqualTo(double.class));
        for (Field field : instanceFields) {
            assertThat(field.getName().toLowerCase())
                    .as("provider-local plan component must not leak graph/canonical authority")
                    .doesNotContain("graph", "sql", "providerid", "worker", "device", "node", "layer");
        }
    }

    @Test
    void canonical_and_h1_modules_have_no_reverse_bmf_dependency_or_import() throws Exception {
        Path root = repositoryRoot();
        // EP05 (owner-approved revision, MODULE_BOUNDARY_CONSOLIDATION_R1): the generic provider
        // host is provider-neutral. The BMF contribution lives in the dedicated bridge module
        // (bmf-provider-plugin-module) which depends on both the host SPI and the BMF engine; the
        // host and BMF must not depend on each other in either direction.
        assertThat(Files.readString(root.resolve("providers/provider-plugin-runtime-module/build.gradle.kts")))
                .doesNotContain("bmf-provider-module")
                .doesNotContain("bmf-provider-plugin-module");
        for (String module : CORE_MODULES) {
            Path moduleRoot = root.resolve(module);
            if (module.equals("providers/provider-plugin-runtime-module")) {
                // Host production must stay free of the BMF engine (no import) even though it is
                // listed in CORE_MODULES; its build-file neutrality is asserted above.
                assertThat(readJava(moduleRoot.resolve("src/main/java")))
                        .as("provider host production import")
                        .doesNotContain("com.example.platform.bmf.")
                        .doesNotContain("import com.example.platform.bmf;");
                continue;
            }
            assertThat(Files.readString(moduleRoot.resolve("build.gradle.kts")))
                    .as("%s build dependency", module)
                    .doesNotContain("bmf-provider-module");
            assertThat(readJava(moduleRoot.resolve("src/main/java")))
                    .as("%s production import", module)
                    .doesNotContain("com.example.platform.bmf.")
                    .doesNotContain("import com.example.platform.bmf;");
        }
        // The bridge owns the only BMF <-> provider-plugin connection.
        String bridgeBuild = Files.readString(root.resolve("providers/bmf-provider-plugin-module/build.gradle.kts"));
        assertThat(bridgeBuild)
                .contains("provider-plugin-runtime-module")
                .contains("bmf-provider-module");
        assertThat(readJava(root.resolve("providers/bmf-provider-plugin-module/src/main/java")))
                .as("bridge production contribution")
                .contains("ProviderPluginContribution");
        // The engine module never depends on the host or the bridge.
        String bmfBuild = Files.readString(root.resolve("providers/bmf-provider-module/build.gradle.kts"));
        assertThat(bmfBuild)
                .doesNotContain("provider-plugin-runtime-module")
                .doesNotContain("bmf-provider-plugin-module");
    }

    @Test
    void canonical_and_h1_modules_have_zero_bmf_private_topology() throws Exception {
        Path root = repositoryRoot();
        List<String> canonicalH1SourceRoots = List.of(
                "modules/editing/timeline-module/src/main/java",
                "modules/editing/operation-module/src/main/java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/renderplan",
                "modules/rendering/media-execution-plan-module/src/main/java",
                "modules/execution/worker-fabric-module/src/main/java",
                "foundation/contracts/media-capability-contracts/src/main/java",
                "providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension");
        List<String> bmfTopologyTokens = List.of(
                "BmfGraph",
                "BmfNode",
                "BmfEdge",
                "BmfModule",
                "bmf.graph",
                "bmf.node",
                "bmf.edge",
                "bmf.module");
        long topologyCount = 0;
        for (String sourceRoot : canonicalH1SourceRoots) {
            String production = readJava(root.resolve(sourceRoot));
            topologyCount += bmfTopologyTokens.stream().filter(production::contains).count();
        }
        assertThat(topologyCount).as("canonical/H1 BMF topology token count").isZero();
    }

    @Test
    void clean_forward_ledger_remains_the_frozen_classified_65_path_universe()
            throws Exception {
        String ledger = Files.readString(repositoryRoot().resolve(
                "docs/architecture/governance/h2-bmf-clean-forward-disposition-v1.json"));

        assertThat(ledger)
                .contains(
                        "\"targeted_universe_path_count\": 65",
                        "\"unclassified\": 0",
                        "\"UNCLASSIFIED\": 0");
        assertThat(countOccurrences(ledger, "\"disposition\":"))
                .as("materialized ledger classified row count")
                .isEqualTo(65);
    }

    @Test
    void settings_and_module_source_inventory_are_exact() throws Exception {
        Path root = repositoryRoot();
        String settings = Files.readString(root.resolve("settings.gradle.kts"));
        assertThat(countOccurrences(settings, "\"bmf-provider-module\""))
                .isEqualTo(1);

        assertThat(relativeJavaFiles(
                        root.resolve("providers/bmf-provider-module/src/main/java"),
                        root.resolve("providers/bmf-provider-module")))
                .containsExactlyInAnyOrder(
                        "src/main/java/com/example/platform/bmf/BmfCpuProvider.java",
                        "src/main/java/com/example/platform/bmf/BmfOperation.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuTranscodePlan.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuTranscodeLowerer.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuRuntimeAdapter.java",
                        "src/main/java/com/example/platform/bmf/BmfReversePictureWorkspace.java",
                        "src/main/java/com/example/platform/bmf/BmfStagePlacement.java",
                        "src/main/java/com/example/platform/bmf/BmfGraphEntry.java",
                        "src/main/java/com/example/platform/bmf/BmfOperatorBundle.java",
                        "src/main/java/com/example/platform/bmf/BmfSandboxWorkspace.java",
                        "src/main/java/com/example/platform/bmf/BmfSandboxExecutionPolicyResolver.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuRuntimeBindingFactory.java",
                        "src/main/java/com/example/platform/bmf/BmfRuntimeBundleVerifier.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuRuntimeDependencyAssessment.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuRuntimeEvidenceAssessor.java",
                        "src/main/java/com/example/platform/bmf/BmfCpuRuntimeEvidenceIssue.java",
                        "src/main/java/com/example/platform/bmf/package-info.java");
        assertThat(relativeJavaFiles(
                        root.resolve("providers/bmf-provider-module/src/test/java"),
                        root.resolve("providers/bmf-provider-module")))
                .containsExactlyInAnyOrder(
                        "src/test/java/com/example/platform/bmf/BmfAudioGainSampleAlignmentTest.java",
                        "src/test/java/com/example/platform/bmf/BmfOperatorPlacementTest.java",
                        "src/test/java/com/example/platform/bmf/BmfCpuProviderContractTest.java",
                        "src/test/java/com/example/platform/bmf/BmfCpuRuntimeEvidenceAssessmentTest.java",
                        "src/test/java/com/example/platform/bmf/BmfCpuTranscodeSeamsTest.java",
                        "src/test/java/com/example/platform/bmf/BmfCpuWorkerRuntimeIntegrationTest.java",
                        "src/test/java/com/example/platform/bmf/BmfArchitectureGuardTest.java",
                        "src/test/java/com/example/platform/bmf/BmfVideoEffectTransitionGraphTest.java");
    }

    private static long declarationCount(String source, String simpleName) {
        Pattern declaration = Pattern.compile(
                "\\b(?:class|record|interface|enum)\\s+" + Pattern.quote(simpleName) + "\\b");
        return declaration.matcher(source).results().count();
    }

    private static int countOccurrences(String source, String token) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(token, offset)) >= 0) {
            count++;
            offset += token.length();
        }
        return count;
    }

    private static Set<String> relativeJavaFiles(Path directory, Path moduleRoot) throws Exception {
        try (var paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .map(moduleRoot::relativize)
                    .map(Path::toString)
                    .collect(Collectors.toSet());
        }
    }

    private static String readJava(Path directory) throws Exception {
        StringBuilder source = new StringBuilder();
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile)
                    .filter(value -> value.toString().endsWith(".java"))
                    .sorted()
                    .toList()) {
                source.append(Files.readString(path)).append('\n');
            }
        }
        return source.toString();
    }

    private static Path repositoryRoot() {
        Path candidate = Path.of("").toAbsolutePath().normalize();
        while (candidate != null && !Files.isRegularFile(candidate.resolve("settings.gradle.kts"))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) {
            throw new IllegalStateException("repository root not found");
        }
        return candidate;
    }
}
