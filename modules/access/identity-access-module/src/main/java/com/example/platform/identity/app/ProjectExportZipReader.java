package com.example.platform.identity.app;

import com.example.platform.identity.api.dto.*;
import static com.example.platform.identity.app.ProjectExportZipPackagingService.ALLOWED_ENTRIES;
import static com.example.platform.identity.app.ProjectExportZipPackagingService.CANONICAL_ROOT;
import static com.example.platform.identity.app.ProjectExportZipPackagingService.sha256hex;
import java.io.ByteArrayOutputStream;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads and validates a project-export-v1 zip archive.
 *
 * <p>Security measures:
 * <ul>
 *   <li>Entry name allowlist (prevents zip slip)</li>
 *   <li>Zip bomb protection: entry count limit, total size limit, per-entry size limit</li>
 *   <li>No path traversal: rejects {@code ..}, absolute paths, backslash traversal</li>
 *   <li>Checksum validation against sha256sums.txt</li>
 *   <li>Only reads in-memory (no temp files on disk)</li>
 * </ul>
 */
@Service
public class ProjectExportZipReader {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    // Zip bomb protection limits
    private static final long MAX_ZIP_SIZE_BYTES = 50L * 1024 * 1024; // 50 MB compressed
    private static final long MAX_UNCOMPRESSED_SIZE_BYTES = 200L * 1024 * 1024; // 200 MB uncompressed
    private static final int MAX_ENTRY_COUNT = 100;
    private static final long MAX_ENTRY_SIZE_BYTES = 50L * 1024 * 1024; // 50 MB per entry

    // Required entries that must be present
    private static final Set<String> REQUIRED_ENTRIES = Set.of(
            "manifest.json", "project.json", "assets.json"
    );

    /**
     * Result of reading and validating a zip archive.
     */
    public record ZipReadResult(
            ProjectExportPackageDto exportPackage,
            List<String> warnings,
            List<String> errors,
            boolean valid
    ) {}

    /**
     * Read and validate a project-export-v1 zip archive.
     *
     * @param zipInputStream the zip input stream
     * @param zipSize        compressed size in bytes (for size limit check)
     * @return validation result with parsed package or errors
     */
    public ZipReadResult readArchive(InputStream zipInputStream, long zipSize) {
        List<String> warnings = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        // Check compressed size
        if (zipSize > MAX_ZIP_SIZE_BYTES) {
            errors.add("Zip file exceeds maximum size of " + MAX_ZIP_SIZE_BYTES / (1024 * 1024) + " MB");
            return new ZipReadResult(null, warnings, errors, false);
        }

        Map<String, String> entryContents = new LinkedHashMap<>();
        long totalUncompressedSize = 0;
        int entryCount = 0;
        byte[] buf = new byte[8192];

        try (ZipInputStream zis = new ZipInputStream(zipInputStream)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;

                // Entry count limit
                if (entryCount > MAX_ENTRY_COUNT) {
                    errors.add("Zip contains more than " + MAX_ENTRY_COUNT + " entries (zip bomb protection)");
                    return new ZipReadResult(null, warnings, errors, false);
                }

                String rawEntryName = entry.getName();

                String pathError = validateEntryName(rawEntryName);
                String entryName = stripRootPrefix(rawEntryName);
                if (pathError != null || !ALLOWED_ENTRIES.contains(entryName)) {
                    errors.add(pathError != null ? pathError : "Zip entry has unknown root prefix or name");
                    return new ZipReadResult(null, warnings, errors, false);
                }
                if (entryContents.containsKey(entryName)) {
                    errors.add("Duplicate zip entry: " + entryName);
                    return new ZipReadResult(null, warnings, errors, false);
                }

                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                int bytesRead;
                long entrySize = 0;
                while ((bytesRead = zis.read(buf)) != -1) {
                    entrySize += bytesRead;
                    totalUncompressedSize += bytesRead;

                    // Per-entry size limit
                    if (entrySize > MAX_ENTRY_SIZE_BYTES) {
                        errors.add("Zip entry '" + entryName + "' exceeds per-entry size limit of "
                                + MAX_ENTRY_SIZE_BYTES / (1024 * 1024) + " MB");
                        return new ZipReadResult(null, warnings, errors, false);
                    }

                    // Total uncompressed size limit
                    if (totalUncompressedSize > MAX_UNCOMPRESSED_SIZE_BYTES) {
                        errors.add("Total uncompressed size exceeds " +
                                MAX_UNCOMPRESSED_SIZE_BYTES / (1024 * 1024) + " MB (zip bomb protection)");
                        return new ZipReadResult(null, warnings, errors, false);
                    }

                    buffer.write(buf, 0, bytesRead);
                }

                entryContents.put(entryName, StandardCharsets.UTF_8.newDecoder()
                        .decode(java.nio.ByteBuffer.wrap(buffer.toByteArray())).toString());
                zis.closeEntry();
            }
        } catch (IOException | IllegalArgumentException e) {
            errors.add("Failed to read zip");
            return new ZipReadResult(null, warnings, errors, false);
        }

        // Check required entries
        for (String required : REQUIRED_ENTRIES) {
            if (!entryContents.containsKey(required)) {
                errors.add("Missing required entry: " + required);
            }
        }

        if (!errors.isEmpty()) {
            return new ZipReadResult(null, warnings, errors, false);
        }

        // Validate checksums if present
        String checksumsContent = entryContents.get("checksums/sha256sums.txt");
        if (checksumsContent != null) {
            String checksumError = validateChecksums(entryContents, checksumsContent);
            if (checksumError != null) {
                errors.add(checksumError);
                return new ZipReadResult(null, warnings, errors, false);
            }
        } else {
            warnings.add("Missing checksums/sha256sums.txt — checksums not validated");
        }

        // Parse JSON entries
        try {
            JsonNode manifestNode = MAPPER.readTree(entryContents.get("manifest.json"));
            JsonNode projectNode = MAPPER.readTree(entryContents.get("project.json"));
            JsonNode assetsNode = MAPPER.readTree(entryContents.get("assets.json"));

            // Extract schema version and export mode
            String schemaVersion = manifestNode.path("schemaVersion").asText(null);
            String exportMode = manifestNode.path("exportMode").asText(null);

            // Build export package DTO
            ProjectExportManifestDto manifest = MAPPER.treeToValue(manifestNode, ProjectExportManifestDto.class);
            ProjectExportProjectDto project = MAPPER.treeToValue(projectNode, ProjectExportProjectDto.class);
            ProjectExportAssetsDto assets = MAPPER.treeToValue(assetsNode, ProjectExportAssetsDto.class);

            // Optional entries
            ProjectExportTimelineDto timeline = null;
            if (entryContents.containsKey("timeline/timeline.json")) {
                timeline = MAPPER.readValue(entryContents.get("timeline/timeline.json"),
                        ProjectExportTimelineDto.class);
            }

            ProjectExportRenderDto render = null;
            if (entryContents.containsKey("render/render-plan.json")) {
                render = MAPPER.readValue(entryContents.get("render/render-plan.json"),
                        ProjectExportRenderDto.class);
            }

            if (entryContents.containsKey("render/spatial-plan.json")) {
                var spatial = MAPPER.readValue(entryContents.get("render/spatial-plan.json"), ProjectExportRenderDto.class);
                if (spatial == null || spatial.spatialPlan() == null || spatial.renderPlan() != null
                        || (render != null && render.schemaVersion() != null && spatial.schemaVersion() != null
                            && !render.schemaVersion().equals(spatial.schemaVersion()))
                        || (render != null && render.spatialPlan() != null
                            && !render.spatialPlan().equals(spatial.spatialPlan()))) {
                    errors.add("Invalid or conflicting spatial plan");
                    return new ZipReadResult(null, warnings, errors, false);
                }
                render = render == null ? spatial : new ProjectExportRenderDto(render.schemaVersion(),
                        render.renderPlan(), spatial.spatialPlan(), render.effectTaxonomyVersion());
            }

            ProjectExportPackageDto exportPackage = new ProjectExportPackageDto(
                    schemaVersion, exportMode, manifest, project, assets, timeline, render);

            return new ZipReadResult(exportPackage, warnings, errors, true);

        } catch (Exception e) {
            errors.add("Failed to parse zip contents");
            return new ZipReadResult(null, warnings, errors, false);
        }
    }

    private static String stripRootPrefix(String path) {
        String prefix = CANONICAL_ROOT + "/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    /**
     * Validate entry name — prevent zip slip and path traversal.
     */
    private String validateEntryName(String entryName) {
        if (entryName == null || entryName.isBlank()) {
            return "Zip entry name cannot be null or blank";
        }
        if (entryName.contains("..")) {
            return "Zip entry name cannot contain '..'";
        }
        if (entryName.startsWith("/") || entryName.startsWith("\\")) {
            return "Zip entry name cannot start with / or \\";
        }
        if (entryName.contains("\\")) {
            return "Zip entry name cannot contain backslash";
        }
        return null;
    }

    /**
     * Validate checksums from sha256sums.txt against entry contents.
     */
    private String validateChecksums(Map<String, String> entryContents, String checksumsContent) {
        // Parse checksums, normalizing paths by stripping root prefix
        Map<String, String> expectedChecksums = new LinkedHashMap<>();
        for (String line : checksumsContent.split("\n")) {
            line = line.trim();
            if (line.startsWith("#") || line.isEmpty()) continue;
            String[] parts = line.split("\\s+", 2);
            if (parts.length != 2 || !parts[0].matches("[0-9a-f]{64}")) return "Invalid checksum entry";
            String path = stripRootPrefix(parts[1].trim());
            if (!entryContents.containsKey(path) || expectedChecksums.putIfAbsent(path, parts[0]) != null) {
                return "Unknown or duplicate checksum path";
            }
        }

        // sha256sums.txt should not reference itself
        if (expectedChecksums.containsKey("checksums/sha256sums.txt")) {
            return "sha256sums.txt should not reference itself";
        }

        for (var item : expectedChecksums.entrySet()) {
            String actual = sha256hex(entryContents.get(item.getKey()).getBytes(StandardCharsets.UTF_8));
            if (!item.getValue().equals(actual)) return "Checksum mismatch for " + item.getKey();
        }

        return null; // All checksums valid
    }
}
