package com.example.platform.web.artifact;

import com.example.platform.web.render.TimelineProjectAuthorizationService;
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

    public ShotDeliveryController(ShotDeliveries deliveries, TimelineProjectAuthorizationService access) {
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
