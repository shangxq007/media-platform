package com.example.platform.prompt.infrastructure;

import com.example.platform.prompt.domain.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DuplicateKeyException;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.example.platform.shared.web.ConfigurableErrorCode;
import java.util.Map;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * JDBC persistence for prompt templates, versions, and execution runs.
 */
@Repository

public class PromptJdbcRepository {

    private final JdbcTemplate jdbc;

    public PromptJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    public static PlatformException duplicateCode(String code) {
        return new PlatformException(new ConfigurableErrorCode("PROMPT-409-001", 409601,
                Map.of("en", "Prompt template code already exists", "zh", "提示词模板编码已存在"),
                "prompt", 409), "Template code already exists: " + code, Map.of("code", code), "en");
    }

    // There is no persisted code column. Serialize catalog writers, then compare in a fresh
    // READ COMMITTED statement. This also covers the insert inside appendVersion on import.
    private void lockCatalog() {
        jdbc.execute("SELECT pg_advisory_xact_lock(hashtextextended('prompt.prompt_template.codes', 0))");
    }

    private void checkCodes(PromptTemplate template) {
        var codes = template.lookupCodes();
        for (var row : loadAllTemplates()) {
            if (row.templateId().equals(template.templateId())) continue;
            for (String code : codes) {
                if (row.lookupCodes().contains(code)) throw duplicateCode(code);
            }
        }
    }

    // One MVCC read covers both raw metadata (including undecoded tags) and the exact
    // immutable version. An unrelated template cannot invalidate this snapshot.
    private static final String SNAPSHOT = """
            SELECT t.*, encode(sha256(convert_to(jsonb_build_array(t, v)::text, 'UTF8')), 'hex') AS revision
            FROM prompt.prompt_template t
            LEFT JOIN prompt.prompt_template_version v
              ON v.template_id = t.template_id AND v.prompt_version = t.current_prompt_version
            WHERE t.template_id = ?
            """;

    private record StoredTemplate(TemplateSnapshot snapshot, String rawTags) {}

    public TemplateSnapshot snapshot(String id) {
        return read(id, false).snapshot();
    }

    private StoredTemplate read(String id, boolean lock) {
        var rows = jdbc.query(lock ? SNAPSHOT + " FOR UPDATE OF t" : SNAPSHOT,
                (rs, n) -> new StoredTemplate(new TemplateSnapshot(mapTemplate(rs, n),
                        rs.getString("revision")), rs.getString("tags")), id);
        if (rows.isEmpty()) {
            throw new PlatformException(CommonErrorCode.RESOURCE_NOT_FOUND, "Prompt template not found");
        }
        return rows.getFirst();
    }

    // Advance at least one database tick on every accepted edit, even with a stalled
    // clock or restoration of all visible values. Both writers hold the same row lock.
    private static final String NEXT_TICK =
            "GREATEST(updated_at + INTERVAL '1 microsecond', clock_timestamp() AT TIME ZONE 'UTC')";

    @Transactional
    public PromptTemplate updateTemplate(String id, String expected, UnaryOperator<PromptTemplate> edit,
                                         Runnable recordSuccess) {
        lockCatalog();
        var stored = read(id, true);
        stored.snapshot().require(expected);
        var current = stored.snapshot().template();
        var next = edit.apply(current);
        if (!current.name().equals(next.name())) checkCodes(next);
        // An old column can decode to a list that cannot be encoded back in isolation.
        String tags = current.tags().equals(next.tags()) ? stored.rawTags() : encodeTags(next);
        int changed = jdbc.update("""
                UPDATE prompt.prompt_template SET
                name = ?, description = ?, category = ?, tags = ?, status = ?, updated_at = %s
                WHERE template_id = ?
                """.formatted(NEXT_TICK), next.name(), next.description(), next.category(), tags,
                next.status().name(), id);
        if (changed != 1) throw new PlatformException(CommonErrorCode.CONFLICT, "Prompt version changed");
        recordSuccess.run();
        return snapshot(id).template();
    }

    /** A create must never update an existing identity, even across processes. */
    @Transactional
    public void insertTemplate(PromptTemplate template) {
        lockCatalog();
        checkCodes(template);
        String tags = encodeTags(template);
        jdbc.update("""
                INSERT INTO prompt.prompt_template
                (template_id, name, description, category, tags, owner, status,
                 schema_version, current_prompt_version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                template.templateId(),
                template.name(),
                template.description(),
                template.category(),
                tags,
                template.owner(),
                template.status().name(),
                template.schemaVersion(),
                template.currentPromptVersion(),
                Timestamp.from(template.createdAt().toInstant()),
                Timestamp.from(template.updatedAt().toInstant()));
    }

    public List<PromptTemplateVersion> currentVersions(String templateId, String label) {
        return jdbc.query("""
                SELECT v.* FROM prompt.prompt_template t
                JOIN prompt.prompt_template_version v
                  ON t.template_id = v.template_id AND t.current_prompt_version = v.prompt_version
                WHERE t.template_id = ? AND t.current_prompt_version = ?
                """, this::mapVersion, templateId, label);
    }

    /** Lock before reading a rollback source, head or history. Keep the editor's
     * original precondition through allocation, insert, pointer update and audit. */
    @Transactional
    public PromptTemplateVersion appendConfirmed(String id, String expected, Supplier<PromptTemplateVersion> edit) {
        read(id, true).snapshot().require(expected);
        return edit.get();
    }

    /** A label is immutable. A stale head must not silently overwrite another writer. */
    @Transactional
    public void appendVersion(PromptTemplate next, PromptTemplateVersion version, boolean importing,
                              String expected, Runnable recordSuccess) {
        try {
            if (importing) {
                insertTemplate(next);
            } else {
                read(version.templateId(), true).snapshot().require(expected);
            }
            saveVersion(version);
            if (!importing && jdbc.update("""
                    UPDATE prompt.prompt_template SET current_prompt_version = ?, updated_at = %s
                    WHERE template_id = ? AND current_prompt_version IS NOT DISTINCT FROM ?
                    """.formatted(NEXT_TICK), version.promptVersion(),
                    version.templateId(), version.previousVersion()) != 1) {
                throw new PlatformException(CommonErrorCode.CONFLICT, "Prompt version changed");
            }
        } catch (DuplicateKeyException conflict) {
            throw new PlatformException(CommonErrorCode.CONFLICT, "Prompt version already exists");
        }
        recordSuccess.run();
    }

    public void saveVersion(PromptTemplateVersion version) {
        jdbc.update("""
                INSERT INTO prompt.prompt_template_version
                (version_id, template_id, prompt_version, template_body, variable_schema_json,
                 changelog, created_by, created_at, checksum, previous_version, deprecated)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                version.versionId(),
                version.templateId(),
                version.promptVersion(),
                version.templateBody(),
                version.variableSchemaJson(),
                version.changelog(),
                version.createdBy(),
                Timestamp.from(version.createdAt().toInstant()),
                version.checksum(),
                version.previousVersion(),
                version.deprecated());
    }

    public void insertExecution(PromptExecutionRun run) {
        jdbc.update("""
                INSERT INTO prompt.prompt_execution_run
                (execution_id, template_id, prompt_version, tenant_id, user_id,
                 model_provider, model_name, rendered_prompt_hash, redacted_prompt_preview,
                 input_variables_redacted_json, output_summary, status, risk_level,
                 token_estimate, cost_estimate, started_at, finished_at,
                 error_code, error_details_json, related_prompt_file, related_manifest_entry)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                run.executionId(),
                run.templateId(),
                run.promptVersion(),
                run.tenantId(),
                run.userId(),
                run.modelProvider(),
                run.modelName(),
                run.renderedPromptHash(),
                run.redactedPromptPreview(),
                run.inputVariablesRedactedJson(),
                run.outputSummary(),
                run.status().name(),
                run.riskLevel().name(),
                run.tokenEstimate(),
                run.costEstimate(),
                Timestamp.from(run.startedAt().toInstant()),
                run.finishedAt() != null ? Timestamp.from(run.finishedAt().toInstant()) : null,
                run.errorCode(),
                run.errorDetailsJson(),
                run.relatedPromptFile(),
                run.relatedManifestEntry());
    }

    public boolean finishExecution(PromptExecutionStatus expected, PromptExecutionRun run) {
        return jdbc.update("""
                UPDATE prompt.prompt_execution_run
                SET status = ?, output_summary = ?, finished_at = ?, error_code = ?, error_details_json = ?
                WHERE tenant_id = ? AND user_id = ? AND execution_id = ? AND status = ?
                """, run.status().name(), run.outputSummary(), Timestamp.from(run.finishedAt().toInstant()),
                run.errorCode(), run.errorDetailsJson(), run.tenantId(), run.userId(), run.executionId(),
                expected.name()) == 1;
    }

    public boolean existsByDerivedCode(String code) {
        List<PromptTemplate> all = loadAllTemplates();
        return all.stream().anyMatch(t -> t.lookupCodes().contains(code));
    }

    public List<PromptTemplate> loadAllTemplates() {
        return jdbc.query("SELECT * FROM prompt.prompt_template ORDER BY created_at", this::mapTemplate);
    }

    public List<PromptTemplateVersion> loadVersionsForTemplate(String templateId) {
        return jdbc.query(
                """
                SELECT * FROM prompt.prompt_template_version WHERE template_id = ?
                ORDER BY created_at, length(prompt_version), prompt_version, version_id
                """,
                this::mapVersion,
                templateId);
    }

    public List<PromptExecutionRun> executions(String tenant, String owner, String template, String id) {
        return jdbc.query("""
                SELECT * FROM prompt.prompt_execution_run
                WHERE tenant_id = ?
                  AND (CAST(? AS varchar) IS NULL OR user_id = ?)
                  AND (CAST(? AS varchar) IS NULL OR template_id = ?)
                  AND (CAST(? AS varchar) IS NULL OR execution_id = ?)
                ORDER BY started_at, execution_id
                """, this::mapExecution, Objects.requireNonNull(tenant), owner, owner, template, template, id, id);
    }

    public Optional<PromptTemplate> findTemplateById(String templateId) {
        List<PromptTemplate> rows = jdbc.query(
                "SELECT * FROM prompt.prompt_template WHERE template_id = ?",
                this::mapTemplate,
                templateId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private PromptTemplate mapTemplate(ResultSet rs, int rowNum) throws SQLException {
        String tagsRaw = rs.getString("tags");
        List<String> tags = PromptTemplate.hasArrayTags(rs.getString("template_id"))
                ? decodeArray(tagsRaw) : legacyTags(tagsRaw);
        return new PromptTemplate(
                rs.getString("template_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("category"),
                tags,
                rs.getString("owner"),
                PromptTemplateStatus.valueOf(rs.getString("status")),
                rs.getString("schema_version"),
                rs.getString("current_prompt_version"),
                toOffset(rs.getTimestamp("created_at")),
                toOffset(rs.getTimestamp("updated_at")));
    }

    private PromptTemplateVersion mapVersion(ResultSet rs, int rowNum) throws SQLException {
        return new PromptTemplateVersion(
                rs.getString("version_id"),
                rs.getString("template_id"),
                rs.getString("prompt_version"),
                rs.getString("template_body"),
                rs.getString("variable_schema_json"),
                rs.getString("changelog"),
                rs.getString("created_by"),
                toOffset(rs.getTimestamp("created_at")),
                rs.getString("checksum"),
                rs.getString("previous_version"),
                rs.getBoolean("deprecated"));
    }

    private PromptExecutionRun mapExecution(ResultSet rs, int rowNum) throws SQLException {
        Timestamp finished = rs.getTimestamp("finished_at");
        return new PromptExecutionRun(
                rs.getString("execution_id"),
                rs.getString("template_id"),
                rs.getString("prompt_version"),
                rs.getString("tenant_id"),
                rs.getString("user_id"),
                rs.getString("model_provider"),
                rs.getString("model_name"),
                rs.getString("rendered_prompt_hash"),
                rs.getString("redacted_prompt_preview"),
                rs.getString("input_variables_redacted_json"),
                rs.getString("output_summary"),
                PromptExecutionStatus.valueOf(rs.getString("status")),
                PromptRiskLevel.valueOf(rs.getString("risk_level")),
                rs.getInt("token_estimate"),
                rs.getDouble("cost_estimate"),
                toOffset(rs.getTimestamp("started_at")),
                finished != null ? toOffset(finished) : null,
                rs.getString("error_code"),
                rs.getString("error_details_json"),
                rs.getString("related_prompt_file"),
                rs.getString("related_manifest_entry"));
    }

    private static OffsetDateTime toOffset(Timestamp ts) {
        if (ts == null) {
            return OffsetDateTime.now(ZoneOffset.UTC);
        }
        return ts.toInstant().atOffset(ZoneOffset.UTC);
    }

    private static List<String> legacyTags(String text) {
        if (text == null || text.isBlank()) return List.of();
        return Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static String encodeTags(PromptTemplate template) {
        List<String> values = template.tags() == null ? List.of() : List.copyOf(template.tags());
        if (!PromptTemplate.hasArrayTags(template.templateId())) {
            String text = values.isEmpty() ? null : String.join(",", values);
            if (!legacyTags(text).equals(values)) {
                throw new IllegalArgumentException("These tags cannot be stored losslessly on a legacy template");
            }
            return text;
        }
        try {
            return JSON.writeValueAsString(values);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid prompt tags", invalid);
        }
    }

    private static List<String> decodeArray(String text) {
        try {
            var array = JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(text);
            if (array == null || !array.isArray()) throw new IllegalStateException("Missing prompt tag array");
            var values = new ArrayList<String>();
            for (var item : array) {
                if (!item.isTextual()) throw new IllegalStateException("Invalid stored prompt tag");
                values.add(item.textValue());
            }
            return List.copyOf(values);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid stored prompt tags", invalid);
        }
    }

    public static String derivedCode(String name) {
        return PromptTemplate.businessCode(name);
    }
}
