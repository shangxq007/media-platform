package com.example.platform.prompt.domain;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;

/**
 * Prompt template with full metadata.
 */
public record PromptTemplate(
        String templateId,
        String name,
        String description,
        String category,
        List<String> tags,
        String owner,
        PromptTemplateStatus status,
        String schemaVersion,
        String currentPromptVersion,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    // Earlier writers only allocated pt-<decimal>. The ID is opaque to callers.
    // Never sniff a tag payload to infer a format: any text could be a legacy tag.
    private static final Pattern ARRAY_ID = Pattern.compile(
            "pt-j1-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    public static String newId() {
        return "pt-j1-" + UUID.randomUUID();
    }

    public static boolean hasArrayTags(String id) {
        return ARRAY_ID.matcher(id).matches();
    }

    // Preserve existing ASCII slug equivalence. A colon cannot occur in a slug.
    // Non-ASCII display names compare by exact Unicode sequence, without normalizing or folding.
    public static String businessCode(String name) {
        if (name.chars().allMatch(c -> c < 128)) {
            String slug = asciiSlug(name);
            if (!slug.isEmpty()) return slug;
        }
        return "u:" + HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8));
    }

    private static String asciiSlug(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    /** Only previous writers published the lossy slug. Empty slugs were not usable references. */
    public List<String> lookupCodes() {
        String code = businessCode(name);
        if (!hasArrayTags(templateId)) {
            String old = asciiSlug(name);
            if (!old.isEmpty() && !old.equals(code)) return List.of(code, old);
        }
        return List.of(code);
    }

    // Explicit union of Java whitespace and ECMAScript WhiteSpace / LineTerminator.
    // JSON Schema pattern uses search semantics, as does Matcher.find().
    public static final String TEXT_PATTERN =
            "[^\\u0009-\\u000d\\u001c-\\u0020\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]";
    private static final Pattern TEXT = Pattern.compile(TEXT_PATTERN);

    public static boolean hasText(String value) {
        return value != null && TEXT.matcher(value).find();
    }

    public static void checkMetadata(String name, String category, String schemaVersion, List<String> tags) {
        // Internal drafts may be incomplete. The REST creation boundary requires text.
        if (name == null || tooLong(name, 255) || tooLong(category, 128)
                || tooLong(schemaVersion, 32) || (tags != null && tags.stream()
                .anyMatch(tag -> tag == null || !StandardCharsets.UTF_8.newEncoder().canEncode(tag)))) {
            throw new IllegalArgumentException("Invalid prompt template metadata");
        }
    }

    private static boolean tooLong(String text, int limit) {
        return text != null && (text.indexOf(0) >= 0 || text.codePointCount(0, text.length()) > limit
                || !StandardCharsets.UTF_8.newEncoder().canEncode(text));
    }

    public PromptTemplate withStatus(PromptTemplateStatus newStatus) {
        return new PromptTemplate(templateId, name, description, category, tags, owner,
                newStatus, schemaVersion, currentPromptVersion, createdAt, OffsetDateTime.now());
    }

    public PromptTemplate withCurrentVersion(String version) {
        return new PromptTemplate(templateId, name, description, category, tags, owner,
                status, schemaVersion, version, createdAt, OffsetDateTime.now());
    }

    public PromptTemplate withUpdatedFields(String name, String description, String category, List<String> tags) {
        return new PromptTemplate(templateId, name, description, category, tags, owner,
                status, schemaVersion, currentPromptVersion, createdAt, OffsetDateTime.now());
    }
}
