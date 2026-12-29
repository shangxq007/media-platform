package com.example.platform.billing.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Verify V1 definitions, V2 placement and the unique production writer for each Billing table. */
public final class BillingSchemaAssertions {
    public static final Path ROOT = locateRoot();
    private static final Path MIGRATIONS = ROOT.resolve("platform-app/src/main/resources/db/migration");
    private static final Pattern WRITE = Pattern.compile(
            "(?i)\\b(?:(?:insert\\s+into|update|delete\\s+from|merge\\s+into|truncate(?:\\s+table)?)\\s+"
                    + "(?:\"?\\w+\"?\\s*\\.\\s*)?|(?:insertInto|update|deleteFrom|mergeInto|truncate)"
                    + "\\s*\\(\\s*(?:\\w+\\s*\\.\\s*)*)\"?(\\w+)\\b");
    private static Map<String, Set<Path>> writers;

    private BillingSchemaAssertions() {}

    static String baseline() throws IOException {
        return Files.readString(MIGRATIONS.resolve("V1__baseline.sql"));
    }

    static String table(String schema, String name) throws IOException {
        int start = schema.indexOf("create table " + name + " (");
        assertTrue(start >= 0, name);
        int end = schema.indexOf("\n);", start);
        assertTrue(end > start, name);
        String placement = Files.readString(MIGRATIONS.resolve("V2__domain_schemas.sql"));
        assertTrue(placement.contains("ALTER TABLE public.\"" + name + "\" SET SCHEMA billing;"), name);
        return schema.substring(start, end);
    }

    static Set<String> writtenTables(String source) {
        Set<String> names = new HashSet<>();
        var match = WRITE.matcher(source);
        while (match.find()) names.add(match.group(1).toLowerCase(Locale.ROOT));
        return names;
    }

    public static synchronized void assertSoleWriter(String repository, String... tables) throws IOException {
        if (writers == null) {
            Map<String, Set<Path>> found = new HashMap<>();
            try (var paths = Files.walk(ROOT)) {
                for (Path path : paths.filter(p -> p.toString().endsWith(".java")
                        && p.toString().contains("/src/main/")).toList()) {
                    for (String name : writtenTables(Files.readString(path))) {
                        found.computeIfAbsent(name, k -> new HashSet<>()).add(ROOT.relativize(path));
                    }
                }
            }
            writers = found;
        }
        Path expected = Path.of("billing-module/src/main/java/com/example/platform/billing/infrastructure",
                repository + ".java");
        for (String name : tables) assertEquals(Set.of(expected), writers.get(name), name);
    }

    private static Path locateRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.isRegularFile(current.resolve("settings.gradle.kts"))) {
            current = current.getParent();
        }
        if (current == null) throw new IllegalStateException("repository root not found");
        return current;
    }
}
