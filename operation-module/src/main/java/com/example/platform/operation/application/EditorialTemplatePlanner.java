package com.example.platform.operation.application;

import com.example.platform.operation.application.TimelineSourcePreflight.MediaRequirement;
import com.example.platform.operation.batch.OperationBatchRequest;
import com.example.platform.shared.digest.CanonicalCommandFingerprint;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineVideoSourceInspection;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.api.shotlabels.EditorialVocabulary;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

import static com.example.platform.operation.application.EditorialOperations.*;

/** Both recipes produce a read-only proposal for the canonical Batch v2 Preview/Apply boundary. */
@Service
public final class EditorialTemplatePlanner {
    static final String SCHEMA = "platform.editorial-template.v1";
    static final String ASSEMBLE = "timeline.source-reel-assembly.v1";
    static final String EXISTING = "timeline.existing-cut-transitions.v1";
    private static final ObjectMapper JSON = new ObjectMapper();

    public enum Pick { EARLIEST_ON_REEL, LONGEST_SAVED_RANGE, REQUIRE_CHOICE }
    public enum Audio { NO_SOURCE_AUDIO_ROUTE, SOURCE_AUDIO_AT_UNITY }
    public enum Length { KEEP_FULL, FIT_TARGET }
    public record Slot(String role, Pick pick, MediaRequirement mediaRequirement, Audio audio, Length length) {}
    public record Reel(String defaultDuration, String minimumFitDuration) {}
    public record Cut(String from, String to) {}
    public record Transition(String definitionId, String duration, String direction, String curve) {}
    public record Rule(String from, String to, String code, String reason, Transition transition) {}
    public record TransitionPolicy(String id, int version, List<Rule> rules) {}
    public record Definition(String schema, String recipe, String id, int version, String title, EditorialVocabulary vocabulary,
                             Reel reel, List<Slot> slots, List<Cut> cuts, TransitionPolicy transitionPolicy) {}
    public record ClipRef(String trackId, String clipId) {}
    public record Binding(String trackId, String clipId, String role) {}
    public record Request(String baseContentHash, Definition template, List<Binding> bindings, Map<String, ClipRef> choices,
                          String targetDuration, Integer savedLabelVersion) {}
    public record Basis(String projectId, String baseRevisionId, String baseContentHash,
                        String templateId, int templateVersion, String templateDigest,
                        String vocabularyId, int vocabularyVersion, String recipe, Integer savedLabelVersion) {}
    public record Candidate(String trackId, String clipId, String sourceIn, String sourceOut) {}
    public record Role(String id, List<Candidate> candidates, ClipRef selected) {}
    public record Shot(String role, String trackId, String clipId, String sourceIn, String sourceOut,
                       String timelineIn, String timelineOut, MediaRequirement mediaRequirement, Audio audio) {}
    public record CutDecision(String from, String to, String trackId, String outgoingClipId, String incomingClipId,
                              String cutTime, String outcome, String reason, Transition transition) {}
    public record Plan(Basis basis, List<Role> roles, List<Shot> shots, List<CutDecision> cuts,
                       String targetDuration, String duration, String shortfall, List<TimelineOperationStep> operations,
                       List<String> issues, List<String> exclusions) {}
    record BoundClip(String trackId, TimelineClip clip) {
        ClipRef ref() { return new ClipRef(trackId, clip.getClipId().value()); }
    }
    record Selection(List<Role> roles, Map<String, BoundClip> selected, List<String> issues) {}

    private final TimelineSourcePreflight inspection;
    private final TimelineRevisionCommands revisions;
    private final TimelineShotLabels labels;
    private final String emptyEffectDigest;

    public EditorialTemplatePlanner(TimelineSourcePreflight inspection, TimelineRevisionCommands revisions,
                                    TimelineShotLabels labels, EffectSemanticSnapshotAuthority effects) {
        this.inspection = inspection;
        this.revisions = revisions;
        this.labels = labels;
        this.emptyEffectDigest = effects.mintEmpty().contentDigest();
    }

    public Plan plan(String tenant, String project, String revision, Request request) {
        if (request == null) throw new IllegalArgumentException("A pinned template instance is required.");
        var template = request.template();
        var digest = templateDigest(template);
        var timeline = inspection.resolve(tenant, project, revision, request.baseContentHash());
        var clips = new LinkedHashMap<ClipRef, BoundClip>();
        timeline.getTracks().stream().filter(track -> track.type() == TrackType.VIDEO).forEach(track -> {
            for (var clip : track.clips()) {
                var bound = new BoundClip(track.trackId(), clip);
                clips.put(bound.ref(), bound);
            }
        });
        List<Binding> bindings = request.bindings();
        Integer version = null;
        if (bindings == null) {
            var saved = labels.load(tenant, project, revision, request.baseContentHash(), null).orElseThrow();
            if (request.savedLabelVersion() != null && request.savedLabelVersion() != saved.version()) {
                throw new IllegalArgumentException("Saved label version changed. Read the current pinned labels before planning.");
            }
            if (saved.version() > 0 && !template.vocabulary().equals(saved.document().vocabulary())) {
                throw new IllegalArgumentException("Template vocabulary does not match the saved label definition.");
            }
            version = saved.version() > 0 ? saved.version() : null;
            bindings = saved.document().shots().stream().map(shot -> new Binding(shot.trackId(), shot.clipId(), shot.label())).toList();
        } else if (request.savedLabelVersion() != null) {
            throw new IllegalArgumentException("Choose explicit bindings or a saved label version, not both.");
        }
        var roleToClips = resolveBindings(bindings, template, clips);
        var basis = new Basis(project, revision, request.baseContentHash(), template.id(), template.version(), digest,
                template.vocabulary().id(), template.vocabulary().version(), template.recipe(), version);
        var choices = request.choices() == null ? Map.<String,ClipRef>of() : request.choices();
        var slotIds = template.slots().stream().map(Slot::role).toList();
        if (!slotIds.containsAll(choices.keySet()) || choices.values().stream().anyMatch(v -> v == null
                || v.trackId() == null || v.clipId() == null)) {
            throw new IllegalArgumentException("Choose clips only for a declared template role.");
        }
        if (EXISTING.equals(template.recipe())) {
            if (request.targetDuration() != null) throw new IllegalArgumentException("Existing-cut planning does not assemble a target duration.");
            return EditorialTransitionRecipe.plan(timeline, template, basis, select(template.slots(), roleToClips, choices));
        }
        var occupied = timeline.getTracks().stream().filter(track -> !track.clips().isEmpty()).toList();
        if (occupied.size() != 1 || occupied.getFirst().type() != TrackType.VIDEO || !RoughCutSourceReel.isPlain(timeline)
                || !emptyEffectDigest.equals(revisions.findById(tenant, revision).semanticContext().effectReference().contentDigest())) {
            throw new IllegalArgumentException("Template requires a plain single-track video source reel.");
        }
        var track = occupied.getFirst();
        if (track.clips().size() > RoughCutSourceReel.MAX_CLIPS) {
            throw new IllegalArgumentException("Source reel is too large for one atomic edit.");
        }
        var usable = new HashMap<String, List<BoundClip>>();
        var exclusions = new ArrayList<String>();
        var minimum = positiveTime(template.reel().minimumFitDuration());
        for (var slot : template.slots()) {
            var eligible = new ArrayList<BoundClip>();
            for (var bound : roleToClips.getOrDefault(slot.role(), List.of())) {
                var clip = bound.clip();
                if (!validRange(clip)) continue;
                // An unused suffix must not disqualify a candidate before target allocation.
                var initialEnd = slot.length() == Length.KEEP_FULL ? clip.getTrimEnd()
                        : clip.getTrimStart().add(min(minimum, savedDuration(clip)));
                var coverage = inspection.assess(tenant, project, clip, slot.mediaRequirement(), clip.getTrimStart(), initialEnd);
                if (coverage.issue() == null) eligible.add(bound);
                else exclusions.add(sourceExclusion(bound, coverage));
            }
            usable.put(slot.role(), eligible);
        }
        String time = request.targetDuration() == null ? template.reel().defaultDuration() : request.targetDuration();
        var observations = new HashMap<WindowKey, java.util.Optional<String>>();
        return selectFitted(basis, template, track, usable, choices, time == null ? null : positiveTime(time), exclusions,
                (bound, shot) -> observations.computeIfAbsent(new WindowKey(bound.ref(), shot.mediaRequirement(),
                        shot.sourceIn(), shot.sourceOut()), window -> {
                    var coverage = inspection.assess(tenant, project, bound.clip(), window.requirement(),
                            MediaTime.parse(window.in()), MediaTime.parse(window.out()));
                    return coverage.issue() == null ? java.util.Optional.empty()
                            : java.util.Optional.of(sourceExclusion(bound, coverage));
                }).orElse(null));
    }

    /** Retry only automatic fitted choices. Every retry allocates a complete new set of windows. */
    static Plan selectFitted(Basis basis, Definition template, TimelineTrack track,
                            Map<String, List<BoundClip>> eligible, Map<String, ClipRef> choices,
                            MediaTime target, List<String> exclusions,
                            java.util.function.BiFunction<BoundClip, Shot, String> check) {
        var remaining = new HashMap<>(eligible);
        var rejected = new ArrayList<>(exclusions);
        var fits = template.slots().stream().filter(slot -> slot.length() == Length.FIT_TARGET)
                .map(Slot::role).collect(java.util.stream.Collectors.toUnmodifiableSet());
        var requestChoice = template.slots().stream().filter(slot -> slot.pick() == Pick.REQUIRE_CHOICE
                && !choices.containsKey(slot.role())).toList();
        if (fits.isEmpty()) {
            return assemble(basis, template, track, select(template.slots(), remaining, choices), target, rejected);
        }
        while (true) {
            // Allocate provisionally for REQUIRE_CHOICE so eligibility is determined on the
            // delivered window, not on the minimum prefix.
            var proposed = new HashMap<>(choices);
            for (var slot : requestChoice) {
                if (remaining.getOrDefault(slot.role(), List.of()).isEmpty()) continue;
                var first = remaining.get(slot.role()).stream().min(order(slot.pick())).orElseThrow();
                proposed.put(slot.role(), first.ref());
            }
            var selected = select(template.slots(), remaining, proposed);
            var plan = assemble(basis, template, track, selected, target, rejected);
            var failures = windowFailures(plan, selected, fits, check);
            if (failures.isEmpty()) {
                if (target != null && selected.issues().isEmpty() && plan.shortfall() != null
                        && !MediaTime.ZERO.equals(MediaTime.parse(plan.shortfall()))
                        && retryInsufficientCapacity(template.slots(), remaining, selected, choices)) continue;
                return choiceIfAmbiguous(basis, template, track, target, remaining, proposed, requestChoice,
                        fits, check, plan);
            }
            var first = failures.stream().filter(failure -> !choices.containsKey(failure.role()))
                    .filter(failure -> remaining.get(failure.role()).size() > 1).findFirst().orElse(null);
            if (first == null) return nonCommittable(plan, failures.stream().map(WindowFailure::detail).toList());
            var chosen = selected.selected().get(first.role());
            var alternatives = remaining.get(first.role()).stream().filter(item -> !item.ref().equals(chosen.ref())).toList();
            rejected.add(first.detail());
            remaining.put(first.role(), alternatives);
        }
    }

    private static boolean retryInsufficientCapacity(List<Slot> slots, Map<String, List<BoundClip>> remaining,
                                                     Selection selected, Map<String, ClipRef> choices) {
        // Prefer retaining earlier ranked slots if an automatic replacement is needed.
        for (var slot : slots.reversed()) {
            if (slot.length() != Length.FIT_TARGET || choices.containsKey(slot.role())) continue;
            var bound = selected.selected().get(slot.role());
            if (bound == null) continue;
            var duration = savedDuration(bound.clip());
            var longer = remaining.get(slot.role()).stream()
                    .filter(candidate -> savedDuration(candidate.clip()).compareTo(duration) > 0).toList();
            if (!longer.isEmpty()) {
                remaining.put(slot.role(), longer);
                return true;
            }
        }
        return false;
    }

    private static Plan choiceIfAmbiguous(Basis basis, Definition template, TimelineTrack track, MediaTime target,
                                          Map<String, List<BoundClip>> remaining,
                                          Map<String, ClipRef> proposed, List<Slot> requestChoice, Set<String> fits,
                                          java.util.function.BiFunction<BoundClip, Shot, String> check, Plan plan) {
        if (plan.operations().isEmpty()) return plan;
        var roles = new ArrayList<>(plan.roles());
        var issues = new ArrayList<String>();
        for (var slot : requestChoice) {
            var options = new ArrayList<Candidate>();
            for (var alternative : remaining.getOrDefault(slot.role(), List.of()).stream().sorted(order(slot.pick())).toList()) {
                var trial = new HashMap<>(proposed);
                trial.put(slot.role(), alternative.ref());
                var selected = select(template.slots(), remaining, trial);
                var allocated = assemble(basis, template, track, selected, target, List.of());
                if (!allocated.operations().isEmpty() && windowFailures(allocated, selected, fits, check).isEmpty()) {
                    var clip = alternative.clip();
                    options.add(new Candidate(alternative.trackId(), alternative.ref().clipId(),
                            show(clip.getTrimStart()), show(clip.getTrimEnd())));
                }
            }
            if (options.size() <= 1) continue;
            issues.add("Choose one of the eligible shots for " + slot.role() + ".");
            roles.replaceAll(role -> role.id().equals(slot.role()) ? new Role(role.id(), List.copyOf(options), null) : role);
        }
        if (issues.isEmpty()) return plan;
        return new Plan(plan.basis(), List.copyOf(roles), List.of(), List.of(), plan.targetDuration(), "0",
                plan.targetDuration(), List.of(), List.copyOf(issues), plan.exclusions());
    }

    private record WindowKey(ClipRef clip, MediaRequirement requirement, String in, String out) {}

    private record WindowFailure(String role, String detail) {}

    private static List<WindowFailure> windowFailures(Plan plan, Selection selected, Set<String> fits,
                                                       java.util.function.BiFunction<BoundClip, Shot, String> check) {
        var failures = new ArrayList<WindowFailure>();
        for (var shot : plan.shots()) {
            if (!fits.contains(shot.role())) continue;
            var issue = check.apply(selected.selected().get(shot.role()), shot);
            if (issue != null) failures.add(new WindowFailure(shot.role(), issue));
        }
        return failures;
    }

    private static Plan nonCommittable(Plan plan, List<String> failed) {
        var issues = new ArrayList<>(plan.issues());
        issues.addAll(failed);
        var exclusions = new ArrayList<>(plan.exclusions());
        exclusions.addAll(failed);
        return new Plan(plan.basis(), plan.roles(), plan.shots(), plan.cuts(), plan.targetDuration(),
                plan.duration(), plan.shortfall(), List.of(), List.copyOf(issues), List.copyOf(exclusions));
    }

    private static String sourceExclusion(BoundClip bound, TimelineVideoSourceInspection.VideoUse coverage) {
        var issue = coverage.issue();
        var stream = switch (issue.streamKind()) {
            case "VIDEO" -> coverage.videoStreamId();
            case "AUDIO" -> coverage.audioStreamId();
            default -> null;
        };
        return bound.trackId() + " / " + bound.ref().clipId()
                + (stream == null ? "" : " · " + stream) + " · " + issue.reason();
    }

    static Plan assemble(Basis basis, Definition template, TimelineTrack track, Selection selection,
                         MediaTime target, List<String> exclusions) {
        var issues = new ArrayList<>(selection.issues());
        var slots = template.slots().stream().filter(slot -> selection.selected().containsKey(slot.role())).toList();
        var minimum = positiveTime(template.reel().minimumFitDuration());
        MediaTime capacity = MediaTime.ZERO;
        MediaTime required = MediaTime.ZERO;
        for (var slot : slots) {
            var duration = savedDuration(selection.selected().get(slot.role()).clip());
            capacity = capacity.add(duration);
            required = required.add(slot.length() == Length.KEEP_FULL ? duration : min(minimum, duration));
        }
        MediaTime limit = target == null ? capacity : min(target, capacity);
        if (limit.compareTo(required) < 0) {
            issues.add("Target cannot retain the required full ranges and minimum duration of the other selected shots.");
            return new Plan(basis, selection.roles(), List.of(), List.of(), show(target), "0", show(target),
                    List.of(), List.copyOf(issues), List.copyOf(exclusions));
        }
        var shots = new ArrayList<Shot>();
        var operations = new ArrayList<TimelineOperationStep>();
        operations.add(deleteReel(track));
        var cursor = MediaTime.ZERO;
        for (var slot : slots) {
            var clip = selection.selected().get(slot.role()).clip();
            var duration = savedDuration(clip);
            required = required.subtract(slot.length() == Length.KEEP_FULL ? duration : min(minimum, duration));
            var length = slot.length() == Length.KEEP_FULL ? duration : min(duration, limit.subtract(cursor).subtract(required));
            var end = cursor.add(length);
            var shot = new Shot(slot.role(), track.trackId(), clip.getClipId().value(), clip.getTrimStart().toString(),
                    clip.getTrimStart().add(length).toString(), cursor.toString(), end.toString(), slot.mediaRequirement(), slot.audio());
            shots.add(shot);
            operations.add(add(shot, clip));
            if (shot.audio() == Audio.SOURCE_AUDIO_AT_UNITY) {
                operations.add(routeSourceAudio(shot));
            }
            cursor = end;
        }
        var shortfall = target == null ? MediaTime.ZERO : target.subtract(cursor);
        if (shortfall.compareTo(MediaTime.ZERO) > 0) issues.add("Selected material falls short by " + shortfall + " s.");
        return new Plan(basis, selection.roles(), List.copyOf(shots), List.of(), show(target), cursor.toString(), shortfall.toString(),
                issues.isEmpty() ? List.copyOf(operations) : List.of(), List.copyOf(issues), List.copyOf(exclusions));
    }

    static Selection select(List<Slot> slots, Map<String, List<BoundClip>> inputs, Map<String, ClipRef> choices) {
        var roles = new ArrayList<Role>();
        var selected = new HashMap<String, BoundClip>();
        var issues = new ArrayList<String>();
        for (var slot : slots) {
            var candidates = inputs.getOrDefault(slot.role(), List.of()).stream().sorted(order(slot.pick())).toList();
            var choice = choices.get(slot.role());
            var pick = choice != null ? candidates.stream().filter(clip -> clip.ref().equals(choice)).findFirst().orElse(null)
                    : candidates.isEmpty() || (slot.pick() == Pick.REQUIRE_CHOICE && candidates.size() != 1) ? null : candidates.getFirst();
            if (pick != null) selected.put(slot.role(), pick);
            else issues.add(choice != null ? "Chosen shot for " + slot.role() + " is no longer eligible."
                    : candidates.isEmpty() ? "No eligible bound shot for " + slot.role() + "."
                    : "Choose one of the eligible shots for " + slot.role() + ".");
            roles.add(new Role(slot.role(), candidates.stream().map(c -> new Candidate(c.trackId(), c.ref().clipId(),
                    show(c.clip().getTrimStart()), show(c.clip().getTrimEnd()))).toList(), pick == null ? null : pick.ref()));
        }
        return new Selection(List.copyOf(roles), Map.copyOf(selected), List.copyOf(issues));
    }

    private static Comparator<BoundClip> order(Pick pick) {
        var lexical = Comparator.comparing((BoundClip clip) -> clip.ref().clipId()).thenComparing(BoundClip::trackId);
        return switch (pick) {
            case EARLIEST_ON_REEL -> Comparator.comparing((BoundClip clip) -> clip.clip().getStartTime()).thenComparing(lexical);
            case LONGEST_SAVED_RANGE -> Comparator.comparing((BoundClip clip) -> savedDuration(clip.clip())).reversed().thenComparing(lexical);
            case REQUIRE_CHOICE -> Comparator.comparing(BoundClip::trackId).thenComparing(clip -> clip.ref().clipId());
        };
    }

    private static Map<String, List<BoundClip>> resolveBindings(List<Binding> bindings, Definition template, Map<ClipRef, BoundClip> clips) {
        if (bindings.size() > clips.size()) throw new IllegalArgumentException("Bindings must reference saved video clips.");
        var used = new HashSet<ClipRef>();
        var result = new HashMap<String, List<BoundClip>>();
        for (var binding : bindings) {
            if (binding == null || !template.vocabulary().contains(binding.role())) {
                throw new IllegalArgumentException("Bindings must use roles in the template vocabulary.");
            }
            var key = new ClipRef(binding.trackId(), binding.clipId());
            if (!clips.containsKey(key) || !used.add(key)) {
                throw new IllegalArgumentException("Bind each saved video clip at most once.");
            }
            var clip = clips.get(key);
            if (validRange(clip.clip())) result.computeIfAbsent(binding.role(), ignored -> new ArrayList<>()).add(clip);
        }
        return result;
    }

    static String templateDigest(Definition template) {
        if (template == null || !SCHEMA.equals(template.schema()) || !EditorialVocabulary.symbol(template.id())
                || template.version() < 1 || template.title() == null || template.title().isBlank() || template.title().length() > 120
                || template.vocabulary() == null || template.slots() == null || template.slots().isEmpty()
                || template.slots().size() > template.vocabulary().roles().size()
                || !(ASSEMBLE.equals(template.recipe()) || EXISTING.equals(template.recipe()))) {
            throw new IllegalArgumentException("Expected a versioned editorial template with a supported recipe.");
        }
        var roles = new HashSet<String>();
        boolean reel = ASSEMBLE.equals(template.recipe());
        int steps = 1;
        for (var slot : template.slots()) {
            if (slot == null || !template.vocabulary().contains(slot.role()) || !roles.add(slot.role()) || slot.pick() == null) {
                throw new IllegalArgumentException("Slots require distinct roles from the versioned vocabulary.");
            }
            if (reel && (slot.mediaRequirement() == null || slot.audio() == null || slot.length() == null
                    || slot.audio() == Audio.SOURCE_AUDIO_AT_UNITY && slot.mediaRequirement() != MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO)) {
                throw new IllegalArgumentException("Reel slots require explicit media, audio and length policies. An audio route requires embedded audio.");
            }
            if (!reel && (slot.mediaRequirement() != null || slot.audio() != null || slot.length() != null)) {
                throw new IllegalArgumentException("Existing-cut slots only select saved clips.");
            }
            steps += slot.audio() == Audio.SOURCE_AUDIO_AT_UNITY ? 2 : 1;
        }
        if (reel) {
            if (template.reel() == null || template.transitionPolicy() != null || template.cuts() != null || steps > OperationBatchRequest.MAX_STEPS) {
                throw new IllegalArgumentException("Expected bounded reel allocation policy without transition rules.");
            }
            positiveTime(template.reel().minimumFitDuration());
            if (template.reel().defaultDuration() != null) positiveTime(template.reel().defaultDuration());
        } else {
            EditorialTransitionRecipe.validate(template, roles);
        }
        try {
            return CanonicalCommandFingerprint.builder(SCHEMA).required("definition", JSON.writeValueAsString(template)).sha256Hex();
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Template cannot be canonicalized.");
        }
    }

    static MediaTime positiveTime(String text) {
        if (text == null || !text.matches("[0-9]{1,12}(/[1-9][0-9]{0,11})?")) throw new IllegalArgumentException("Use a positive exact duration.");
        var value = MediaTime.parse(text.contains("/") ? text : text + "/1");
        if (MediaTime.ZERO.equals(value)) throw new IllegalArgumentException("Use a positive exact duration.");
        return value;
    }
    private static boolean validRange(TimelineClip clip) {
        return clip.getTrimStart() != null && clip.getTrimEnd() != null && clip.getTrimEnd().compareTo(clip.getTrimStart()) > 0;
    }
    private static MediaTime savedDuration(TimelineClip clip) { return clip.getTrimEnd().subtract(clip.getTrimStart()); }
    private static String show(MediaTime time) { return time == null ? null : time.toString(); }
    private static MediaTime min(MediaTime left, MediaTime right) { return left.compareTo(right) <= 0 ? left : right; }
}
