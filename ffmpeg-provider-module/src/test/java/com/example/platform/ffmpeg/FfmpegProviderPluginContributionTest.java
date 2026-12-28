package com.example.platform.ffmpeg;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.extension.domain.PluginDescriptor;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.providerplugin.ProviderPluginContribution;
import com.example.platform.providerplugin.ProviderPluginRuntimeContext;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FfmpegProviderPluginContributionTest {

    @TempDir Path temp;

    @Test
    void contribution_exposes_distinct_plugin_provider_and_runtime_contracts() {
        ProviderPluginContribution contribution = new FfmpegProviderPluginContribution();
        PluginDescriptor plugin = contribution.pluginDescriptor();

        assertThat(contribution.pluginId()).isEqualTo("media.transcode.ffmpeg");
        assertThat(contribution.pluginVersion()).isEqualTo("1.4.0");
        assertThat(plugin.pluginId()).isEqualTo(contribution.pluginId());
        assertThat(plugin.pluginVersion()).isEqualTo(contribution.pluginVersion());
        assertThat(plugin.handledObjects()).extracting(object -> object.objectTypeId())
                .containsExactly("ExecutableTask");
        assertThat(contribution.providerDescriptor()).isEqualTo(FfmpegCpuProvider.DESCRIPTOR);
        assertThat(contribution.providerExecutionContract())
                .isEqualTo(FfmpegCpuProvider.EXECUTION_CONTRACT);
        assertThat(contribution.providerCapabilityProfile())
                .isEqualTo(FfmpegCpuProvider.CAPABILITY_PROFILE);
        assertThat(contribution.workerRuntimeSupportRequirement())
                .isEqualTo(FfmpegCpuProvider.RUNTIME_SUPPORT_REQUIREMENT);
        assertThat(contribution.providerBindingPin()).isEqualTo(FfmpegCpuProvider.BINDING);
        assertThat(contribution.pluginId())
                .isNotEqualTo(FfmpegCpuProvider.PROVIDER_ID.value())
                .isNotEqualTo(FfmpegCpuProvider.IMPLEMENTATION_ID.value());
    }

    @Test
    void contribution_creates_only_the_existing_typed_provider_native_binding() {
        ProviderPluginContribution contribution = new FfmpegProviderPluginContribution();
        ProviderPluginRuntimeContext context = new ProviderPluginRuntimeContext(
                Path.of(System.getProperty("media.platform.ffmpeg.binary-dir"), "ffmpeg"), temp.resolve("workspace"),
                Duration.ofSeconds(10), 1024 * 1024, SandboxCancellation.never(), null);

        assertThat(contribution.createRuntimeBinding(context)).isNotNull();
    }

    @Test
    void refusesMissingOrReplacedAssetsAndUnexpectedLibraries() throws Exception {
        Path source = Path.of(System.getProperty("media.platform.ffmpeg.binary-dir"));
        Path copy = java.nio.file.Files.createDirectory(temp.resolve("bundle"));
        java.nio.file.Files.createDirectory(copy.resolve("lib"));
        try (var files = java.nio.file.Files.walk(source)) {
            for (Path path : files.filter(java.nio.file.Files::isRegularFile).toList()) {
                java.nio.file.Files.copy(path, copy.resolve(source.relativize(path)));
            }
        }
        Path executable = copy.resolve("ffmpeg");
        Path font = copy.resolve("font.otf");
        assertThat(FfmpegRuntimeFiles.matchesDistribution(executable, font)).isTrue();
        assertThat(FfmpegRuntimeFiles.matchesDistribution(executable, temp.resolve("other.otf"))).isFalse();
        for (String name : java.util.List.of("font.otf", "ffprobe", "lib/ffmpeg.bin", "lib/libavfilter.so.7")) {
            Path asset = copy.resolve(name);
            assertThat(FfmpegRuntimeFiles.inputs(executable, font)).containsExactly(copy);
            Path retained = java.nio.file.Files.move(asset, temp.resolve("retained"));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> FfmpegRuntimeFiles.inputs(executable, font))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(FfmpegRuntimeFiles.matchesDistribution(executable, font)).as(name).isFalse();
            java.nio.file.Files.writeString(asset, "different bytes");
            asset.toFile().setExecutable(true);
            assertThat(FfmpegRuntimeFiles.matchesDistribution(executable, font)).as(name).isFalse();
            java.nio.file.Files.move(retained, asset, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        java.nio.file.Files.writeString(copy.resolve("lib/unexpected.so"), "unverified");
        assertThat(FfmpegRuntimeFiles.matchesDistribution(executable, font)).isFalse();
    }
}
