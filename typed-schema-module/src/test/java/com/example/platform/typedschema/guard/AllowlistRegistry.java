package com.example.platform.typedschema.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Manages the stable allowlist of approved untyped jOOQ DSL call sites.
 *
 * <p>The allowlist records sites that have been reviewed and approved
 * as intentional debt. New untyped calls outside the allowlist will
 * fail the guard check.</p>
 *
 * <p>Format: one entry per line, {@code stableSiteId} format is
 * {@code filePath:lineNumber}. Lines starting with {@code #} are comments.</p>
 */
public final class AllowlistRegistry {

    private static final String COMMENT_PREFIX = "#";

    private AllowlistRegistry() {
        // utility class
    }

    /**
     * Load an allowlist file, returning the set of allowed site IDs.
     *
     * @param allowlistFile path to the allowlist file
     * @return set of allowed stable site IDs; empty set if file doesn't exist
     * @throws IOException if the file cannot be read
     */
    public static Set<String> load(Path allowlistFile) throws IOException {
        return new LinkedHashSet<>(entries(allowlistFile));
    }

    private static List<String> entries(Path file) throws IOException {
        if (Files.notExists(file)) return List.of();
        List<String> sites = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith(COMMENT_PREFIX)) continue;
            int separator = trimmed.indexOf('|');
            String site = separator < 0 ? trimmed : trimmed.substring(0, separator).trim();
            if (site.isBlank()) throw new IOException("Missing allowlist site ID");
            sites.add(site);
        }
        return sites;
    }

    /**
     * Save an allowlist to a file.
     *
     * @param allowlistFile path to the allowlist file
     * @param siteIds       set of site IDs to persist
     * @param header        comment header to prepend
     * @throws IOException if the file cannot be written
     */
    public static void save(Path allowlistFile, Set<String> siteIds, String header) throws IOException {
        List<String> lines = new ArrayList<>();
        if (header != null && !header.isEmpty()) {
            for (String h : header.split("\n")) {
                lines.add("# " + h);
            }
        }
        lines.addAll(siteIds);
        Files.write(allowlistFile, lines);
    }

    /**
     * Filter violations against the allowlist, returning only non-allowed violations.
     *
     * @param violations  all detected violations
     * @param allowedSiteIds set of approved site IDs
     * @return violations that are NOT in the allowlist
     */
    public static List<JooqUntypedCallGuard.UntypedCallViolation> filterViolations(
            List<JooqUntypedCallGuard.UntypedCallViolation> violations,
            Set<String> allowedSiteIds) {
        return violations.stream()
            .filter(v -> !allowedSiteIds.contains(v.stableSiteId()))
            .toList();
    }

    /**
     * Check whether an allowlist file has no duplicate entries.
     *
     * @param allowlistFile path to the allowlist file
     * @return true if no duplicates found (or file doesn't exist)
     * @throws IOException if the file cannot be read
     */
    public static boolean checkNoDuplicates(Path allowlistFile) throws IOException {
        var sites = entries(allowlistFile);
        return sites.size() == new LinkedHashSet<>(sites).size();
    }
}
