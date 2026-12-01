package com.example.platform.operation.application;

import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineVideoSourceInspection;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Label;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.operation.batch.VersionedAggregateRef;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;

/** This bounded template reads a saved source reel and never invokes Apply or Render. */
@Service
public final class GardenExpoRoughCutPlanner {
    private static final String NAME = "garden-expo-rough-cut/rules-v1";
    private static final Pattern BRIEF = Pattern.compile(
            "做一条\\s*([0-9]{1,3}(?:/[0-9]{1,3})?)\\s*秒的《方寸花里》园博会回顾[，,]\\s*保留采访原声[。.]?");
    private static final int FPS = 24;
    private static final List<Label> ROLES = List.of(Label.CHAPTER_OPENING, Label.INTERVIEW, Label.GARDEN_WIDE);

    private final TimelineBatchTargetDomain timelines;
    private final TimelineRevisionCommands revisions;
    private final String emptyEffectDigest;
    private final TimelineShotLabels labels;
    private final TimelineVideoSourceInspection sources;

    public GardenExpoRoughCutPlanner(TimelineBatchTargetDomain timelines, TimelineRevisionCommands revisions,
                                    TimelineShotLabels labels, ObjectProvider<TimelineVideoSourceInspection> sources, EffectSemanticSnapshotAuthority effects) {
        this.timelines = timelines;
        this.revisions = revisions;
        this.emptyEffectDigest = effects.mintEmpty().contentDigest();
        this.labels = labels;
        this.sources = sources.getIfAvailable();
    }

    public record Request(String baseContentHash, String brief, Map<Label, String> choices) {}
    public record Constraints(String title, String targetDuration, int timelineFps, String interviewAudioPolicy) {}
    public record Basis(String projectId, String baseRevisionId, String baseContentHash, int savedLabelVersion) {}
    public record Candidate(String clipId, String trackId, String mediaAssetId, String artifactId, String contentDigest,
                            String mediaStreamId, String usableIn, String usableOut, String usableDuration) {}
    public record Role(Label label, List<Candidate> candidates, String selectedClipId) {}
    public record Shot(Label label, Candidate source, String sourceIn, String sourceOut, String timelineIn,
                       String timelineOut, String duration, String entry, String audio, String reason) {}
    public record Plan(String planner, Basis basis, Constraints constraints, List<Role> roles, List<Shot> shots,
                       String duration, String shortfall, List<String> unresolved, boolean stageable,
                       List<String> replaceClipIds, List<String> exclusions) {}

    public record PreflightRequest(String baseContentHash, String trackId, String clipId, Label role,
                                   String sourceIn, String sourceOut) {}
    public record Range(String sourceIn, String sourceOut) {
        static Range of(MediaTime in, MediaTime out) { return new Range(in.toString(), out.toString()); }
    }
    public record SourceIssue(String streamKind, String reason, Range missing) {}
    public record Preflight(String projectId, String baseRevisionId, String baseContentHash, String trackId, String clipId,
                            Label role, Range savedRange, Range requestedRange, String videoStreamId, String audioStreamId,
                            boolean eligible, SourceIssue issue, List<Range> usableIntervals) {}

    record Source(Label label, Candidate candidate, MediaTime sourceIn, MediaTime duration) {}

    public Plan plan(String tenant, String project, String revision, Request request) {
        if (request == null) throw new IllegalArgumentException("A rough-cut request is required");
        var timeline = resolve(tenant, project, revision, request.baseContentHash());
        var saved = labels.load(tenant, project, revision, request.baseContentHash(), null)
                .orElseThrow(() -> new IllegalArgumentException("Pinned shot labels unavailable"));
        var basis = new Basis(project, revision, request.baseContentHash(), saved.version());
        var choices = request.choices() == null ? Map.<Label, String>of() : request.choices();
        if (choices.entrySet().stream().anyMatch(entry -> !ROLES.contains(entry.getKey())
                || entry.getValue() == null || entry.getValue().isBlank() || entry.getValue().length() > 256)) {
            throw new IllegalArgumentException("Choose only an eligible clip for a supported shot role");
        }
        long frames = parseBrief(request.brief());
        if (frames == 0) {
            return empty(basis, null, 0, "Unsupported brief. Use 做一条 X 秒的《方寸花里》园博会回顾，保留采访原声, "
                    + "with 1–120 seconds on the 24 fps clock. Other constraints are not interpreted by this template.");
        }
        var constraints = new Constraints("方寸花里", at(frames), FPS, "PRESERVE_CONTIGUOUS_SOURCE_AUDIO");
        if (saved.version() == 0) {
            return empty(basis, constraints, frames, "Save the opening, interview and garden-wide shot labels first.");
        }
        var occupied = timeline.getTracks().stream().filter(track -> !track.clips().isEmpty()).toList();
        var base = revisions.findById(tenant, revision);
        if (occupied.size() != 1 || occupied.getFirst().type() != TrackType.VIDEO || !isSourceReel(timeline)
                || !emptyEffectDigest.equals(base.semanticContext().effectReference().contentDigest())) {
            return empty(basis, constraints, frames, "This planner assembles a single video source reel. "
                    + "Existing audio lanes or routes, transitions, subtitles, relationships, effects and automation are not replaced.");
        }
        TimelineTrack track = occupied.getFirst();
        if (track.clips().size() > 195) {
            return empty(basis, constraints, frames, "Source reel is too large for one atomic edit. Use a smaller reel.");
        }
        var eligible = new ArrayList<Source>();
        var exclusions = new ArrayList<String>();
        for (var clip : track.clips()) {
            var label = saved.document().shots().stream().filter(shot ->
                    track.trackId().equals(shot.trackId()) && clip.getClipId().value().equals(shot.clipId()))
                    .map(TimelineShotLabels.Shot::label).findFirst().orElse(null);
            if (label == null || !ROLES.contains(label)) continue;
            var source = qualify(tenant, project, track, clip, label, exclusions);
            if (source != null) eligible.add(source);
        }
        return assemble(basis, constraints, frames, eligible, choices,
                track.clips().stream().map(clip -> clip.getClipId().value()).toList(), exclusions);
    }

    private static boolean isSourceReel(TimelineDocument document) {
        return AudioMix.EMPTY.equals(document.getAudioMix()) && document.getTransitions().isEmpty()
                && document.getTextElements().isEmpty() && document.getSemanticRelationships().isEmpty()
                && document.getAutomations().isEmpty()
                && document.getTracks().stream().flatMap(track -> track.clips().stream())
                        .allMatch(clip -> clip.getEffects().isEmpty() && VideoTransform.IDENTITY.equals(clip.getTransform()));
    }

    public Preflight preflight(String tenant, String project, String revision, PreflightRequest request) {
        if (request == null || request.role() == null || !ROLES.contains(request.role())) {
            throw new IllegalArgumentException("A supported rough-cut role is required.");
        }
        var timeline = resolve(tenant, project, revision, request.baseContentHash());
        var track = timeline.getTracks().stream().filter(t -> t.trackId().equals(request.trackId()) && t.type() == TrackType.VIDEO)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Video track is not in the pinned revision."));
        var clip = track.clips().stream().filter(c -> c.getClipId().value().equals(request.clipId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Video clip is not on the selected track."));
        var in = parseSourceTime(request.sourceIn());
        var out = parseSourceTime(request.sourceOut());
        if (out.compareTo(in) <= 0) throw new IllegalArgumentException("Source out must be after source in.");
        var use = assess(tenant, project, clip, request.role(), in, out);
        var issue = use.issue() == null ? null : new SourceIssue(use.issue().streamKind(), use.issue().reason(),
                use.issue().missing() == null ? null : Range.of(use.issue().missing().in(), use.issue().missing().out()));
        var saved = clip.getTrimStart() == null || clip.getTrimEnd() == null ? null : Range.of(clip.getTrimStart(), clip.getTrimEnd());
        return new Preflight(project, revision, request.baseContentHash(), track.trackId(), clip.getClipId().value(), request.role(),
                saved, Range.of(in, out), use.videoStreamId(), use.audioStreamId(), issue == null, issue,
                use.usable().stream().map(window -> Range.of(window.in(), window.out())).toList());
    }

    private TimelineDocument resolve(String tenant, String project, String revision, String hash) {
        if (hash == null || !hash.matches(TimelineBatchCommand.TIMELINE_DIGEST)) {
            throw new IllegalArgumentException("An exact saved revision content hash is required");
        }
        return timelines.resolveBase(new VersionedAggregateRef("TIMELINE", tenant, project, project, "main"), revision, hash);
    }

    private static MediaTime parseSourceTime(String value) {
        if (value == null || !value.matches("[0-9]{1,19}(/[1-9][0-9]{0,18})?")) {
            throw new IllegalArgumentException("Use a nonnegative exact source time, for example 6 or 4504/375.");
        }
        return MediaTime.parse(value.contains("/") ? value : value + "/1");
    }

    private TimelineVideoSourceInspection.VideoUse assess(String tenant, String project, TimelineClip clip, Label label,
                                                      MediaTime in, MediaTime out) {
        if (!"MEDIA_STREAM".equals(clip.getSourceKind()) || !ConstantRateTemporalMapping.identity().equals(clip.getTemporalMapping())
                || clip.getTrimStart() == null || clip.getTrimEnd() == null || clip.getMediaAssetId() == null
                || clip.getMediaStreamId() == null || clip.getArtifactId() == null || clip.getContentDigest() == null
                || !clip.getTrimEnd().subtract(clip.getTrimStart()).equals(clip.getEndTime().subtract(clip.getStartTime()))) {
            return new TimelineVideoSourceInspection.VideoUse(clip.getMediaStreamId(), null, List.of(),
                    new TimelineVideoSourceInspection.SourceIssue("SOURCE", "The rough cut requires a pinned video source at 1× forward speed.", null));
        }
        var binding = new MediaStreamSourceBinding(MediaAssetId.of(clip.getMediaAssetId()),
                MediaStreamId.of(clip.getMediaStreamId()), new ArtifactId(clip.getArtifactId()),
                ContentDigest.sha256(clip.getContentDigest()), new MediaClip.TimeRange(in, out));
        return sources == null ? new TimelineVideoSourceInspection.VideoUse(clip.getMediaStreamId(), null, List.of(),
                new TimelineVideoSourceInspection.SourceIssue("SOURCE", "Source eligibility inspection is unavailable.", null))
                : sources.inspectVideoUse(binding, tenant, project, label == Label.INTERVIEW);
    }

    private Source qualify(String tenant, String project, TimelineTrack track, TimelineClip clip, Label label, List<String> exclusions) {
        var in = clip.getTrimStart();
        var out = clip.getTrimEnd();
        if (in == null || out == null || out.compareTo(in) <= 0) return null;
        var use = assess(tenant, project, clip, label, in, out);
        if (use.issue() != null) {
            exclusions.add(track.trackId() + " / " + clip.getClipId().value() + " · " + use.issue().reason());
            return null;
        }
        var used = out.subtract(in);
        return new Source(label, new Candidate(clip.getClipId().value(), track.trackId(), clip.getMediaAssetId(),
                clip.getArtifactId(), clip.getContentDigest(), clip.getMediaStreamId(), in.toString(), out.toString(), used.toString()),
                in, used);
    }

    static Plan assemble(Basis basis, Constraints constraints, long target, List<Source> eligible,
                         Map<Label, String> choices, List<String> replace, List<String> exclusions) {
        var selected = new EnumMap<Label, Source>(Label.class);
        var roles = new ArrayList<Role>();
        var issues = new ArrayList<String>();
        for (Label role : ROLES) {
            var options = eligible.stream().filter(s -> s.label() == role)
                    .sorted(Comparator.comparing(Source::duration).reversed().thenComparing(s -> s.candidate().clipId()))
                    .toList();
            String choice = choices.get(role);
            Source pick = choice == null ? options.stream().findFirst().orElse(null)
                    : options.stream().filter(s -> choice.equals(s.candidate().clipId())).findFirst().orElse(null);
            if (pick == null) {
                issues.add(choice != null ? "Chosen " + role + " shot is no longer eligible."
                        : "No eligible " + role + " shot."
                          + (role == Label.INTERVIEW ? " Its picture and one embedded audio stream must cover the whole used range." : ""));
            } else {
                selected.put(role, pick);
            }
            roles.add(new Role(role, options.stream().map(Source::candidate).toList(),
                    pick == null ? null : pick.candidate().clipId()));
        }
        Source interview = selected.get(Label.INTERVIEW);
        int visuals = selected.size() - (interview == null ? 0 : 1);
        var targetTime = MediaTime.ofTicks(target, FPS);
        if (interview != null && targetTime.compareTo(interview.duration().add(MediaTime.ofTicks(visuals, FPS))) < 0) {
            issues.add("Target cannot keep this whole interview and at least one frame for each selected visual role.");
            return new Plan(NAME, basis, constraints, List.copyOf(roles), List.of(), at(0), at(0),
                    List.copyOf(issues), false, List.of(), List.copyOf(exclusions));
        }
        var available = selected.values().stream().map(source -> min(targetTime, source.duration()))
                .reduce(MediaTime.ZERO, MediaTime::add);
        var length = min(targetTime, available);
        var cursor = MediaTime.ZERO;
        var shots = new ArrayList<Shot>();
        for (Label role : ROLES) {
            Source pick = selected.get(role);
            if (pick == null) continue;
            var laterReserved = role == Label.CHAPTER_OPENING
                    ? (interview == null ? MediaTime.ZERO : interview.duration()).add(
                            selected.containsKey(Label.GARDEN_WIDE) ? MediaTime.ofTicks(1, FPS) : MediaTime.ZERO)
                    : MediaTime.ZERO;
            boolean keep = role == Label.INTERVIEW;
            var leftover = length.subtract(cursor);
            var used = keep ? pick.duration()
                    : leftover.compareTo(laterReserved) <= 0 ? MediaTime.ZERO : min(pick.duration(), leftover.subtract(laterReserved));
            if (used.equals(MediaTime.ZERO)) continue;
            var reason = keep ? "Keep the full saved interview range at 1× with its synchronized source audio."
                    : used.equals(pick.duration()) ? "Use the saved " + role + " range at 1×."
                    : "Trim the tail of the saved " + role + " range to fit the brief.";
            shots.add(new Shot(role, pick.candidate(), pick.sourceIn().toString(), pick.sourceIn().add(used).toString(),
                    cursor.toString(), cursor.add(used).toString(), used.toString(), cursor.equals(MediaTime.ZERO) ? "START" : "HARD_CUT",
                    keep ? "SOURCE_AUDIO_AT_UNITY" : "NO_SOURCE_AUDIO_ROUTE", reason));
            cursor = cursor.add(used);
        }
        var shortfall = targetTime.subtract(cursor);
        if (!shortfall.equals(MediaTime.ZERO)) issues.add("Selected material falls short by " + shortfall + " s. Choose another shot or revise the brief.");
        boolean canStage = issues.isEmpty();
        return new Plan(NAME, basis, constraints, List.copyOf(roles), List.copyOf(shots), cursor.toString(), shortfall.toString(),
                List.copyOf(issues), canStage, canStage ? List.copyOf(replace) : List.of(), List.copyOf(exclusions));
    }

    private static Plan empty(Basis basis, Constraints constraints, long target, String reason) {
        return new Plan(NAME, basis, constraints, List.of(), List.of(), at(0), at(target), List.of(reason), false, List.of(), List.of());
    }

    static long parseBrief(String value) {
        if (value == null || value.length() > 180) return 0;
        var match = BRIEF.matcher(value.strip());
        if (!match.matches()) return 0;
        String[] rational = match.group(1).split("/");
        long numerator = Long.parseLong(rational[0]), denominator = rational.length == 1 ? 1 : Long.parseLong(rational[1]);
        if (denominator < 1 || numerator < denominator || numerator > 120 * denominator || (FPS * numerator) % denominator != 0) return 0;
        return FPS * numerator / denominator;
    }

    private static MediaTime min(MediaTime left, MediaTime right) {
        return left.compareTo(right) <= 0 ? left : right;
    }

    private static String at(long frames) {
        return MediaTime.ofRational(frames, FPS).toString();
    }
}
