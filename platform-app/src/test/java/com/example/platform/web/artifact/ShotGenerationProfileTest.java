package com.example.platform.web.artifact;

import com.example.platform.workflow.ShotGenerationExecutionRegistry;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.CameraMotion.CameraPin;
import com.example.platform.workflow.ShotProduction;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ShotGenerationProfileTest {
    private static ShotGeneration.Profile profile(String filename) {
        return new ShotGeneration.Profile("creative.generation/v1", "1".repeat(64),
                Map.of("checkpoint", "2".repeat(64)), Map.of("checkpoint", "stable-diffusion-v1-5/stable-diffusion-v1-5"),
                Map.of("checkpoint", filename), "3".repeat(64), "4".repeat(64),
                List.of("APPROXIMATE_FRAMING"), 2, 64L * 1024 * 1024, 0);
    }

    @Test
    void admissionRequiresTheSpecificReviewedDigest() {
        String digest="a".repeat(64);
        ShotGeneration.requireReviewedDigest("\""+digest+"\"",digest);
        for (String stale : java.util.Arrays.asList(null,"*",digest,"\""+"b".repeat(64)+"\"")) {
            var rejected=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> ShotGeneration.requireReviewedDigest(stale,digest));
            assertEquals(stale==null?428:412,rejected.getStatusCode().value());
        }
    }

    @Test
    void selectedModelFileIsPartOfTheReviewedProfileIdentity() {
        assertEquals("9fd3066b2943a885cf9237d5333d738d9fb6cb718e26c4756629681b83944a18", profile("approved.safetensors").digest());
        assertNotEquals(profile("approved.safetensors").digest(), profile("different.safetensors").digest());
    }

    @Test
    void perAttemptOutputReservationCannotExceedTheAuthorizedAggregateCeiling() {
        assertThrows(IllegalArgumentException.class, () -> new ShotGeneration.Profile(
                "creative.generation/v1", "1".repeat(64), Map.of("checkpoint", "2".repeat(64)),
                Map.of("checkpoint", "stable-diffusion-v1-5/stable-diffusion-v1-5"),
                Map.of("checkpoint", "approved.safetensors"), "3".repeat(64), "4".repeat(64),
                List.of("APPROXIMATE_FRAMING"), 2, 512L * 1024 * 1024 + 1, 0));
    }

    @Test
    void missingGenerationGrantReturnsAnIneligiblePreviewWithStableRequestIdentity() {
        var pin=new CameraPin(UUID.fromString("067fa0cb-7903-4a86-8067-2934b8270ae4"),1,"5".repeat(64));
        var cameras=mock(com.example.platform.creative.CameraLibrary.class);
        var access=mock(com.example.platform.security.TimelineProjectAuthorizationService.class);
        var assets=mock(ArtifactProjectAuthorizationPort.class);
        var facts=mock(ArtifactSourceFactsQuery.class);
        var runs=mock(ShotProduction.class);
        var executions=mock(ShotGenerationExecutionRegistry.class);
        var manifest=new com.example.platform.creative.CameraLibrary.Manifest("evaluator","convention","projection","clock",
                pin,pin,null,null,Map.of(),"6".repeat(64));
        when(cameras.manifest("tenant-1","project-1",pin)).thenReturn(manifest);
        var generation=new ShotGeneration(cameras,access,assets,facts,runs,executions,
                "/missing/authorized-generation-grant.json","/missing/generation-worker-key");
        var request=new com.example.platform.workflow.Generation.Request(pin,com.example.platform.workflow.Generation.Modality.VIDEO,"A camera passes the clock.","",
                com.example.platform.workflow.Generation.Framing.APPROXIMATE_FRAMING,null,320,192,17,"ORIGINAL_TASK_ARTWORK");

        var preview=generation.preview("tenant-1","project-1",request);

        assertFalse(preview.eligible());
        assertNotNull(preview.requestDigest());
        assertEquals("4fa0a11814aa2d408905b99cd6c138397841a8d1ca154857e9248c9796c8ec10", preview.requestDigest());
        assertNotNull(preview.effective());
        assertNull(preview.effective().executionProfileDigest());
        assertNull(preview.profileDigest());
        assertEquals(0,preview.maxOutputBytes());
        assertEquals(0,preview.estimatedExternalCostCents());
        assertEquals(0,preview.maximumAttempts());
        assertFalse(preview.reason().isBlank());
    }
}
