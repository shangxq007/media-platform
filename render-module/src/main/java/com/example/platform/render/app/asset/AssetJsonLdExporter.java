package com.example.platform.render.app.asset;

import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.render.domain.asset.AssetGovernanceMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AssetJsonLdExporter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AssetJsonLdExporter() {}

    public static String export(Map<String, Object> projection) {
        try {
            ObjectNode root = MAPPER.valueToTree(projection);
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to export JSON-LD", e);
        }
    }

    /** Internal projection of already authorized catalog facts. Never infer a version or a storage URI. */
    public static Map<String, Object> buildProjection(ArtifactCatalogEntry source, AssetGovernanceMetadata rights,
                                                      List<ArtifactCatalogEntry> parents, String workflow, String run,
                                                      ProbeMetadata probe) {
        requirePin(source);
        Map<String, Object> ld = new LinkedHashMap<>();
        ld.put("@context", buildContext());
        ld.put("@id", "artifact:" + source.id());
        ld.put("@type", "Artifact");
        ld.put("asset:id", source.id());
        ld.put("asset:checksum", source.checksum());
        ld.put("asset:type", source.format());
        if (rights != null) {
            ld.put("governance:classification", rights.classification());
            ld.put("governance:license", rights.license());
            ld.put("governance:retentionPolicy", rights.retentionPolicy());
            ld.put("governance:securityLevel", rights.securityLevel());
            ld.put("governance:containsPii", rights.containsPii());
            ld.put("governance:aiGenerated", rights.aiGenerated());
        }
        if (!parents.isEmpty()) {
            ld.put("lineage:derivedFrom", parents.stream().map(parent -> {
                requirePin(parent);
                if (!source.projectId().equals(parent.projectId())) throw new IllegalArgumentException("Foreign parent");
                return Map.of("@id", "artifact:" + parent.id(), "asset:checksum", parent.checksum());
            }).toList());
        }
        if (workflow != null) ld.put("lineage:workflowId", workflow);
        if (run != null) ld.put("lineage:runId", run);
        if (probe != null) {
            if (!probe.isValid()) throw new IllegalArgumentException("Invalid probe");
            ld.put("semantic:probe", Map.of(
                    "durationSec", probe.durationSec(), "fps", probe.fps(),
                    "width", probe.width(), "height", probe.height(),
                    "videoCodec", probe.videoCodec() != null ? probe.videoCodec() : "",
                    "audioChannels", probe.audioChannels(), "audioSampleRate", probe.audioSampleRate()));
        }
        return ld;
    }

    private static void requirePin(ArtifactCatalogEntry source) {
        if (source == null || source.id() == null || source.id().isBlank() || !source.isUsable()
                || source.tombstonedAt() != null || source.projectId() == null || source.projectId().isBlank()
                || source.checksum() == null || !source.checksum().matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Exact Artifact pin required");
    }

    private static Map<String, String> buildContext() {
        Map<String, String> ctx = new LinkedHashMap<>();
        ctx.put("asset", "https://open-media.org/xmp/asset/1.0/");
        ctx.put("ai", "https://open-media.org/xmp/ai/1.0/");
        ctx.put("lineage", "https://open-media.org/xmp/lineage/1.0/");
        ctx.put("governance", "https://open-media.org/xmp/governance/1.0/");
        ctx.put("semantic", "https://open-media.org/xmp/semantic/1.0/");
        ctx.put("Artifact", "asset:Artifact");
        return ctx;
    }
}
