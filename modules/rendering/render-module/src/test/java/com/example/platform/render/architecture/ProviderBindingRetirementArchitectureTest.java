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
                "modules/rendering/render-module/src/main/java/com/example/platform/render/app/timeline/compile/ProviderBindingCompiler.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/app/timeline/compile/ProviderExecutionDocumentDraftCompiler.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/compile/binding/ProviderBindingPlan.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/asset/BmfGraphDefinition.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/asset/semantic/AiProviderDescriptor.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/BmfExecutionSpec.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionCommand.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/LocalProcessExecutionSpec.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/RemotionExecutionSpec.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/visual/ProviderVisualCapabilitySupport.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/visual/ProviderVisualCapabilityMatrix.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/app/environment/EnvironmentRuntimeService.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/app/execution/ExecutionControlService.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/app/execution/ExecutionJobRegistry.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/EnvironmentCompiler.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/ExecutionEnvironment.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueJobSpec.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueJobSpecValidator.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueProperties.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionClient.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionError.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionRequest.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/environment/OpenCueSubmissionResult.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionJob.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionStatus.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/domain/execution/ExecutionTask.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/environment/DefaultOpenCueSubmissionClient.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/environment/LocalEnvironmentCompiler.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/environment/LocalExecutionEnvironment.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/environment/OpenCueEnvironmentCompiler.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/environment/OpenCueExecutionEnvironment.java");

        // An isolated simulation cannot select the provider or adjust a live plan.
        List<String> retiredSimulations = List.of(
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/anchor/DriftLock.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/anchor/EvolutionBoundaryController.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/anchor/SystemAnchorFunction.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/anchor/SystemAnchorFunctionConfiguration.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/anchor/SystemIdentityRegistry.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/evolution/EvolutionSafetyController.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/evolution/MetaLearningLoop.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/evolution/SystemEvolutionEngine.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/evolution/SystemMutationGraph.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/soul/ConflictResolver.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/soul/GlobalObjectiveFunction.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/soul/ObjectiveDrivenDecisionEngine.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/soul/PreferenceLearningLayer.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/strategy/ExecutionStrategyGraph.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/strategy/RuntimeStrategyAdjuster.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/strategy/StrategyFeedbackLoop.java",
                "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/strategy/StrategyPlannerEngine.java");

        List<String> present = Stream.concat(retiredPaths.stream(), retiredSimulations.stream())
                .filter(path -> Files.exists(root.resolve(path)))
                .toList();

        List<String> retiredDefinitionFamilies;
        Path productionRoot = root.resolve("modules/rendering/render-module/src/main/java");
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
                "providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/PermissionDescriptor.java",
                "providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/PluginGuarantee.java",
                "providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/ResourceRequirement.java")) {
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
