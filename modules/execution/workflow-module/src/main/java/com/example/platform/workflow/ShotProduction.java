package com.example.platform.workflow;

import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.digest.CanonicalCommandFingerprint;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** Authorized shot requests and their exact picture results, without the workflow input envelope. */
public interface ShotProduction {
    public record SourceInterval(String start, String end) {
        public SourceInterval {
            if (start == null || end == null || !start.matches("0|[0-9]{1,10}/[1-9][0-9]{0,8}")
                    || !end.matches("[0-9]{1,10}/[1-9][0-9]{0,8}")) {
                throw new IllegalArgumentException("Use a bounded exact source interval in seconds");
            }
            var startTime = MediaTime.parse(start);
            var endTime = MediaTime.parse(end);
            if (endTime.compareTo(startTime) <= 0 || endTime.subtract(startTime).isGreaterThan(MediaTime.ofTicks(4, 1))) {
                throw new IllegalArgumentException("Select a picture interval greater than zero and at most four seconds");
            }
            start = startTime.toString();
            end = endTime.toString();
        }

        /** Fingerprint the normalized media interval together with its immutable source pin. */
        public String versionFor(Pin source) {
            return CanonicalCommandFingerprint.builder("media-enhancement.2x.v1")
                    .required("artifact", source.artifactId())
                    .required("digest", source.contentDigest())
                    .required("stream", source.mediaStreamId())
                    .required("start", start())
                    .required("end", end()).sha256Hex();
        }
    }
    public record Pin(String artifactId, String contentDigest, String mediaStreamId) {
        public Pin {
            if (artifactId == null || artifactId.isBlank() || mediaStreamId == null || mediaStreamId.isBlank()
                    || contentDigest == null || !contentDigest.matches("[0-9a-fA-F]{64}"))
                throw new IllegalArgumentException("Complete picture pin required");
        }
    }
    public record SceneDependency(com.example.platform.artifact.contract.CreativeAsset.Pin mesh,
                                  com.example.platform.artifact.contract.CreativeAsset.Pin material,String importOrigin,
                                  String sourceUnit,double unitToMetres,double instanceScale,
                                  com.example.platform.artifact.contract.CameraMotion.Point translationM,double yawDegrees,
                                  String lightingProfile) {}
    public record SceneInput(com.example.platform.artifact.contract.CreativeAsset.Pin pin,
                             com.example.platform.artifact.contract.SurfaceScene definition,List<SceneDependency> dependencies) {
        public SceneInput(com.example.platform.artifact.contract.CreativeAsset.Pin pin,
                          com.example.platform.artifact.contract.SurfaceScene definition) {this(pin,definition,List.of());}
    }
    public record CameraPreview(ShotRendition.CameraSource source,String evaluator,String convention,
                                double gateWidthMm,double gateHeightMm,int width,int height,int fps,
                                String scene,List<com.example.platform.artifact.contract.CameraMotion.CameraSample> samples,
                                @JsonInclude(JsonInclude.Include.NON_NULL) SceneInput surface) {}
    public record Input(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                        Pin previous, @JsonInclude(JsonInclude.Include.NON_NULL) ShotRendition.Intent intent,
                        String pass, @JsonInclude(JsonInclude.Include.NON_NULL) SourceInterval enhancement,
                        @JsonInclude(JsonInclude.Include.NON_NULL) CameraPreview cameraPreview,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Generation.PublicProduction generation) {
        public Input {
            if (shotVersion == null || !shotVersion.matches("[0-9a-f]{64}") || pass == null)
                throw new IllegalArgumentException("Exact shot version required");
            int sources = (generation == null ? 0 : 1) + (cameraPreview == null ? 0 : 1)
                    + (enhancement == null ? 0 : 1) + (intent == null ? 0 : 1);
            if (sources != 1) throw new IllegalArgumentException("Expected one shot source");
            if (intent != null || enhancement != null) {
                if (previous == null || baseRevisionId == null || baseRevisionId.isBlank()
                        || baseContentHash == null || baseContentHash.isBlank() || placementId == null || placementId.isBlank())
                    throw new IllegalArgumentException("Source, placement and revision required");
            } else if (previous != null || baseRevisionId != null || baseContentHash != null || placementId != null) {
                throw new IllegalArgumentException("Unexpected placement");
            }
            // Both paths use the rendition vocabulary. A camera manifest identifies motion,
            // so the selected pass is validated independently of that manifest's digest.
            var rendition = intent != null || cameraPreview != null ? renditionPass(pass) : null;
            if (intent != null && !shotVersion.equals(new ShotRendition(intent, rendition).shotVersion())
                    || cameraPreview != null && (cameraPreview.source() == null
                        || !shotVersion.equals(cameraPreview.source().manifestDigest()))
                    || enhancement != null && (!"SUPER_RESOLUTION_2X".equals(pass)
                        || !shotVersion.equals(enhancement.versionFor(previous))))
                throw new IllegalArgumentException("Inconsistent shot binding");
        }

        private static ShotRendition.Pass renditionPass(String name) {
            try {
                return ShotRendition.Pass.valueOf(name);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Unsupported rendition pass");
            }
        }

        public Input(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                     Pin previous, ShotRendition.Intent intent, String pass, SourceInterval enhancement, CameraPreview cameraPreview) {
            this(baseRevisionId,baseContentHash,placementId,shotVersion,previous,intent,pass,enhancement,cameraPreview,null);
        }
    }
    record ShotDelivery(String id, String status, Input input, Pin output, String dispatchDomainDigest) {}
    CreativeRuns.View cancel(String tenant, String id);
    String startShotProduction(String tenant, String project, String key, Input pinnedInputs);
    String startGeneration(String tenant, String project, Generation.Production generation);
    List<ShotDelivery> shotDeliveries(String tenant, String project, String runId);
}
