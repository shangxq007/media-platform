package com.example.platform.bmf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.platform.workerfabric.domain.CpuArchitecture;
import com.example.platform.workerfabric.domain.ProviderHardwareAvailableEvidence;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BmfOperatorPlacementTest {
    private final ProviderHardwareAvailableEvidence cpu = BmfStagePlacement.cpuEvidence(CpuArchitecture.X86_64);
    private final List<BmfStagePlacement.Stage> stages = List.of(BmfStagePlacement.Stage.DECODE,
            BmfStagePlacement.Stage.PICTURE, BmfStagePlacement.Stage.AUDIO, BmfStagePlacement.Stage.ENCODE);

    @Test void localFallbackIsEvaluatedOnlyForUsedStagesAndRefreshesBeforeNativeStart() {
        var hardware=BmfStagePlacement.cpuEvidence(BmfCpuProvider.HARDWARE_REQUIREMENT.cpuArchitecture());
        for (String setting : List.of("picture=PREFER","picture=Prefer","picture=prefer")) {
            var permitted=new java.util.concurrent.atomic.AtomicBoolean(true);
            var policy=BmfStagePlacement.parse(setting).withLocalFallback(permitted::get);
            var picture=List.of(BmfStagePlacement.Stage.PICTURE);
            assertThat(policy.select(picture,hardware,true).selections().getFirst().reason()).isEqualTo("accelerator-unavailable");
            permitted.set(false);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->policy.select(picture,hardware,true))
                    .hasMessageContaining("CPU fallback prohibited");
            assertThat(policy.select(List.of(BmfStagePlacement.Stage.AUDIO),hardware,true).selections()).hasSize(1);
            assertThat(policy.distributionIdentity("runtime")).isEqualTo("runtime/PICTURE=PREFER");
        }
    }
    @Test
    void realCpuBundleDeclaresNativeOrReferenceAndNeverNeedsDeviceTransfers() throws Exception {
        var bundle = BmfOperatorBundle.load();
        var plan = BmfStagePlacement.CPU.select(stages, cpu, bundle.hasNativeSampler());
        assertThat(plan.transfers()).isEmpty();
        assertThat(plan.selections()).extracting(BmfStagePlacement.Selection::implementation)
                .containsExactly("software-decode-v1", bundle.hasNativeSampler() ? "picture-native-v1" : "picture-reference-v1",
                        "stereo-pcm-v1", "software-encode-v1");
        assertThat(bundle.identity()).matches("[a-f0-9]{64}");
    }

    @Test
    void fallbackRecordsReasonAndRequiredStageIsAnAdmissionRequirement() {
        var preferred = BmfStagePlacement.parse("picture=prefer");
        var constrained = BmfStagePlacement.parse("picture=require");
        assertThat(preferred.select(stages, cpu, false).selections().get(1))
                .isEqualTo(new BmfStagePlacement.Selection(BmfStagePlacement.Stage.PICTURE,
                        "picture-reference-v1", "host", "accelerator-unavailable"));
        assertThat(constrained.requirement(BmfCpuProvider.HARDWARE_REQUIREMENT).requiredCodecOrFilterFeatures())
                .containsExactly("cuda-picture");
        assertThatThrownBy(() -> constrained.select(stages, cpu, true)).hasMessageContaining("PICTURE requires");
        String distribution = BmfCpuProvider.RUNTIME_BUNDLE_WITH_SNDIO_SHA256;
        assertThat(BmfCpuProvider.bindingFor(distribution, constrained)).isNotEqualTo(BmfCpuProvider.BINDING)
                .isNotEqualTo(BmfCpuProvider.bindingFor(distribution, preferred));
    }

    @Test
    void simulatedMixedDecoderDoesNotImplyGpuPictureOrEncoderSupport() {
        var fixture = new ProviderHardwareAvailableEvidence(CpuArchitecture.X86_64, cpu.providerBuildFeatures(),
                List.of("nvdec"), cpu.sandboxPermissions(), Optional.empty());
        var mixed = BmfStagePlacement.parse("decode=require,picture=prefer,encode=prefer").select(stages, fixture, true);
        assertThat(mixed.transfers()).containsExactly("host->device@DECODE", "device->host@PICTURE");
        assertThat(mixed.selections()).extracting(BmfStagePlacement.Selection::implementation)
                .containsExactly("nvdec-v1", "picture-native-v1", "stereo-pcm-v1", "software-encode-v1");
    }
}
