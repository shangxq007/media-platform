package com.example.platform.operation.application;

import com.example.platform.operation.application.TimelineSourcePreflight.MediaRequirement;
import com.example.platform.operation.batch.OperationBatchRequest;
import com.example.platform.shared.digest.CanonicalCommandFingerprint;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

import static java.util.Map.entry;

/**
 * Resolves one bounded source-reel recipe against a saved timeline. Returns
 * an Operation proposal, without applying it or creating an execution plan.
 */
@Service
public final class RoughCutTemplatePlanner {
    static final String SCHEMA = "platform.rough-cut-template.v1";
    static final String RECIPE = "timeline.source-reel-assembly.v1";
    private static final String STEP_VERSION = "1.0";

    public enum Pick { EARLIEST_ON_REEL, LONGEST_SAVED_RANGE }
    public enum Audio { NO_SOURCE_AUDIO_ROUTE, SOURCE_AUDIO_AT_UNITY }

    public record Vocabulary(String id, int version, List<String> roles) {}
    public record Slot(String role, Pick pick, MediaRequirement mediaRequirement, Audio audio) {}
    public record Definition(String schema, String recipe, String id, int version, Vocabulary vocabulary, List<Slot> slots) {}
    public record Binding(String clipId, String role) {}
    public record Request(String baseContentHash, Definition template, List<Binding> bindings) {}
    public record Basis(String projectId, String baseRevisionId, String baseContentHash,
                        String templateId, int templateVersion, String templateDigest,
                        String vocabularyId, int vocabularyVersion, String recipe) {}
    public record Shot(String role, String trackId, String clipId, String sourceIn, String sourceOut,
                       String timelineIn, String timelineOut, MediaRequirement mediaRequirement, Audio audio) {}
    // Preview v2 distinguishes an omitted optional field from an explicit JSON null.
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProposedStep(String definitionId, String version, Target target, Map<String, Object> parameters) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Target(String clipId, List<String> clipIds, String audioTrackId) {}
    public record Plan(Basis basis, List<Shot> shots, List<ProposedStep> operations, List<String> issues) {}

    private final TimelineSourcePreflight inspection;
    private final TimelineRevisionCommands revisions;
    private final String emptyEffectDigest;

    public RoughCutTemplatePlanner(TimelineSourcePreflight inspection, TimelineRevisionCommands revisions,
                                   EffectSemanticSnapshotAuthority effects) {
        this.inspection = inspection;
        this.revisions = revisions;
        this.emptyEffectDigest = effects.mintEmpty().contentDigest();
    }

    public Plan plan(String tenant, String project, String revision, Request request) {
        if (request == null) throw new IllegalArgumentException("A pinned template instance is required.");
        var template = request.template();
        var digest = templateDigest(template);
        var timeline = inspection.resolve(tenant, project, revision, request.baseContentHash());
        var occupied = timeline.getTracks().stream().filter(track -> !track.clips().isEmpty()).toList();
        if (occupied.size() != 1 || occupied.getFirst().type() != TrackType.VIDEO || !RoughCutSourceReel.isPlain(timeline)
                || !emptyEffectDigest.equals(revisions.findById(tenant, revision).semanticContext().effectReference().contentDigest())) {
            throw new IllegalArgumentException("Template requires a plain single-track video source reel.");
        }
        var track = occupied.getFirst();
        if (track.clips().size() > RoughCutSourceReel.MAX_CLIPS) {
            throw new IllegalArgumentException("Source reel is too large for one atomic edit.");
        }
        var roleByClip = bindings(request.bindings(), template, track.clips());
        var byRole = new HashMap<String, List<TimelineClip>>();
        for (var clip : track.clips()) {
            var role = roleByClip.get(clip.getClipId().value());
            if (role != null) byRole.computeIfAbsent(role, ignored -> new ArrayList<>()).add(clip);
        }
        var basis = new Basis(project, revision, request.baseContentHash(), template.id(), template.version(), digest,
                template.vocabulary().id(), template.vocabulary().version(), template.recipe());
        var shots = new ArrayList<Shot>();
        var operations = new ArrayList<ProposedStep>();
        var issues = new ArrayList<String>();
        var remove = new Target(null, track.clips().stream().map(c -> c.getClipId().value()).toList(), null);
        operations.add(new ProposedStep("timeline.delete", STEP_VERSION, remove, Map.of()));
        var cursor = MediaTime.ZERO;
        for (var slot : template.slots()) {
            var candidates = byRole.getOrDefault(slot.role(), List.of()).stream()
                    .filter(RoughCutTemplatePlanner::hasSavedRange).sorted(order(slot.pick())).toList();
            TimelineClip chosen = null;
            for (var candidate : candidates) {
                var coverage = inspection.assess(tenant, project, candidate, slot.mediaRequirement(),
                        candidate.getTrimStart(), candidate.getTrimEnd());
                if (coverage.issue() == null) {
                    chosen = candidate;
                    break;
                }
            }
            if (chosen == null) {
                issues.add("No eligible bound shot for " + slot.role() + ".");
                continue;
            }
            var end = cursor.add(savedDuration(chosen));
            var shot = new Shot(slot.role(), track.trackId(), chosen.getClipId().value(), chosen.getTrimStart().toString(),
                    chosen.getTrimEnd().toString(), cursor.toString(), end.toString(), slot.mediaRequirement(), slot.audio());
            shots.add(shot);
            operations.add(add(shot, chosen));
            if (shot.audio() == Audio.SOURCE_AUDIO_AT_UNITY) {
                operations.add(new ProposedStep("audio.gain.set", STEP_VERSION,
                        new Target(shot.clipId(), null, shot.trackId()), Map.of("linear", 1)));
            }
            cursor = end;
        }
        return new Plan(basis, List.copyOf(shots), issues.isEmpty() ? List.copyOf(operations) : List.of(), List.copyOf(issues));
    }

    static String templateDigest(Definition template) {
        if (template == null || !SCHEMA.equals(template.schema()) || !RECIPE.equals(template.recipe())
                || !symbol(template.id()) || template.version() < 1) {
            throw new IllegalArgumentException("Expected a versioned source-reel template with recipe " + RECIPE + ".");
        }
        var vocabulary = template.vocabulary();
        if (vocabulary == null || !symbol(vocabulary.id()) || vocabulary.version() < 1 || vocabulary.roles() == null
                || vocabulary.roles().isEmpty() || vocabulary.roles().size() > RoughCutSourceReel.MAX_CLIPS
                || !vocabulary.roles().stream().allMatch(RoughCutTemplatePlanner::symbol)) {
            throw new IllegalArgumentException("Expected an explicit vocabulary ID, version and role set.");
        }
        var roles = new HashSet<>(vocabulary.roles());
        if (roles.size() != vocabulary.roles().size()) throw new IllegalArgumentException("Vocabulary roles must be unique.");
        var slots = template.slots();
        if (slots == null || slots.isEmpty() || slots.size() > roles.size()) {
            throw new IllegalArgumentException("Expected ordered template slots referencing known roles.");
        }
        var slotRoles = new HashSet<String>();
        var digest = CanonicalCommandFingerprint.builder(SCHEMA).required("recipe", template.recipe())
                .required("templateId", template.id()).required("templateVersion", Integer.toString(template.version()))
                .required("vocabularyId", vocabulary.id()).required("vocabularyVersion", Integer.toString(vocabulary.version()))
                .required("roles", String.join(",", roles.stream().sorted().toList()));
        int steps = 1; // One reel replacement delete, then add and optional audio route for each shot.
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (slot == null || !roles.contains(slot.role()) || !slotRoles.add(slot.role()) || slot.pick() == null
                    || slot.mediaRequirement() == null || slot.audio() == null) {
                throw new IllegalArgumentException("Each slot needs one unique vocabulary role and explicit policies.");
            }
            if (slot.audio() == Audio.SOURCE_AUDIO_AT_UNITY
                    && slot.mediaRequirement() != MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO) {
                throw new IllegalArgumentException("A source-audio route requires picture and embedded source audio.");
            }
            steps += slot.audio() == Audio.SOURCE_AUDIO_AT_UNITY ? 2 : 1;
            digest.required("role." + i, slot.role()).required("pick." + i, slot.pick().name())
                    .required("media." + i, slot.mediaRequirement().name()).required("audio." + i, slot.audio().name());
        }
        if (steps > OperationBatchRequest.MAX_STEPS) {
            throw new IllegalArgumentException("Template exceeds the atomic operation limit.");
        }
        return digest.sha256Hex();
    }

    private static Map<String, String> bindings(List<Binding> bindings, Definition template, List<TimelineClip> clips) {
        if (bindings == null || bindings.size() > clips.size()) {
            throw new IllegalArgumentException("Provide explicit bindings to clips in the saved reel.");
        }
        var ids = new HashSet<>(clips.stream().map(clip -> clip.getClipId().value()).toList());
        var roles = new HashSet<>(template.vocabulary().roles());
        var result = new HashMap<String, String>();
        for (var binding : bindings) {
            if (binding == null || !ids.contains(binding.clipId()) || !roles.contains(binding.role())
                    || result.putIfAbsent(binding.clipId(), binding.role()) != null) {
                throw new IllegalArgumentException("Bind each saved clip at most once to a known vocabulary role.");
            }
        }
        return result;
    }

    private static ProposedStep add(Shot shot, TimelineClip source) {
        return new ProposedStep("timeline.media-clip.add", STEP_VERSION, null, Map.ofEntries(
                entry("clipId", shot.clipId()), entry("trackId", shot.trackId()), entry("mediaAssetId", source.getMediaAssetId()),
                entry("artifactId", source.getArtifactId()), entry("contentDigest", source.getContentDigest()),
                entry("mediaStreamId", source.getMediaStreamId()), entry("rateNumerator", 1), entry("rateDenominator", 1),
                entry("direction", "FORWARD"), entry("sourceStart", shot.sourceIn()), entry("sourceEnd", shot.sourceOut()),
                entry("timelineStart", shot.timelineIn()), entry("timelineEnd", shot.timelineOut())));
    }

    static Comparator<TimelineClip> order(Pick pick) {
        var comparator = switch (pick) {
            case EARLIEST_ON_REEL -> Comparator.comparing(TimelineClip::getStartTime);
            case LONGEST_SAVED_RANGE -> Comparator.comparing(RoughCutTemplatePlanner::savedDuration).reversed();
        };
        return comparator.thenComparing(clip -> clip.getClipId().value());
    }

    private static boolean hasSavedRange(TimelineClip clip) {
        return clip.getTrimStart() != null && clip.getTrimEnd() != null && clip.getTrimEnd().compareTo(clip.getTrimStart()) > 0;
    }

    private static MediaTime savedDuration(TimelineClip clip) {
        return clip.getTrimEnd().subtract(clip.getTrimStart());
    }

    private static boolean symbol(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    }
}
