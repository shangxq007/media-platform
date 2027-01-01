package com.example.platform.workflow;

import com.example.platform.artifact.contract.CameraMotion.CameraPin;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reviewed camera generation and its pinned execution inputs. Only PublicProduction may be read back. */
public final class Generation {
    private Generation() {}

    public enum Modality { IMAGE, VIDEO }
    public enum Framing { APPROXIMATE_FRAMING, EXACT_TRAJECTORY }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationRequest", requiredProperties={"motion","modality","prompt","negative","control","width","height","frames","inputRights"})
    public record Request(CameraPin motion, Modality modality, String prompt, String negative, Framing control,
                          ShotProduction.Pin reference, int width, int height, int frames, String inputRights, Long seed) {
        public Request(CameraPin motion, Modality modality, String prompt, String negative, Framing control,
                       ShotProduction.Pin reference, int width, int height, int frames, String inputRights) {
            this(motion, modality, prompt, negative, control, reference, width, height, frames, inputRights, null);
        }
        public Request {
            if (motion==null || modality==null || control==null || prompt==null || prompt.isBlank() || prompt.length()>1800
                    || negative==null || negative.length()>1800 || inputRights==null || inputRights.isBlank() || inputRights.length()>120)
                throw new IllegalArgumentException("Motion, rights, modality and bounded prompt required");
            if (seed != null && (seed < 0 || seed > 9007199254740991L)) throw new IllegalArgumentException("Seed must be a non-negative safe integer");
            if (width<128 || width>640 || width%16!=0 || height<128 || height>480 || height%16!=0)
                throw new IllegalArgumentException("Unsupported raster");
            if (modality==Modality.IMAGE && (frames!=1 || reference==null) ||
                    modality==Modality.VIDEO && (reference!=null || !List.of(9,17,25,33,49).contains(frames)))
                throw new IllegalArgumentException("Still generation requires one reference frame; moving generation accepts text only");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationEffective", requiredProperties={"project","modality","cameraManifestDigest","prompt","negative","width","height","frames","control","inputRights","authorizationExpiresAt"})
    public record Effective(String project, Modality modality, String cameraManifestDigest, String prompt, String negative,
                            String referenceDigest, int width, int height, int frames, Framing control, String inputRights,
                            String executionProfileDigest,String authorizationExpiresAt) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationAdmission", requiredProperties={"resultId","seed","request"})
    public record Admission(UUID resultId, long seed, Request request) {
        public Admission {
            if (resultId==null || request==null || seed<0 || seed>9007199254740991L) throw new IllegalArgumentException("Result ID and safe integer seed required");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationProduction", requiredProperties={"admission","effective","requestDigest"})
    public record Production(Admission admission, Effective effective, String requestDigest,
                             String capabilityVersion, String profileDigest, String dispatchDomainDigest,
                             String budgetDigest, int maximumAttempts, String workflowDigest,
                             Map<String,String> modelIds, Map<String,String> modelFiles,
                             Map<String,String> weightDigests, long maxOutputBytes,
                             long estimatedExternalCostCents) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationDeliveryEvidence", requiredProperties={"admission","effective","requestDigest"})
    public record PublicProduction(Admission admission, Effective effective, String requestDigest,
                                   String capabilityVersion, String profileDigest, int maximumAttempts) {
        public static PublicProduction from(Production p) {
            return new PublicProduction(p.admission(),p.effective(),p.requestDigest(),p.capabilityVersion(),p.profileDigest(),p.maximumAttempts());
        }
    }
}
