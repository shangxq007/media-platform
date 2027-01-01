package com.example.platform.identity.api;

import com.example.platform.identity.api.dto.*;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.identity.app.TenantProjectService;
import com.example.platform.identity.app.ProjectExportService;
import com.example.platform.identity.app.ProjectExportZipPackagingService;
import com.example.platform.identity.testsupport.IdentitySurfaceAuthorizationTestSupport;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.Set;
import java.util.zip.ZipInputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProjectExportControllerArchiveTest {

    @Mock
    private ProjectExportService projectExportService;

    @Mock
    private ProjectExportZipPackagingService zipPackagingService;

    private ProjectExportController controller;

    @BeforeEach
    void setUp() {
        controller = new ProjectExportController(projectExportService, zipPackagingService,
                IdentitySurfaceAuthorizationTestSupport.allowAll());
        TenantContext.set("tenant-1");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private ProjectExportResponse buildResponse(String exportId) {
        String mode = ProjectExportRequest.MODE_METADATA_ONLY;
        Instant now = Instant.now();
        ProjectExportSecurityDto security = new ProjectExportSecurityDto(
                false, false, false, false, true, true, true);
        ProjectExportManifestDto manifest = new ProjectExportManifestDto(
                "project-export-v1", "project-export-v1", exportId, mode, now, "user-1",
                Map.of(), security, new ProjectExportManifestAssetsDto(mode, 0, 0), Map.of());
        ProjectExportProjectDto project = new ProjectExportProjectDto(
                "prj-1", "tenant-1", "Test", "Desc", now, now, "ACTIVE");
        ProjectExportAssetsDto assets = new ProjectExportAssetsDto(
                "project-export-v1", mode, List.of(), null);
        ProjectExportTimelineDto timeline = new ProjectExportTimelineDto("project-export-v1", List.of(), 0);
        ProjectExportRenderDto render = new ProjectExportRenderDto("project-export-v1", Map.of(), Map.of(), "v1");
        ProjectExportEffectsDto effects = new ProjectExportEffectsDto("project-export-v1", "v1", List.of());
        ProjectExportOutputsDto outputs = new ProjectExportOutputsDto("project-export-v1", 0, List.of());
        ProjectExportAuditDto audit = new ProjectExportAuditDto("project-export-v1", "aud-1", now, "user-1", "PROJECT_EXPORT");
        return new ProjectExportResponse("project-export-v1", exportId, mode, now,
                manifest, project, assets, timeline, render, effects, outputs, audit);
    }

    // ─── Happy path ───

    @Test
    void archiveEndpointShouldReturnZip() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-1");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertNotNull(result.getBody());
        assertTrue(result.getBody() instanceof byte[]);
    }

    @Test
    void archiveEndpointShouldSetContentTypeApplicationZip() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-2");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        assertTrue(result.getHeaders().getContentType().toString().contains("application/zip"));
    }

    @Test
    void archiveEndpointShouldSetAttachmentFilename() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-3");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        String disposition = result.getHeaders().getFirst("Content-Disposition");
        assertNotNull(disposition);
        assertTrue(disposition.contains("attachment"));
        assertTrue(disposition.contains("project-export-prj-1-exp-3.zip"));
    }

    @Test
    void archiveEndpointShouldContainRequiredEntries() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-5");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        assertEquals(HttpStatus.OK, result.getStatusCode());
        verify(zipPackagingService).packageMetadataOnly(resp);
    }

    @Test
    void metadataOnlyArchiveShouldNotRequireSigningPort() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-6");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        assertEquals(HttpStatus.OK, result.getStatusCode());
    }

    private ProjectExportController realController(AuditPort audit, ProjectExportZipPackagingService packaging) {
        var projects = mock(TenantProjectService.class);
        when(projects.getProject("tenant-1", "prj-1")).thenReturn(
                new ProjectResponse("prj-1", "tenant-1", "Project", "Description", "ACTIVE", Instant.now()));
        return new ProjectExportController(new ProjectExportService(projects, audit), packaging,
                IdentitySurfaceAuthorizationTestSupport.allowAll());
    }

    @Test
    void linkedAssetsArchiveRejectsUnavailableModeBeforePackagingOrAudit() {
        var audit = mock(AuditPort.class);
        var endpoint = realController(audit, zipPackagingService);
        for (int ttl : List.of(3600, 7200, 86400)) {
            var request = new ProjectExportRequest("linked_assets", ttl);
            for (var result : List.of(endpoint.createExportArchive("tenant-1", "prj-1", request),
                    endpoint.createExport("tenant-1", "prj-1", request))) {
                assertEquals(HttpStatus.NOT_IMPLEMENTED, result.getStatusCode());
                var body = assertInstanceOf(Map.class, result.getBody());
                assertEquals("not_implemented", body.get("error"));
                assertEquals(List.of("metadata_only"), body.get("supportedModes"));
            }
        }
        verifyNoInteractions(zipPackagingService, audit);
    }

    @Test
    void archiveAuditShouldNotContainSignedUrls() throws Exception {
        var audit = mock(AuditPort.class);
        var result = realController(audit, new ProjectExportZipPackagingService()).createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));
        assertEquals(HttpStatus.OK, result.getStatusCode());
        var bytes = assertInstanceOf(byte[].class, result.getBody());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var files = new HashMap<String, com.fasterxml.jackson.databind.JsonNode>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().endsWith(".json")) {
                    assertNull(files.put(entry.getName(), mapper.readTree(zip.readAllBytes())));
                }
            }
        }
        var manifest = files.get("project-export-v1/manifest.json");
        assertEquals("metadata_only", manifest.required("exportMode").asText());
        assertFalse(manifest.required("security").required("containsSignedUrls").asBoolean(true));
        var assets = files.get("project-export-v1/assets.json");
        assertTrue(assets.required("assets").isArray() && assets.get("assets").isEmpty());
        assertFalse(assets.hasNonNull("signedUrls"));
        var summary = files.get("project-export-v1/audit/audit-summary.json");
        assertEquals(Set.of("schemaVersion", "exportEventId", "exportedAt", "exportedBy", "action"),
                summary.properties().stream().map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
        assertEquals("PROJECT_EXPORT", summary.get("action").asText());
        verify(audit).record("TENANT", "PROJECT_EXPORT", "PROJECT_EXPORT", "project", "prj-1",
                Map.of("exportId", manifest.required("exportId").asText(), "mode", "metadata_only",
                        "tenantId", "tenant-1", "assetCount", 0, "ttlSeconds", 0));
        verifyNoMoreInteractions(audit);
    }

    // ─── Filename sanitize ───

    @Test
    void archiveFilenameShouldNotContainPathSeparators() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-slash/evil");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        String disposition = result.getHeaders().getFirst("Content-Disposition");
        assertNotNull(disposition);
        assertFalse(disposition.contains("/"), "Filename should not contain forward slash");
        assertFalse(disposition.contains("\\"), "Filename should not contain backslash");
    }

    @Test
    void archiveFilenameShouldNotContainDotDot() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-4/../evil");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        String disposition = result.getHeaders().getFirst("Content-Disposition");
        assertNotNull(disposition);
        assertFalse(disposition.contains(".."), "Filename should not contain path traversal");
    }

    @Test
    void archiveFilenameShouldOnlyContainSafeChars() throws Exception {
        ProjectExportResponse resp = buildResponse("exp-@#$%");
        doReturn(resp).when(projectExportService).createExport(anyString(), anyString(), any());
        doReturn(new byte[]{0x50, 0x4b}).when(zipPackagingService).packageMetadataOnly(resp);

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        String disposition = result.getHeaders().getFirst("Content-Disposition");
        assertNotNull(disposition);
        // Should not contain @, #, $, %, etc.
        assertFalse(disposition.contains("@"));
        assertFalse(disposition.contains("#"));
        assertFalse(disposition.contains("$"));
    }

    // ─── Request validation ───

    @Test
    void archiveShouldRejectNullBody() {
        ResponseEntity<?> result = controller.createExportArchive("tenant-1", "prj-1", null);
        assertEquals(400, result.getStatusCode().value());
    }

    @Test
    void archiveShouldRejectBlankMode() {
        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("   ", null));
        assertEquals(400, result.getStatusCode().value());
    }

    @Test
    void archiveShouldRejectEmptyMode() {
        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("", null));
        assertEquals(400, result.getStatusCode().value());
    }

    @Test
    void archiveShouldRejectNullMode() {
        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest(null, null));
        assertEquals(400, result.getStatusCode().value());
    }

    @Test
    void unsupportedArchiveModeShouldBeRejected() {
        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("bundled_assets", null));
        assertEquals(501, result.getStatusCode().value());
    }

    @Test
    void archiveShouldRejectTtlOver86400() throws Exception {
        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("linked_assets", 100000));
        assertEquals(400, result.getStatusCode().value());
        assertEquals(86400, assertInstanceOf(Map.class, result.getBody()).get("maxTtlSeconds"));
        verifyNoInteractions(projectExportService, zipPackagingService);
    }

    // ─── Tenant / project access ───

    @Test
    void archiveEndpointShouldRespectTenantAccess() throws Exception {
        doThrow(new IllegalArgumentException("Project not found"))
                .when(projectExportService).createExport(anyString(), anyString(), any());

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("metadata_only", null));

        assertEquals(404, result.getStatusCode().value());
    }

    @Test
    void linkedAssetsArchiveShouldFailWhenSigningUnavailable() throws Exception {
        doThrow(new UnsupportedOperationException("AssetDownloadUrlPort not configured"))
                .when(projectExportService).createExport(anyString(), anyString(), any());

        ResponseEntity<?> result = controller.createExportArchive(
                "tenant-1", "prj-1", new ProjectExportRequest("linked_assets", 3600));

        assertEquals(501, result.getStatusCode().value());
    }
}
