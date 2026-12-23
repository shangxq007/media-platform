package com.example.platform.web.assets;

import com.example.platform.render.app.asset.AssetObservationReader;
import com.example.platform.render.app.asset.SemanticMetadataProviderRegistry;
import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.shared.web.TenantContext;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects/{projectId}/assets/{assetId}")
@Tag(name = "Asset Enrichment", description = "AI enrichment pipeline for media assets")
public class AssetEnrichmentController {

    private final AssetObservationReader reader;
    private final SemanticMetadataProviderRegistry registry;

    private final ArtifactProjectAuthorizationPort authorization;

    public AssetEnrichmentController(AssetObservationReader reader,
                                       SemanticMetadataProviderRegistry registry,
                                       ArtifactProjectAuthorizationPort authorization) {
        this.authorization = authorization;
        this.reader = reader;
        this.registry = registry;
    }

    @GetMapping("/enrichment-status")
    @Operation(summary = "Get enrichment status and metadata")
    public ResponseEntity<EnrichmentStatusResponse> status(
            @PathVariable String projectId,
            @PathVariable String assetId) {
        var source = source(projectId, assetId);
        var status = reader.status(source);
        var response = new EnrichmentStatusResponse(
                source.id(), source.checksum(), status.name(), registry.listProviders());
        recheck(projectId, source);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/providers")
    @Operation(summary = "List registered enrichment providers")
    public ResponseEntity<List<ProviderInfo>> listProviders(
            @PathVariable String projectId,
            @PathVariable String assetId) {
        var source = source(projectId, assetId);
        var response = registry.registrations().stream()
                .map(provider -> new ProviderInfo(provider.providerName(), provider.capability().name()))
                .toList();
        recheck(projectId, source);
        return ResponseEntity.ok(response);
    }

    private void recheck(String projectId, ArtifactCatalogEntry original) {
        if (!original.equals(source(projectId, original.id()))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private ArtifactCatalogEntry source(String projectId, String assetId) {
        authorization.requireRead(TenantContext.get(), projectId);
        return reader.source(projectId, assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record EnrichmentStatusResponse(String assetId, String assetVersion, String status,
                                              List<String> providers) {}

    public record ProviderInfo(String name, String capability) {}
}
