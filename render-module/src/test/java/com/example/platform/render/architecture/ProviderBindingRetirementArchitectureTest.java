package com.example.platform.render.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * EP-06 clean-forward guards.
 *
 * <p>GRD-A02 keeps provider binding out of render. GRD-D02 keeps provider-specific
 * declarations out of extension's neutral contracts. Provider bindings belong to
 * provider-plugin-runtime and concrete adapters; media-execution-plan owns the
 * provider-neutral plan.</p>
 */
class ProviderBindingRetirementArchitectureTest {

    @Test
    void grdA02_renderContainsNoRetiredProviderBindingAuthority() throws IOException {
        Path root = repositoryRoot();
        List<String> retiredPaths = List.of(
                "render-module/src/main/java/com/example/platform/render/app/timeline/compile/ProviderBindingCompiler.java",
                "render-module/src/main/java/com/example/platform/render/app/timeline/compile/ProviderExecutionDocumentDraftCompiler.java",
                "render-module/src/main/java/com/example/platform/render/domain/compile/binding/ProviderBindingPlan.java",
                "render-module/src/main/java/com/example/platform/render/domain/asset/BmfGraphDefinition.java",
                "render-module/src/main/java/com/example/platform/render/domain/asset/semantic/AiProviderDescriptor.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/BmfExecutionSpec.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionCommand.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/LocalProcessExecutionSpec.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/RemotionExecutionSpec.java",
                "render-module/src/main/java/com/example/platform/render/domain/visual/ProviderVisualCapabilitySupport.java",
                "render-module/src/main/java/com/example/platform/render/domain/visual/ProviderVisualCapabilityMatrix.java",
                "render-module/src/main/java/com/example/platform/render/app/environment/EnvironmentRuntimeService.java",
                "render-module/src/main/java/com/example/platform/render/app/execution/ExecutionControlService.java",
                "render-module/src/main/java/com/example/platform/render/app/execution/ExecutionJobRegistry.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/EnvironmentCompiler.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/ExecutionEnvironment.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueJobSpec.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueJobSpecValidator.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueProperties.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionClient.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionError.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionRequest.java",
                "render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionResult.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionJob.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionStatus.java",
                "render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionTask.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/environment/DefaultOpenCueSubmissionClient.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/environment/LocalEnvironmentCompiler.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/environment/LocalExecutionEnvironment.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/environment/OpenCueEnvironmentCompiler.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/environment/OpenCueExecutionEnvironment.java");

        // An isolated simulation cannot select the provider or adjust a live plan.
        List<String> retiredSimulations = List.of(
                "render-module/src/main/java/com/example/platform/render/infrastructure/anchor/DriftLock.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/anchor/EvolutionBoundaryController.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/anchor/SystemAnchorFunction.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/anchor/SystemAnchorFunctionConfiguration.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/anchor/SystemIdentityRegistry.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/evolution/EvolutionSafetyController.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/evolution/MetaLearningLoop.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/evolution/SystemEvolutionEngine.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/evolution/SystemMutationGraph.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/soul/ConflictResolver.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/soul/GlobalObjectiveFunction.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/soul/ObjectiveDrivenDecisionEngine.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/soul/PreferenceLearningLayer.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/strategy/ExecutionStrategyGraph.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/strategy/RuntimeStrategyAdjuster.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/strategy/StrategyFeedbackLoop.java",
                "render-module/src/main/java/com/example/platform/render/infrastructure/strategy/StrategyPlannerEngine.java");

        List<String> present = Stream.concat(retiredPaths.stream(), retiredSimulations.stream())
                .filter(path -> Files.exists(root.resolve(path)))
                .toList();

        List<String> retiredDefinitionFamilies;
        Path productionRoot = root.resolve("render-module/src/main/java");
        try (Stream<Path> productionFiles = Files.walk(productionRoot)) {
            retiredDefinitionFamilies = productionFiles
                    .filter(Files::isRegularFile)
                    .map(Path::getFileName)
                    .map(Path::toString)
                    .filter(name -> name.startsWith("ExecutionJob") || name.startsWith("OpenCue"))
                    .toList();
        }

        List<String> violations = new ArrayList<>(present);
        violations.addAll(retiredDefinitionFamilies);

        assertEquals(List.of(), violations,
                "GRD-A02: render provider-binding/execution shadows must be physically absent");
    }

    @Test
    void grdD02_neutralExtensionContractsContainNoFfmpegDeclaration() throws IOException {
        Path root = repositoryRoot();
        List<String> violations = new ArrayList<>();
        for (String path : List.of(
                "provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/PermissionDescriptor.java",
                "provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/PluginGuarantee.java",
                "provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/ResourceRequirement.java")) {
            String source = Files.readString(root.resolve(path));
            if (source.toLowerCase().contains("ffmpeg")) {
                violations.add(path);
            }
        }

        assertEquals(List.of(), violations,
                "GRD-D02: provider declarations belong to concrete provider adapters, not neutral contracts");
    }

    private static Path repositoryRoot() {
        Path root = Path.of("").toAbsolutePath().normalize();
        while (root != null && !Files.exists(root.resolve("settings.gradle.kts"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IllegalStateException("repository root not found");
        }
        return root;
    }
}
