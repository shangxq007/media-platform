package com.example.platform.operation.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.platform.operation.batch.BatchStepDescriptor;
import com.example.platform.operation.batch.OperationBatchPlan;
import com.example.platform.operation.batch.ProposalBasis;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.operation.operation.OperationParameters.ReplaceShotRenditionParameters;
import com.example.platform.operation.operation.OperationTargetRequest.ClipSelectionTargetRequest;
import com.example.platform.timeline.semantics.selection.SelectionSpec.ExplicitObjectSelection;
import java.util.ArrayList;
import java.util.List;
import com.example.platform.timeline.api.revision.RevisionProvenance;
import java.util.Optional;

/**
 * Deterministic, format-versioned provenance document for one batch commit.
 *
 * <p>It is stored verbatim in {@code timeline_revision.change_summary_json} inside
 * the revision transaction. The format is bounded by {@link RevisionProvenance}
 * and contains only ordered step identities plus the batch digest — never a
 * second state snapshot.
 */
public final class BatchCommitProvenance {

    public static final String FORMAT_VERSION = "operation-batch-provenance-v1";
    private static final String RESTORE_FORMAT = "operation-batch-provenance-v3";
    private static final String HISTORICAL_V5 = "operation-batch-provenance-v5";
    private static final String PROPOSAL_FORMAT = "operation-batch-provenance-v4";
    private static final ObjectMapper JSON = new ObjectMapper();

    private BatchCommitProvenance() {
    }

    public static RevisionProvenance of(OperationBatchPlan<?> plan, String message) {
        return of(plan, message, java.util.List.of());
    }

    public static RevisionProvenance of(OperationBatchPlan<?> plan, String message,
            java.util.List<com.example.platform.operation.operation.OperationRequest> operations) {
        return of(plan, message, operations, List.of());
    }

    public static RevisionProvenance of(OperationBatchPlan<?> plan, String message,
            java.util.List<com.example.platform.operation.operation.OperationRequest> operations, List<ProposalBasis> basis) {
        boolean hasInputs = operations.stream().anyMatch(op -> op.parameters() instanceof
                com.example.platform.operation.operation.OperationParameters.CompositionAspectParameters aspect && aspect.input() != null);
        boolean restoring = operations.stream().anyMatch(op -> op.parameters() instanceof
                com.example.platform.operation.operation.OperationParameters.RestoreRevisionParameters);
        boolean replacesShot = operations.stream().anyMatch(op -> op.parameters() instanceof ReplaceShotRenditionParameters);
        String version = !basis.isEmpty() || replacesShot ? PROPOSAL_FORMAT : restoring ? RESTORE_FORMAT : hasInputs ? "operation-batch-provenance-v2" : FORMAT_VERSION;
        StringBuilder json = new StringBuilder(256 + plan.steps().size() * 220);
        json.append('{');
        field(json, "formatVersion", version).append(',');
        field(json, "batchId", plan.batchId()).append(',');
        field(json, "batchDigest", plan.batchDigest()).append(',');
        field(json, "baseRevisionId", plan.baseRevisionId()).append(',');
        field(json, "finalCandidateHash", plan.finalCandidateHash()).append(',');
        json.append("\"message\":");
        if (message == null) {
            json.append("null");
        } else {
            string(json, message);
        }
        if (restoring) {
            var restore = (com.example.platform.operation.operation.OperationParameters.RestoreRevisionParameters)
                    operations.getFirst().parameters();
            json.append(',');
            field(json, "sourceRevisionId", restore.sourceRevisionId());
        }
        json.append(",\"steps\":[");
        int basisOffset = 0;
        for (int index = 0; index < plan.steps().size(); index++) {
            BatchStepDescriptor step = plan.steps().get(index);
            if (index > 0) {
                json.append(',');
            }
            json.append('{');
            json.append("\"index\":").append(step.index()).append(',');
            field(json, "definitionId", step.definitionId()).append(',');
            field(json, "version", step.version()).append(',');
            field(json, "parameterDigest", step.parameterDigest()).append(',');
            field(json, "targetIdentity", step.targetIdentity()).append(',');
            field(json, "stepPlanDigest", step.stepPlanDigest()).append(',');
            if (hasInputs && operations.get(index).parameters() instanceof
                    com.example.platform.operation.operation.OperationParameters.CompositionAspectParameters aspect && aspect.input() != null) {
                json.append("\"input\":{");
                field(json, "kind", "source-display-aspect-v1").append(',');
                field(json, "tenantId", plan.target().tenantId()).append(',');
                field(json, "projectId", plan.target().projectId()).append(',');
                field(json, "artifactId", aspect.input().artifactId()).append(',');
                field(json, "contentDigest", aspect.input().contentDigest()).append(',');
                field(json, "streamId", aspect.input().streamId()).append(',');
                field(json, "displayAspect", aspect.aspectRatio().toString()).append("},");
            }
            if (index < operations.size() && operations.get(index).parameters() instanceof
                    com.example.platform.operation.operation.OperationParameters.SplitParameters split) {
                var target = (ClipSelectionTargetRequest) operations.get(index).target();
                var parent = ((ExplicitObjectSelection) target.selectionSpec()).clipIds().getFirst().value();
                json.append("\"splitLineage\":{");
                field(json, "parentClipId",parent).append(',');
                field(json, "rightClipId",split.rightClipId().value()).append(',');
                field(json, "timelineTime",split.splitTimelineTime().toString()).append("},");
            }
            if (replacesShot && operations.get(index).parameters() instanceof ReplaceShotRenditionParameters pins) {
                var target = (ClipSelectionTargetRequest) operations.get(index).target();
                var placement = ((ExplicitObjectSelection) target.selectionSpec()).clipIds().getFirst();
                json.append("\"renditionChange\":").append(JSON.valueToTree(new RenditionChange(placement.value(), pins)).toString()).append(',');
            }
            if (basisOffset < basis.size() && basis.get(basisOffset).stepIndex() == index) {
                json.append("\"proposalBasis\":").append(JSON.valueToTree(basis.get(basisOffset++)).toString()).append(',');
            }
            field(json, "candidateHash", step.candidateHash());
            json.append('}');
        }
        json.append("]}");
        return new RevisionProvenance(version, message, json.toString());
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Trace(String formatVersion, String batchId, String batchDigest, String baseRevisionId,
                        String finalCandidateHash, String sourceRevisionId, List<TraceStep> steps) {}

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record TraceStep(int index, String definitionId, String version, ProposalBasis proposalBasis,
                            RenditionChange renditionChange) {}
    public record RenditionChange(String placementId, ReplaceShotRenditionParameters pins) {}

    /** Expose typed editorial receipts only. Never return raw operation parameters. */
    public static Optional<Trace> proposalTrace(String json) {
        if (json == null || json.length() > RevisionProvenance.MAX_SUMMARY_LENGTH) return Optional.empty();
        try {
            var root = JSON.readTree(json);
            if (root == null) return Optional.empty();
            String format = root.path("formatVersion").textValue();
            if (!RESTORE_FORMAT.equals(format) && !FORMAT_VERSION.equals(format) && !PROPOSAL_FORMAT.equals(format) && !HISTORICAL_V5.equals(format)) return Optional.empty();
            // Read only the committed edit steps of historic v5 revisions. No current
            // command or replay authority is inferred from the retired metadata.
            if (HISTORICAL_V5.equals(format)) {
                var audit = root.path("creativeRecipe");
                if (!audit.path("recipeId").asText("").matches("[a-zA-Z0-9-]{1,64}")
                        || audit.path("version").asInt() < 1
                        || !audit.path("contentDigest").asText("").matches("[0-9a-f]{64}")
                        || !audit.path("bindingDigest").asText("").matches("[0-9a-f]{64}")
                        || !audit.path("slots").isArray() || audit.path("slots").isEmpty()
                        || audit.path("slots").size() > 8) return Optional.empty();
            }
            var steps = root.path("steps");
            if (!steps.isArray() || steps.isEmpty() || steps.size() > com.example.platform.operation.batch.OperationBatchRequest.MAX_STEPS) {
                return Optional.empty();
            }
            var trace = new ArrayList<TraceStep>();
            for (var step : steps) {
                int index = step.path("index").asInt(-1);
                String definition = step.path("definitionId").textValue();
                String version = step.path("version").textValue();
                var basis = step.has("proposalBasis") ? JSON.treeToValue(step.get("proposalBasis"), ProposalBasis.class) : null;
                if (index != trace.size() || definition == null || version == null || basis != null && basis.stepIndex() != index) {
                    return Optional.empty();
                }
                var change = step.has("renditionChange") ? JSON.treeToValue(step.get("renditionChange"), RenditionChange.class) : null;
                trace.add(new TraceStep(index, definition, version, basis, change));
            }
            if (FORMAT_VERSION.equals(format) && !java.util.Set.of(
                    "timeline.transition.audio-crossfade.create", "timeline.transition.audio-crossfade.update",
                    "timeline.transition.audio-crossfade.delete", "timeline.clip.voiceover.replace",
                    "timeline.temporal.set-rate").contains(trace.getFirst().definitionId())) return Optional.empty();
            return Optional.of(new Trace(format, root.path("batchId").textValue(), root.path("batchDigest").textValue(),
                    root.path("baseRevisionId").textValue(), root.path("finalCandidateHash").textValue(),
                    RESTORE_FORMAT.equals(format) ? root.path("sourceRevisionId").textValue() : null, List.copyOf(trace)));
        } catch (JsonProcessingException | IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    record CommittedStep(String batchId, String batchDigest, String baseRevisionId, String finalCandidateHash,
                         String definitionId, String version, String restoredFrom) {}

    /** Reads the narrow single-step provenance needed to corroborate an immutable batch receipt. */
    static Optional<CommittedStep> readSingleStep(String json) {
        if (json == null) return Optional.empty();
        try {
            var root = JSON.readTree(json);
            if (root == null || !root.isObject()) return Optional.empty();
            var format = root.path("formatVersion").textValue();
            boolean restore = RESTORE_FORMAT.equals(format);
            boolean reviewed = PROPOSAL_FORMAT.equals(format);
            if (!reviewed && !restore && !FORMAT_VERSION.equals(format)) return Optional.empty();
            var steps = root.path("steps");
            if (!steps.isArray() || steps.size() != 1 || steps.path(0).path("index").asInt(-1) != 0) return Optional.empty();
            var step = steps.path(0);
            String batch = root.path("batchId").textValue();
            String digest = root.path("batchDigest").textValue();
            String base = root.path("baseRevisionId").textValue();
            String hash = root.path("finalCandidateHash").textValue();
            String definition = step.path("definitionId").textValue();
            String version = step.path("version").textValue();
            String source = root.path("sourceRevisionId").textValue();
            if (reviewed) {
                // A rendition change can also emit v4. Only one reviewed operation can
                // corroborate branch history. The domain still checks its version, parent,
                // content hash and scoped completion before traversal.
                var evidence = step.path("proposalBasis");
                if (!evidence.isObject() || !evidence.path("stepIndex").isInt() || evidence.path("stepIndex").intValue() != 0
                        || !step.path("index").isInt() || step.has("renditionChange") || step.has("input")
                        || step.has("splitLineage") || root.has("creativeRecipe")) return Optional.empty();
                var basis = JSON.treeToValue(evidence, ProposalBasis.class);
                if (basis.source() == ProposalBasis.Source.DETECTED_SPLIT) return Optional.empty();
                restore = OperationDefinition.V3.RESTORE_REVISION.definitionId().value().equals(definition);
                if (!restore && !OperationDefinition.V3.REPLACE_VOICEOVER.definitionId().value().equals(definition)
                        && !OperationDefinition.V3.SET_SUBTITLE_CUE.definitionId().value().equals(definition))
                    return Optional.empty();
                if (restore && (source == null || source.isBlank())) return Optional.empty();
            }
            if (batch == null || digest == null || base == null || hash == null || definition == null || version == null
                    || (restore && source == null) || (!restore && root.has("sourceRevisionId"))) return Optional.empty();
            return Optional.of(new CommittedStep(batch, digest, base, hash, definition, version, source));
        } catch (JsonProcessingException | IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    private static StringBuilder field(StringBuilder json, String name, String value) {
        json.append('"').append(name).append("\":");
        string(json, value);
        return json;
    }

    private static void string(StringBuilder json, String value) {
        json.append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (character < 0x20) {
                        json.append(String.format("\\u%04x", (int) character));
                    } else {
                        json.append(character);
                    }
                }
            }
        }
        json.append('"');
    }
}
