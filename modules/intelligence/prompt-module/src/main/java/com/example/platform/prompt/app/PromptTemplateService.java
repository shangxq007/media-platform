package com.example.platform.prompt.app;

import com.example.platform.prompt.domain.*;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.ConfigurableErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.prompt.infrastructure.PromptJdbcRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import com.example.platform.shared.web.CommonErrorCode;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.example.platform.shared.authorization.CanonicalActor;
import org.springframework.transaction.annotation.Transactional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Comprehensive prompt template management service.
 */
@Service
public class PromptTemplateService {

    private static final Logger log = LoggerFactory.getLogger(PromptTemplateService.class);
    private static final Pattern VERSION_LABEL = Pattern.compile("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)");
    private static final Pattern FRONTMATTER_END = Pattern.compile("\\n---[ \\t]*(?=\\r?\\n|\\z)");
    private static final Pattern QUOTED_ITEM = Pattern.compile("(?:^\\[|,)\\s*\"");
    private static final com.fasterxml.jackson.databind.ObjectReader TAG_READER =
            new com.fasterxml.jackson.databind.ObjectMapper().reader()
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern VARIABLE_PATTERN = Pattern.compile("\\{\\{([^}]+)}}");

    private final Map<String, PromptTemplate> templatesById = new ConcurrentHashMap<>();
    private final Map<String, PromptTemplate> templatesByCode = new ConcurrentHashMap<>();
    private final Map<String, PromptTemplateVersion> versionsById = new ConcurrentHashMap<>();
    private final Map<String, List<PromptTemplateVersion>> versionsByTemplateId = new ConcurrentHashMap<>();
    private final Map<String, PromptExecutionRun> executionsById = new ConcurrentHashMap<>();
    private final Optional<PromptJdbcRepository> jdbcRepository;
    private final AuditPort auditPort;

    public PromptTemplateService(@Autowired(required = false) AuditPort auditPort) {
        this(Optional.empty(), auditPort);
    }

    @Autowired
    public PromptTemplateService(Optional<PromptJdbcRepository> jdbcRepository,
                                 @Autowired(required = false) AuditPort auditPort) {
        this.jdbcRepository = jdbcRepository != null ? jdbcRepository : Optional.empty();
        this.auditPort = auditPort;
    }

    /** Restores state from JDBC on application startup. */
    public synchronized void hydrateTemplate(PromptTemplate template) {
        var prior = templatesById.put(template.templateId(), template);
        if (prior != null) prior.lookupCodes().forEach(code -> templatesByCode.remove(code, prior));
        template.lookupCodes().forEach(code -> templatesByCode.put(code, template));
        versionsByTemplateId.putIfAbsent(template.templateId(), List.of());
    }

    public synchronized void restoreCatalogEntry(PromptTemplate template, List<PromptTemplateVersion> history) {
        hydrateTemplate(template);
        for (var version : history) {
            if (!template.templateId().equals(version.templateId())) {
                throw new IllegalStateException("Mismatched prompt version history");
            }
            versionsById.put(version.versionId(), version);
        }
        versionsByTemplateId.put(template.templateId(), List.copyOf(history));
    }

    public synchronized void hydrateVersion(PromptTemplateVersion version) {
        versionsById.put(version.versionId(), version);
        List<PromptTemplateVersion> versions = new ArrayList<>(listVersions(version.templateId()));
        if (versions.stream().noneMatch(v -> v.versionId().equals(version.versionId()))) {
            versions.add(version);
            versionsByTemplateId.put(version.templateId(), List.copyOf(versions));
        }
    }

    // -------------------------------------------------------------------------
    // Template CRUD
    // -------------------------------------------------------------------------

    public synchronized PromptTemplate createTemplate(String name, String description, String category,
            List<String> tags, String owner, String schemaVersion) {
        PromptTemplate.checkMetadata(name, category, schemaVersion, tags);
        if (description != null && description.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Invalid template description");
        }
        String templateId = PromptTemplate.newId();
        String code = PromptTemplate.businessCode(name);
        if (codeExists(code)) throw PromptJdbcRepository.duplicateCode(code);
        OffsetDateTime now = OffsetDateTime.now();
        PromptTemplate template = new PromptTemplate(templateId, name, description, category,
                tags != null ? List.copyOf(tags) : List.of(), owner,
                PromptTemplateStatus.DRAFT, schemaVersion == null ? "1.0.0" : schemaVersion, null, now, now);
        jdbcRepository.ifPresent(r -> r.insertTemplate(template));
        hydrateTemplate(template);
        audit("CREATE", templateId, Map.of("name", name, "category", Objects.toString(category, "")));
        log.info("PromptTemplateService: created template {} ({})", templateId, code);
        return template;
    }

    public synchronized PromptTemplate updateTemplate(String templateId, String name, String description,
            String category, List<String> tags, String author, String expected) {
        return storeTemplate(templateId, expected, "UPDATE", author, current -> {
            String effectiveName = name == null ? current.name() : name;
            PromptTemplate.checkMetadata(effectiveName, category, current.schemaVersion(), tags);
            return current.withUpdatedFields(effectiveName, description, category,
                    tags == null ? current.tags() : List.copyOf(tags));
        });
    }

    public synchronized PromptTemplate getTemplate(String templateId) {
        return findTemplateById(templateId).orElseThrow(() -> notFound(templateId));
    }

    public synchronized TemplateSnapshot snapshot(String id) {
        if (jdbcRepository.isPresent()) return jdbcRepository.get().snapshot(id);
        var template = getTemplate(id);
        return new TemplateSnapshot(template, computeChecksum(template.toString() + listVersions(id)));
    }

    public Optional<PromptTemplate> findTemplateByCode(String code) {
        if (jdbcRepository.isPresent()) {
            return listTemplates().stream().filter(t -> t.lookupCodes().contains(code)).findFirst();
        }
        return Optional.ofNullable(templatesByCode.get(code));
    }

    public Optional<PromptTemplate> findTemplateById(String templateId) {
        if (jdbcRepository.isPresent()) return jdbcRepository.get().findTemplateById(templateId);
        return Optional.ofNullable(templatesById.get(templateId));
    }

    public List<PromptTemplate> listTemplates() {
        return jdbcRepository.map(PromptJdbcRepository::loadAllTemplates)
                .orElseGet(() -> List.copyOf(templatesById.values()));
    }

    public List<PromptTemplate> listTemplatesByStatus(PromptTemplateStatus status) {
        return listTemplates().stream()
                .filter(t -> t.status() == status)
                .toList();
    }

    public synchronized PromptTemplate activateTemplate(String templateId, String author, String expected) {
        return storeTemplate(templateId, expected, "ACTIVATE", author,
                current -> current.withStatus(PromptTemplateStatus.ACTIVE));
    }

    public synchronized PromptTemplate deprecateTemplate(String templateId, String author, String expected) {
        return storeTemplate(templateId, expected, "DEPRECATE", author,
                current -> current.withStatus(PromptTemplateStatus.DEPRECATED));
    }

    public synchronized PromptTemplate archiveTemplate(String templateId, String author, String expected) {
        return storeTemplate(templateId, expected, "ARCHIVE", author,
                current -> current.withStatus(PromptTemplateStatus.ARCHIVED));
    }

    // -------------------------------------------------------------------------
    // Version Management
    // -------------------------------------------------------------------------

    public synchronized PromptTemplateVersion createVersion(String templateId, String templateBody,
            String variableSchemaJson, String changelog, String createdBy, String expected) {
        TemplateSnapshot.checkFormat(expected);
        return editVersion(templateId, expected, () -> append(getTemplate(templateId), templateBody,
                variableSchemaJson, changelog, createdBy, "USER", null, expected));
    }

    private PromptTemplateVersion editVersion(String id, String expected, Supplier<PromptTemplateVersion> edit) {
        if (jdbcRepository.isEmpty()) return edit.get();
        return jdbcRepository.get().appendConfirmed(id, expected, edit);
    }

    // Serialize label assignment through publication. JDBC also checks the persisted predecessor.
    private PromptTemplateVersion append(PromptTemplate template, String body, String schema, String change,
                                         String author, String actorType, String importedFile, String expected) {
        boolean importing = importedFile != null;
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("Prompt version body is required");
        }
        String id = template.templateId();
        // A newly imported template is inserted by the same transaction as its first version.
        Content pin = importing ? new Content(template, null) : resolveCurrent(id);
        String previous = pin.template().currentPromptVersion();
        if (!Objects.equals(previous, template.currentPromptVersion())) {
            throw new PlatformException(CommonErrorCode.CONFLICT, "Prompt version changed");
        }
        String label = nextLabel(pin);
        var version = new PromptTemplateVersion("pv-" + UUID.randomUUID(), id, label, body,
                schema, change, author, OffsetDateTime.now(), computeChecksum(body), previous, false);
        var updated = pin.template().withCurrentVersion(label);
        Runnable record = () -> {
            if (auditPort != null) {
                if (importing) {
                    auditPort.record(actorType, "CREATE", "PROMPT", "prompt_template", id,
                            Map.of("name", template.name(), "category", Objects.toString(template.category(), "")));
                }
                auditPort.record(actorType, "CREATE_VERSION", "PROMPT",
                        "prompt_template", id, Map.of("version", label, "versionId", version.versionId(),
                                "author", Objects.toString(author, "")));
                if (importing) {
                    auditPort.record(actorType, "ACTIVATE", "PROMPT", "prompt_template", id, Map.of());
                    auditPort.record(actorType, "IMPORT", "PROMPT", "prompt_template", id,
                            Map.of("fileName", importedFile));
                }
            }
        };
        if (jdbcRepository.isPresent()) {
            jdbcRepository.get().appendVersion(updated, version, importing, expected, record);
        } else {
            if (!importing) snapshot(id).require(expected);
            record.run();
        }
        // A surrounding edit transaction can still roll back after the repository returns.
        if (jdbcRepository.isPresent() && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    publishVersion(updated, version);
                }
            });
        } else {
            publishVersion(updated, version);
        }
        return version;
    }

    private synchronized void publishVersion(PromptTemplate template, PromptTemplateVersion version) {
        hydrateVersion(version);
        hydrateTemplate(template);
    }

    public synchronized PromptTemplateVersion getVersion(String versionId) {
        PromptTemplateVersion version = versionsById.get(versionId);
        if (version == null) {
            throw new PlatformException(
                    new ConfigurableErrorCode("PROMPT-404-001", 404601,
                            Map.of("en", "Prompt template version not found", "zh", "提示词模板版本不存在"),
                            "prompt", 404),
                    "Version not found: " + versionId,
                    Map.of("versionId", versionId), "en");
        }
        return version;
    }

    public synchronized List<PromptTemplateVersion> listVersions(String templateId) {
        return versionsByTemplateId.getOrDefault(templateId, List.of());
    }

    private record Content(PromptTemplate template, PromptTemplateVersion version) {}

    private Content currentContent(String id) {
        Content current = resolveCurrent(id);
        if (current.version() == null) throw unavailableContent();
        return current;
    }

    // Only a genuinely empty draft has no current content. Never infer a head from display order.
    private synchronized Content resolveCurrent(String id) {
        PromptTemplate template = getTemplate(id);
        String label = template.currentPromptVersion();
        if (!id.equals(template.templateId())) throw unavailableContent();
        if (label == null && template.status() == PromptTemplateStatus.DRAFT && history(id).isEmpty()) {
            return new Content(template, null);
        }
        if (label == null || label.isBlank()) throw unavailableContent();
        List<PromptTemplateVersion> matches = jdbcRepository
                .map(repo -> repo.currentVersions(id, label))
                .orElseGet(() -> listVersions(id).stream().filter(v -> label.equals(v.promptVersion())).toList());
        if (matches.size() != 1) throw unavailableContent();
        var version = matches.getFirst();
        checkVersion(id, label, version, true);
        return new Content(template, version);
    }

    /** A committed read must not move this writer's cached precondition. */
    public synchronized List<PromptTemplateVersion> committedVersions(String id) {
        return List.copyOf(history(id));
    }

    private List<PromptTemplateVersion> history(String id) {
        return jdbcRepository.map(repo -> repo.loadVersionsForTemplate(id)).orElseGet(() -> listVersions(id));
    }

    private void checkVersion(String id, String label, PromptTemplateVersion version, boolean current) {
        String body = version.templateBody();
        // Pre-checksum ancestors remain addressable. The current body always needs a verified digest.
        if (!id.equals(version.templateId()) || !label.equals(version.promptVersion())
                || version.versionId() == null || version.versionId().isBlank()
                || body == null || body.isBlank()
                || ((current || version.checksum() != null) && !computeChecksum(body).equals(version.checksum()))) {
            throw unavailableContent();
        }
    }

    private PlatformException unavailableContent() {
        return new PlatformException(
                new ConfigurableErrorCode("PROMPT-409-001", 409601,
                        Map.of("en", "Current prompt content unavailable", "zh", "当前提示词内容不可用"),
                        "prompt", 409),
                "Current prompt content is absent, inconsistent or changed", Map.of(), "en");
    }

    public PromptSafetyPolicyService.SafetyPolicyResult evaluateCurrentContent(
            String id, String tenant, String actor, PromptSafetyPolicyService policy) {
        Content pin = currentContent(id);
        PromptTemplateVersion version = pin.version();
        var decision = policy.evaluate(version.templateBody(), tenant, actor, "production", pin.template().category());
        // Do not publish an evaluation against a different current version, even after a rollback.
        if (!pin.equals(currentContent(id))) throw unavailableContent();
        if (auditPort != null) {
            auditPort.record(actor, "PROMPT_CONTENT_VALIDATED", "PROMPT", "prompt_template", id,
                    Map.of("tenantId", tenant, "versionId", version.versionId(),
                            "version", version.promptVersion(), "decision", decision.action().name()));
        }
        return decision;
    }

    public synchronized PromptTemplateVersion getCurrentVersion(String templateId) {
        return resolveCurrent(templateId).version();
    }

    // Shared selection boundary for inert rendering and execution, before any execution state exists.
    synchronized PromptTemplateVersion selectVersion(String id, String label) {
        if (label == null) {
            var current = getCurrentVersion(id);
            if (current == null) throw notFound(id);
            return current;
        }
        return historicalVersion(id, label).orElseThrow(() -> notFound(id));
    }

    private Optional<PromptTemplateVersion> historicalVersion(String id, String label) {
        var matches = history(id).stream().filter(v -> Objects.equals(label, v.promptVersion())).toList();
        if (matches.size() > 1 || label == null) throw unavailableContent();
        if (matches.isEmpty()) return Optional.empty();
        var match = matches.getFirst();
        checkVersion(id, label, match, false);
        return Optional.of(match);
    }

    // -------------------------------------------------------------------------
    // Diff
    // -------------------------------------------------------------------------

    public PromptVersionDiff diffVersions(String versionId1, String versionId2) {
        PromptTemplateVersion v1 = getVersion(versionId1);
        PromptTemplateVersion v2 = getVersion(versionId2);
        return new PromptVersionDiff(
                v1.promptVersion(), v2.promptVersion(),
                diffBody(v1.templateBody(), v2.templateBody()),
                !Objects.equals(v1.variableSchemaJson(), v2.variableSchemaJson()));
    }

    // -------------------------------------------------------------------------
    // Rollback
    // -------------------------------------------------------------------------

    public synchronized PromptTemplateVersion rollbackToVersion(String templateId, String targetVersion,
                                                                 String author, String expected) {
        TemplateSnapshot.checkFormat(expected);
        return editVersion(templateId, expected, () -> appendRollback(templateId, targetVersion, author, expected));
    }

    private PromptTemplateVersion appendRollback(String templateId, String targetVersion,
                                                  String author, String expected) {
        PromptTemplateVersion target = historicalVersion(templateId, targetVersion)
                .orElseThrow(() -> new PlatformException(
                        new ConfigurableErrorCode("PROMPT-404-001", 404601,
                                Map.of("en", "Target version not found", "zh", "目标版本不存在"),
                                "prompt", 404),
                        "Version not found: " + targetVersion,
                        Map.of("templateId", templateId, "version", targetVersion), "en"));

        // Create new version with old content
        return append(getTemplate(templateId), target.templateBody(), target.variableSchemaJson(),
                "Rollback to version " + targetVersion, author, "USER", null, expected);
    }

    // -------------------------------------------------------------------------
    // Render
    // -------------------------------------------------------------------------

    public PromptRenderResult render(String templateId, String promptVersion,
            Map<String, Object> variables, boolean dryRun) {
        PromptTemplateVersion version = selectVersion(templateId, promptVersion);

        String templateBody = version.templateBody();
        List<String> missingVars = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        // Extract variables from template
        Matcher matcher = VARIABLE_PATTERN.matcher(templateBody);
        StringBuilder rendered = new StringBuilder();
        StringBuilder redacted = new StringBuilder();
        int end = 0;

        while (matcher.find()) {
            rendered.append(templateBody, end, matcher.start());
            redacted.append(templateBody, end, matcher.start());
            String varName = matcher.group(1).trim();
            Object value = variables != null ? variables.get(varName) : null;
            if (value == null) {
                if (variables == null || !variables.containsKey(varName)) {
                    missingVars.add(varName);
                    warnings.add("Missing variable: " + varName);
                }
                rendered.append("{{").append(varName).append("}}");
                redacted.append("{{").append(varName).append("}}");
            } else {
                String strValue = value.toString();
                rendered.append(strValue);
                // Redact sensitive-looking variables
                if (isSensitiveVariable(varName)) {
                    redacted.append("[REDACTED]");
                    warnings.add("Sensitive variable redacted: " + varName);
                } else {
                    redacted.append(strValue);
                }
            }
            end = matcher.end();
        }
        rendered.append(templateBody.substring(end));
        redacted.append(templateBody.substring(end));

        // Check for secrets in rendered content
        if (containsSecrets(rendered.toString())) {
            warnings.add("Potential secret detected in rendered output");
        }

        return new PromptRenderResult(rendered.toString(), redacted.toString(), missingVars, warnings);
    }

    // -------------------------------------------------------------------------
    // Validation
    // -------------------------------------------------------------------------

    public PromptValidationResult validateTemplate(String templateId) {
        if (!templatesById.containsKey(templateId)) return PromptValidationResult.error(List.of("Template not found"));
        Content selected = resolveCurrent(templateId);
        PromptTemplate template = selected.template();

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        if (!PromptTemplate.hasText(template.name())) {
            errors.add("Template name is required");
        }
        if (template.schemaVersion() == null || template.schemaVersion().isBlank()) {
            warnings.add("Schema version not set, defaulting to 1.0.0");
        }

        PromptTemplateVersion currentVersion = selected.version();
        if (currentVersion == null) {
            warnings.add("No versions defined for template");
        } else {
            if (currentVersion.templateBody() == null || currentVersion.templateBody().isBlank()) {
                errors.add("Current version has empty template body");
            }
            if (containsSecrets(currentVersion.templateBody())) {
                errors.add("Template body contains potential secrets");
            }
        }

        return errors.isEmpty()
                ? new PromptValidationResult(true, List.of(), warnings)
                : new PromptValidationResult(false, errors, warnings);
    }

    // -------------------------------------------------------------------------
    // Execution
    // -------------------------------------------------------------------------

    @Transactional
    public PromptExecutionRun startExecution(CanonicalActor actor, String templateId, String promptVersion,
            String modelProvider, String modelName,
            Map<String, Object> inputVariables, String relatedPromptFile,
            String relatedManifestEntry) {
        requireMember(actor);
        PromptTemplateVersion version = selectVersion(templateId, promptVersion);

        String executionId = "pe-" + UUID.randomUUID();
        String renderedPromptHash = computeChecksum(version.templateBody());
        String redactedPreview = version.templateBody().length() > 200
                ? version.templateBody().substring(0, 200) + "..."
                : version.templateBody();

        // Redact sensitive variables
        String redactedVars = "{}";
        if (inputVariables != null) {
            Map<String, Object> redacted = new LinkedHashMap<>();
            for (var entry : inputVariables.entrySet()) {
                if (isSensitiveVariable(entry.getKey())) {
                    redacted.put(entry.getKey(), "[REDACTED]");
                } else {
                    redacted.put(entry.getKey(), entry.getValue());
                }
            }
            try {
                redactedVars = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(redacted);
            } catch (Exception e) {
                redactedVars = "{}";
            }
        }

        // Risk analysis
        PromptRiskLevel riskLevel = analyzeRisk(version.templateBody(), inputVariables);

        PromptExecutionRun run = new PromptExecutionRun(
                executionId, templateId, version.promptVersion(), actor.tenantId(), actor.actorId(),
                modelProvider, modelName, renderedPromptHash, redactedPreview,
                redactedVars, null, PromptExecutionStatus.PENDING, riskLevel,
                estimateTokens(version.templateBody()), estimateCost(version.templateBody(), modelProvider),
                OffsetDateTime.now(), null, null, null,
                relatedPromptFile, relatedManifestEntry);

        if (jdbcRepository.isPresent()) jdbcRepository.get().insertExecution(run);
        else if (executionsById.putIfAbsent(executionId, run) != null) throw executionConflict();
        auditExecution(actor, "EXECUTION_START", executionId, Map.of("templateId", templateId, "riskLevel", riskLevel.name()));
        log.info("PromptTemplateService: started execution {} for template {}", executionId, templateId);
        return run;
    }

    @Transactional
    public PromptExecutionRun completeExecution(CanonicalActor actor, String id, String summary) {
        return finish(actor, unfinished(actor, id), PromptExecutionStatus.SUCCEEDED,
                summary, null, null, "EXECUTION_COMPLETE");
    }

    @Transactional
    public PromptExecutionRun failExecution(CanonicalActor actor, String id, String code, String details) {
        var run = unfinished(actor, id);
        if (code == null || code.isBlank()) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Error code required");
        }
        return finish(actor, run, PromptExecutionStatus.FAILED, null, code, details, "EXECUTION_FAIL");
    }

    private PromptExecutionRun unfinished(CanonicalActor actor, String id) {
        var run = getExecution(actor, id);
        if (!actor.actorId().equals(run.userId())) throw denied();
        if (run.status() != PromptExecutionStatus.PENDING && run.status() != PromptExecutionStatus.RUNNING) {
            throw executionConflict();
        }
        return run;
    }

    @Transactional
    public void markReviewed(CanonicalActor actor, String id) {
        var run = getExecution(actor, id);
        if (!actor.roles().contains("ADMIN") || actor.actorId().equals(run.userId())) throw denied();
        if (run.status() != PromptExecutionStatus.REQUIRE_REVIEW) throw executionConflict();
        finish(actor, run, PromptExecutionStatus.SUCCEEDED, run.outputSummary(), null, null, "EXECUTION_REVIEW");
    }

    private PromptExecutionRun finish(CanonicalActor actor, PromptExecutionRun run, PromptExecutionStatus status,
            String summary, String code, String details, String action) {
        var next = new PromptExecutionRun(
                run.executionId(), run.templateId(), run.promptVersion(), run.tenantId(), run.userId(),
                run.modelProvider(), run.modelName(), run.renderedPromptHash(), run.redactedPromptPreview(),
                run.inputVariablesRedactedJson(), summary, status, run.riskLevel(), run.tokenEstimate(),
                run.costEstimate(), run.startedAt(), OffsetDateTime.now(), code, details,
                run.relatedPromptFile(), run.relatedManifestEntry());
        boolean changed = jdbcRepository.isPresent()
                ? jdbcRepository.get().finishExecution(run.status(), next)
                : executionsById.replace(run.executionId(), run, next);
        if (!changed) throw executionConflict();
        auditExecution(actor, action, run.executionId(), code == null ? Map.of() : Map.of("errorCode", code));
        return next;
    }

    public PromptExecutionRun getExecution(CanonicalActor actor, String id) {
        if (id == null || id.isBlank()) throw notFound("execution");
        return executions(actor, null, id).stream().findFirst().orElseThrow(() -> notFound("execution"));
    }

    public List<PromptExecutionRun> listExecutions(CanonicalActor actor, String templateId) {
        return executions(actor, templateId, null);
    }

    private List<PromptExecutionRun> executions(CanonicalActor actor, String template, String id) {
        requireMember(actor);
        String owner = actor.roles().contains("ADMIN") ? null : actor.actorId();
        if (jdbcRepository.isPresent()) {
            return jdbcRepository.get().executions(actor.tenantId(), owner, template, id);
        }
        return executionsById.values().stream()
                .filter(e -> actor.tenantId().equals(e.tenantId()) && (owner == null || owner.equals(e.userId())))
                .filter(e -> template == null || template.equals(e.templateId()))
                .filter(e -> id == null || id.equals(e.executionId()))
                .sorted(Comparator.comparing(PromptExecutionRun::startedAt).thenComparing(PromptExecutionRun::executionId))
                .toList();
    }

    private static void requireMember(CanonicalActor actor) {
        if (actor == null || actor.actorType() != com.example.platform.shared.authorization.ActorType.USER
                || actor.tenantId() == null || actor.tenantId().isBlank() || actor.actorId().isBlank()) throw denied();
    }

    private static PlatformException denied() {
        return new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Prompt execution denied");
    }

    private static PlatformException executionConflict() {
        return new PlatformException(CommonErrorCode.CONFLICT, "Prompt execution state changed");
    }

    private void auditExecution(CanonicalActor actor, String action, String id, Map<String, Object> details) {
        if (auditPort != null) auditPort.record(actor.actorId(), action, "PROMPT", "prompt_execution_run", id, details);
    }

    // -------------------------------------------------------------------------
    // Risk Analysis
    // -------------------------------------------------------------------------

    public PromptRiskLevel analyzeRisk(String content, Map<String, Object> variables) {
        if (content == null) return PromptRiskLevel.LOW;

        int score = 0;

        // Check for secrets
        if (containsSecrets(content)) score += 40;
        if (variables != null) {
            for (var entry : variables.entrySet()) {
                if (isSensitiveVariable(entry.getKey()) && entry.getValue() != null) {
                    String val = entry.getValue().toString();
                    if (val.length() > 8 && !val.startsWith("sk-") && !val.contains("***")) {
                        score += 30; // Potential unredacted secret
                    }
                }
            }
        }

        // Check for destructive commands
        if (containsDestructiveCommands(content)) score += 30;

        // Check for production access patterns
        if (containsProductionAccess(content)) score += 20;

        if (score >= 60) return PromptRiskLevel.CRITICAL;
        if (score >= 40) return PromptRiskLevel.HIGH;
        if (score >= 20) return PromptRiskLevel.MEDIUM;
        return PromptRiskLevel.LOW;
    }

    // -------------------------------------------------------------------------
    // Evaluation
    // -------------------------------------------------------------------------

    public PromptEvaluationResult evaluateExecution(CanonicalActor actor, String executionId,
            boolean acceptanceCriteriaMet, boolean documentationUpdated, boolean manifestUpdated,
            boolean testsPass, boolean hasHighRiskChanges, boolean hasHumanReviewItems,
            boolean hasScopeCreep, boolean hasFalseClaims) {
        PromptExecutionRun run = getExecution(actor, executionId);

        Map<String, String> scores = new LinkedHashMap<>();
        scores.put("acceptanceCriteria", acceptanceCriteriaMet ? "PASS" : "FAIL");
        scores.put("documentation", documentationUpdated ? "PASS" : "FAIL");
        scores.put("manifest", manifestUpdated ? "PASS" : "FAIL");
        scores.put("tests", testsPass ? "PASS" : "FAIL");
        scores.put("risk", !hasHighRiskChanges ? "PASS" : "FAIL");
        scores.put("scope", !hasScopeCreep ? "PASS" : "FAIL");
        scores.put("accuracy", !hasFalseClaims ? "PASS" : "FAIL");

        long passCount = scores.values().stream().filter("PASS"::equals).count();
        String verdict;
        if (passCount == scores.size()) verdict = "PASS";
        else if (passCount >= scores.size() * 0.7) verdict = "PASS_WITH_WARNINGS";
        else if (passCount >= scores.size() * 0.5) verdict = "NEEDS_REVIEW";
        else verdict = "FAIL";

        PromptEvaluationResult result = new PromptEvaluationResult(
                "eval-" + UUID.randomUUID(), executionId, run.templateId(),
                actor.actorId(), acceptanceCriteriaMet, documentationUpdated, manifestUpdated,
                testsPass, hasHighRiskChanges, hasHumanReviewItems, hasScopeCreep, hasFalseClaims,
                verdict, scores, OffsetDateTime.now());

        auditExecution(actor, "EVALUATE", executionId, Map.of("verdict", verdict));
        return result;
    }

    // -------------------------------------------------------------------------
    // File Scanning
    // -------------------------------------------------------------------------

    public PromptFileScanResult scanPromptFiles(List<String> fileContents, List<String> fileNames) {
        int imported = 0;
        int conflicts = 0;
        int skipped = 0;
        List<String> errors = new ArrayList<>();

        for (int i = 0; i < fileContents.size(); i++) {
            String content = fileContents.get(i);
            String fileName = fileNames.get(i);
            try {
                PromptFileMetadata metadata = parsePromptFile(content, fileName);
                if (metadata == null) {
                    skipped++;
                    continue;
                }
                if (importConflict(metadata)) {
                    conflicts++;
                    errors.add("Conflict: " + metadata.code() + " already exists from " + fileName);
                } else {
                    imported++;
                }
            } catch (Exception e) {
                errors.add("Error parsing " + fileName + ": " + e.getMessage());
            }
        }

        return new PromptFileScanResult(imported, conflicts, skipped, errors);
    }

    public synchronized PromptTemplate importPromptFile(String content, String fileName, String owner) {
        if (fileName == null || fileName.isBlank()) throw new IllegalArgumentException("File name is required");
        PromptFileMetadata metadata = parsePromptFile(content, fileName);
        if (metadata == null) {
            throw new PlatformException(
                    new ConfigurableErrorCode("PROMPT-400-001", 400601,
                            Map.of("en", "Invalid prompt file format", "zh", "无效的提示词文件格式"),
                            "prompt", 400),
                    "Could not parse prompt file: " + fileName,
                    Map.of("fileName", fileName), "en");
        }
        if (importConflict(metadata)) throw PromptJdbcRepository.duplicateCode(metadata.code());

        PromptTemplate.checkMetadata(metadata.name(), metadata.category(), metadata.schemaVersion(), metadata.tags());
        String id = PromptTemplate.newId();
        var now = OffsetDateTime.now();
        var template = new PromptTemplate(id, metadata.name(), metadata.description(), metadata.category(),
                metadata.tags(), owner, PromptTemplateStatus.ACTIVE, metadata.schemaVersion(), null, now, now);
        append(template, metadata.body(), metadata.variableSchemaJson(), "Imported from " + fileName,
                owner, "USER", fileName, null);
        return getTemplate(id);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private PromptTemplate storeTemplate(String id, String expected, String action, String author,
                                         UnaryOperator<PromptTemplate> edit) {
        TemplateSnapshot.checkFormat(expected);
        Runnable record = () -> {
            if (auditPort != null) {
                auditPort.record("USER", action, "PROMPT", "prompt_template", id, Map.of("author", author));
            }
        };
        PromptTemplate saved;
        if (jdbcRepository.isPresent()) {
            saved = jdbcRepository.get().updateTemplate(id, expected, edit, record);
        } else {
            var current = snapshot(id);
            current.require(expected);
            saved = edit.apply(current.template());
            for (String code : saved.lookupCodes()) {
                var previous = templatesByCode.get(code);
                if (previous != null && !id.equals(previous.templateId())) {
                    throw PromptJdbcRepository.duplicateCode(code);
                }
            }
            record.run();
        }
        // Publish only the snapshot returned after the JDBC proxy commits.
        hydrateTemplate(saved);
        return saved;
    }

    private boolean importConflict(PromptFileMetadata metadata) {
        String code = PromptTemplate.businessCode(metadata.name());
        return codeExists(code) || (!code.equals(metadata.code()) && codeExists(metadata.code()));
    }

    private boolean codeExists(String code) {
        return jdbcRepository.map(r -> r.existsByDerivedCode(code))
                .orElseGet(() -> templatesByCode.containsKey(code));
    }

    // Reading the confirmed body needs only its own integrity. Extending it needs a complete chain.
    private String nextLabel(Content pin) {
        if (pin.version() == null) return "1.0.0";
        String id = pin.template().templateId();
        String label = pin.version().promptVersion();
        String next = incrementVersion(label);
        Map<String, PromptTemplateVersion> byLabel = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (var row : history(id)) {
            if (next.equals(row.promptVersion())) {
                throw new PlatformException(CommonErrorCode.CONFLICT, "Prompt version already exists");
            }
            if (byLabel.put(row.promptVersion(), row) != null) ambiguous.add(row.promptVersion());
        }
        if (!pin.version().equals(byLabel.get(label))) throw unavailableContent();
        while (true) {
            var row = byLabel.get(label);
            if (row == null || ambiguous.contains(label)) throw unavailableContent();
            checkVersion(id, label, row, false);
            String parent = row.previousVersion();
            if (parent == null) {
                if (!label.endsWith(".0")) throw unavailableContent();
                return next;
            }
            // Strictly decreasing patch numbers also preclude cycles.
            if (!incrementVersion(parent).equals(label)) throw unavailableContent();
            label = parent;
        }
    }

    private String incrementVersion(String label) {
        var parts = VERSION_LABEL.matcher(label);
        if (!parts.matches()) throw unavailableContent();
        try {
            int major = Integer.parseInt(parts.group(1));
            int minor = Integer.parseInt(parts.group(2));
            int patch = Math.incrementExact(Integer.parseInt(parts.group(3)));
            return major + "." + minor + "." + patch;
        } catch (NumberFormatException | ArithmeticException invalid) {
            throw unavailableContent();
        }
    }

    private String computeChecksum(String content) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(content.hashCode());
        }
    }

    private boolean isSensitiveVariable(String name) {
        String lower = name.toLowerCase();
        return lower.contains("key") || lower.contains("secret") || lower.contains("password")
                || lower.contains("token") || lower.contains("api_key") || lower.contains("credential");
    }

    private boolean containsSecrets(String content) {
        if (content == null) return false;
        String lower = content.toLowerCase();
        return lower.contains("sk-") || lower.contains("api_key") || lower.contains("apikey")
                || lower.contains("password:") || lower.contains("secret:")
                || lower.contains("private key") || lower.contains("privatekey");
    }

    private boolean containsDestructiveCommands(String content) {
        if (content == null) return false;
        String lower = content.toLowerCase();
        return lower.contains("rm -rf") || lower.contains("terraform destroy")
                || lower.contains("tofu destroy") || lower.contains("chmod 777")
                || lower.contains("chmod -r") || lower.contains("chown -r");
    }

    private boolean containsProductionAccess(String content) {
        if (content == null) return false;
        String lower = content.toLowerCase();
        return lower.contains("production") && (lower.contains("deploy") || lower.contains("apply") || lower.contains("destroy"));
    }

    private int estimateTokens(String content) {
        if (content == null) return 0;
        return content.length() / 4; // Rough estimate: 4 chars per token
    }

    private double estimateCost(String content, String provider) {
        int tokens = estimateTokens(content);
        double costPerToken = switch (provider != null ? provider.toLowerCase() : "") {
            case "openai", "gpt-4" -> 0.00003;
            case "anthropic", "claude" -> 0.00002;
            case "glm", "glm-4" -> 0.00001;
            default -> 0.00001;
        };
        return tokens * costPerToken;
    }

    private String diffBody(String body1, String body2) {
        if (Objects.equals(body1, body2)) return "No changes";
        // Simple line-based diff
        String[] lines1 = body1.split("\n");
        String[] lines2 = body2.split("\n");
        StringBuilder diff = new StringBuilder();
        int maxLen = Math.max(lines1.length, lines2.length);
        for (int i = 0; i < maxLen; i++) {
            String l1 = i < lines1.length ? lines1[i] : "";
            String l2 = i < lines2.length ? lines2[i] : "";
            if (!l1.equals(l2)) {
                diff.append("- ").append(l1).append("\n");
                diff.append("+ ").append(l2).append("\n");
            }
        }
        return diff.toString();
    }

    private PromptFileMetadata parsePromptFile(String content, String fileName) {
        if (content == null || content.isBlank()) return null;

        // Extract metadata from markdown prompt files
        String name = fileName.replace(".md", "").replace("-", " ");
        String code = null;
        String description = "";
        String category = "general";
        List<String> tags = List.of();
        String schemaVersion = "1.0.0";
        String variableSchemaJson = "{}";
        String body = content;

        // Parse frontmatter if present
        if (content.startsWith("---")) {
            Matcher end = FRONTMATTER_END.matcher(content);
            if (end.find(3)) {
                String frontmatter = content.substring(3, end.start());
                body = content.substring(end.end()).trim();
                for (String line : frontmatter.split("\n")) {
                    line = line.trim();
                    if (line.startsWith("name:")) name = line.substring(5).trim();
                    else if (line.startsWith("code:")) code = line.substring(5).trim();
                    else if (line.startsWith("description:")) description = line.substring(12).trim();
                    else if (line.startsWith("category:")) category = line.substring(9).trim();
                    else if (line.startsWith("tags:")) tags = parseTags(line.substring(5).trim());
                    else if (line.startsWith("schemaVersion:")) schemaVersion = line.substring(15).trim();
                }
            }
        }

        return new PromptFileMetadata(name, code == null ? PromptTemplate.businessCode(name) : code, description, category, tags, schemaVersion, variableSchemaJson, body);
    }

    private List<String> parseTags(String tagsStr) {
        // Quoted JSON lists preserve embedded commas. Keep plain frontmatter comma lists as-is.
        if (tagsStr.startsWith("[") && QUOTED_ITEM.matcher(tagsStr).find()) {
            try {
                var values = TAG_READER.readTree(tagsStr);
                if (!values.isArray()) throw new IllegalArgumentException("Expected tag list");
                var tags = new ArrayList<String>();
                for (var value : values) {
                    if (!value.isTextual()) throw new IllegalArgumentException("Expected text tag");
                    tags.add(value.textValue());
                }
                return List.copyOf(tags);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalArgumentException("Invalid tag list", e);
            }
        }
        if (tagsStr.startsWith("[") && tagsStr.endsWith("]")) {
            tagsStr = tagsStr.substring(1, tagsStr.length() - 1);
        }
        return Arrays.stream(tagsStr.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private PlatformException notFound(String id) {
        return new PlatformException(
                new ConfigurableErrorCode("PROMPT-404-001", 404601,
                        Map.of("en", "Prompt template not found", "zh", "提示词模板不存在"),
                        "prompt", 404),
                "Not found: " + id,
                Map.of("id", id), "en");
    }

    private void audit(String action, String resourceId, Map<String, Object> details) {
        if (auditPort != null) {
            auditPort.record("system", action, "PROMPT", "prompt_template", resourceId, details);
        }
    }

    // -------------------------------------------------------------------------
    // Inner records
    // -------------------------------------------------------------------------

    public record PromptVersionDiff(
            String fromVersion,
            String toVersion,
            String bodyDiff,
            boolean variableSchemaChanged) {}

    public record PromptFileScanResult(
            int imported,
            int conflicts,
            int skipped,
            List<String> errors) {}

    private record PromptFileMetadata(
            String name,
            String code,
            String description,
            String category,
            List<String> tags,
            String schemaVersion,
            String variableSchemaJson,
            String body) {}
}
