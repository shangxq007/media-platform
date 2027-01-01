package com.example.platform.web.artifact;

import com.example.platform.creative.ShotDeliveries;
import com.example.platform.security.TimelineProjectAuthorizationService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/shot-deliveries")
public class ShotDeliveryController {
    private final ShotDeliveries deliveries;
    private final TimelineProjectAuthorizationService access;

    private final com.example.platform.artifact.app.ArtifactProjectAuthorizationPort assets;
    private final com.example.platform.creative.CameraLibrary cameras;
    public ShotDeliveryController(ShotDeliveries deliveries, TimelineProjectAuthorizationService access, com.example.platform.creative.CameraLibrary cameras,
            com.example.platform.artifact.app.ArtifactProjectAuthorizationPort assets) {
        this.assets=assets;
        this.cameras=cameras;
        this.deliveries = deliveries;
        this.access = access;
    }

    public record Catalog(List<com.example.platform.artifact.contract.ShotRendition.Pass> passes,
                          List<ShotDeliveries.Delivery> deliveries) {}

    @GetMapping
    public Catalog list(@PathVariable String tenantId, @PathVariable String projectId) {
        access.requireRead(tenantId, projectId);
        return new Catalog(List.of(com.example.platform.artifact.contract.ShotRendition.Pass.values()),
                deliveries.list(tenantId, projectId, null));
    }

    @Operation(operationId = "getPictureRequirement", summary = "Read the pinned placement and outgoing picture requirement")
    @GetMapping("/picture-requirement")
    public ShotDeliveries.PictureRequirement requirement(@PathVariable String tenantId, @PathVariable String projectId,
            @RequestParam String baseRevisionId, @RequestParam String baseContentHash, @RequestParam String placementId) {
        access.requireRead(tenantId, projectId);
        return deliveries.pictureRequirement(tenantId, projectId, baseRevisionId, baseContentHash, placementId);
    }

    @GetMapping("/placement-clock")
    public ShotDeliveries.ClockSample clock(@PathVariable String tenantId,@PathVariable String projectId,
            @RequestParam String baseRevisionId,@RequestParam String baseContentHash,@RequestParam String placementId,
            @RequestParam String rangeStart,@RequestParam String outputTime) {
        access.requireRead(tenantId,projectId);
        assets.requireRead(tenantId,projectId);
        try {
            return deliveries.clock(tenantId,projectId,baseRevisionId,baseContentHash,placementId,rangeStart,outputTime);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,invalid.getMessage(),invalid);
        }
    }

    @PostMapping("/camera-preview")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ShotDeliveries.ShotProductionReceipt previewCamera(@PathVariable String tenantId,@PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody com.example.platform.artifact.contract.CameraMotion.CameraPin motion) {
        access.requireWrite(tenantId,projectId);
        return deliveries.previewCamera(tenantId,projectId,key,cameras.manifest(tenantId,projectId,motion));
    }
    @Operation(operationId = "startShotProduction", summary = "Acknowledge a shot production request")
    @PostMapping(produces = org.springframework.http.MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ShotDeliveries.ShotProductionReceipt start(@PathVariable String tenantId, @PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String key, @RequestBody ShotDeliveries.Request request) {
        access.requireWrite(tenantId, projectId);
        try {
            return deliveries.start(tenantId, projectId, key, request);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
        }
    }
}
