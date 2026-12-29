package com.example.platform.render.app.asset;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.render.domain.asset.AssetGovernanceMetadata;
import com.example.platform.render.domain.asset.semantic.ProbeMetadata;
import org.junit.jupiter.api.Test;

class AssetJsonLdExporterTest {

    private ArtifactCatalogEntry source(String id, String project, String digest) {
        return new ArtifactCatalogEntry(id, null, project, "VIDEO", null, null, 42L,
                digest, null, null, java.time.Instant.EPOCH);
    }

    private final ArtifactCatalogEntry clip = source("clip", "p", "a".repeat(64));

    @Test void shouldExportBasicProjection() {
        var rights = new AssetGovernanceMetadata("confidential", "restricted", "90-day", "L3", true, false);
        var ld = AssetJsonLdExporter.buildProjection(clip, rights, List.of(), null, null, null);
        assertEquals("artifact:clip", ld.get("@id"));
        assertEquals("Artifact", ld.get("@type"));
        assertEquals(clip.id(), ld.get("asset:id"));
        assertEquals(clip.checksum(), ld.get("asset:checksum"));
        assertEquals("confidential", ld.get("governance:classification"));
        assertEquals("restricted", ld.get("governance:license"));
        assertEquals("90-day", ld.get("governance:retentionPolicy"));
        assertEquals("L3", ld.get("governance:securityLevel"));
        assertEquals(true, ld.get("governance:containsPii"));
        assertEquals(false, ld.get("governance:aiGenerated"));
        assertFalse(ld.containsKey("asset:storageUri"));
        assertFalse(ld.containsKey("asset:version"));
    }

    @Test void shouldExportProjectionWithLineage() {
        var parent = source("parent", "p", "b".repeat(64));
        var ld = AssetJsonLdExporter.buildProjection(clip, null, List.of(parent), "wf_789", "run_012", null);
        var json = AssetJsonLdExporter.export(ld);
        for (var field : List.of("@context", "lineage:derivedFrom", "artifact:parent", parent.checksum(),
                "wf_789", "run_012", "lineage:workflowId", "lineage:runId")) assertTrue(json.contains(field));
        for (var scope : List.of("asset", "ai", "lineage", "governance"))
            assertTrue(json.contains("open-media.org/xmp/" + scope + "/1.0/"));
    }

    @Test void missingVersionForeignParentAndFailedProbeAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> AssetJsonLdExporter.buildProjection(
                source("clip", "p", null), null, List.of(), null, null, null));
        assertThrows(IllegalArgumentException.class, () -> AssetJsonLdExporter.buildProjection(
                clip, null, List.of(source("other", "q", "b".repeat(64))), null, null, null));
        assertThrows(IllegalArgumentException.class, () -> AssetJsonLdExporter.buildProjection(
                clip, null, List.of(), null, null, ProbeMetadata.empty()));
    }
}
