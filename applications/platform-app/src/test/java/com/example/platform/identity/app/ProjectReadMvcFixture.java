package com.example.platform.identity.app;

import com.example.platform.auditcontract.api.AdminAuditPublisher;
import com.example.platform.identity.api.TenantProjectController;
import com.example.platform.identity.api.dto.ProjectExportProjectDto;
import com.example.platform.identity.api.dto.ProjectExportRenderDto;
import com.example.platform.identity.api.dto.ProjectExportResponse;
import com.example.platform.identity.api.dto.ProjectExportTimelineDto;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.context.support.GenericApplicationContext;

/** Assemble the Identity MVC read surface within its owning module for integration tests. */
public final class ProjectReadMvcFixture {
    private ProjectReadMvcFixture() {}

    /** Hostile source metadata is deliberate. Only the scrubbed import may reach the destination. */
    public static byte[] sourceArchive(ProjectExportZipPackagingService packaging, String sourceId,
                                       String sourceTenant) throws java.io.IOException {
        String schema = "project-export-v1";
        var project = new ProjectExportProjectDto(sourceId, sourceTenant, "Archive", "", null, null, "ACTIVE");
        var render = new ProjectExportRenderDto(schema,
                Map.of("operations", List.of(Map.of("effectKey", "video.blur", "signed_url", "private-marker"))),
                Map.of("width", 1920, "storageUri", "private-marker"), null);
        var source = new ProjectExportResponse(schema, "export-probe", "metadata_only", Instant.now(), null,
                project, null, new ProjectExportTimelineDto(schema, List.of(), 0), render, null, null, null);
        return packaging.packageMetadataOnly(source);
    }

    public static void register(GenericApplicationContext context, TenantProjectService projects,
                                AdminAuditPublisher publisher) {
        context.registerBean(TenantProjectController.class, () -> new TenantProjectController(projects, publisher));
    }
}
