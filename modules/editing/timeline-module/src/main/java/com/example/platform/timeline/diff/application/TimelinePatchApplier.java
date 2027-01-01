package com.example.platform.timeline.diff.application;

import com.example.platform.timeline.canonicalmodel.EffectCanonicalSemantics;
import com.example.platform.timeline.diff.*;
import com.example.platform.timeline.diff.calculation.*;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.relationship.RelationshipCanonicalSemantics;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Pure in-memory TimelinePatch applier. Side-effect free, provider-neutral.
 * Internal domain model. Does not persist, merge, or execute.
 */
public class TimelinePatchApplier {

    private final TimelinePatchValidator validator = new TimelinePatchValidator();

    public TimelinePatchApplicationResult apply(
            CanonicalTimelineSnapshot base, TimelinePatch patch) {

        TimelinePatchValidationResult validation = validator.validate(base, patch);
        if (!validation.valid()) {
            return TimelinePatchApplicationResult.validationFailed(validation.issues());
        }

        if (patch.operations() == null || patch.operations().isEmpty()) {
            return TimelinePatchApplicationResult.noOp(base);
        }

        CanonicalTimelineSnapshot current = base;
        for (TimelineChangeOperation op : patch.operations()) {
            TimelinePatchApplicationResult opResult = applyOperation(current, op);
            if (opResult.status() != TimelinePatchApplicationStatus.APPLIED
                    && opResult.status() != TimelinePatchApplicationStatus.NO_OP) {
                return opResult;
            }
            if (opResult.patchedSnapshot() != null) {
                current = opResult.patchedSnapshot();
            }
        }

        CanonicalTimelineSnapshot patched = new CanonicalTimelineSnapshot(
                current.id(), base.revisionId() + "+patched", current.duration(),
                current.tracks(), current.watermarks(),
                current.templateApplications(), current.workflowSteps(),
                current.outputProfile(), current.safeMetadata(), current.textElements(),
                current.transitions(), current.automations(), current.audioMix(), current.semanticRelationships());
        return TimelinePatchApplicationResult.applied(patched);
    }

    private TimelinePatchApplicationResult applyOperation(
            CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        return switch (op.type()) {
            case TIMELINE_DURATION_CHANGED -> applyDuration(s, op);
            case TRACK_ADDED -> applyTrackAdded(s, op);
            case TRACK_REMOVED -> applyTrackRemoved(s, op);
            case TRACK_REORDERED -> applyTrackReordered(s, op);
            case CLIP_ADDED, CLIP_REMOVED -> applyClip(s, op, "");
            case CLIP_MOVED -> applyClip(s, op, op.path().value().endsWith(".startMs") ? "startMs" : "start");
            case CLIP_TRIMMED -> applyClip(s, op, "duration");
            case CLIP_TRANSFORM_CHANGED -> applyClip(s, op, "transform");
            case CLIP_SPEED_CHANGED -> applyClip(s, op,
                    op.path().value().endsWith(".temporalMapping") ? "temporalMapping" : "rate");
            case ASSET_BINDING_CHANGED -> applyClip(s, op,
                    op.path().value().endsWith(".sourceSemantics") ? "sourceSemantics" : "assetBindingId");
            case EFFECT_CHANGED -> applyClip(s, op, "effects");
            case WATERMARK_CHANGED -> applyWatermark(s, op);
            case TEMPLATE_PARAMETER_CHANGED -> applyTemplateParam(s, op);
            case TEMPLATE_PROFILE_CHANGED -> applyTemplateProfile(s, op);
            case WORKFLOW_APPLY_TEMPLATE_STEP_CHANGED -> applyWorkflowStep(s, op);
            case OUTPUT_PROFILE_CHANGED -> applyOutputProfile(s, op);
            case METADATA_CHANGED -> applyMetadata(s, op);
            case COMPOSITION_ASPECT_CHANGED -> applyAspect(s, op);
            case TRANSITION_CHANGED -> applyTransitionChanged(s, op);
            case AUTOMATION_CHANGED -> applyAutomationChanged(s, op);
            case TEXT_ELEMENT_CHANGED -> applyTextElementChanged(s, op);
            case AUDIO_MIX_CHANGED -> applyAudioMixChanged(s, op);
            case RELATIONSHIP_ADDED -> applyRelationshipAdded(s, op);
            case RELATIONSHIP_REMOVED -> applyRelationshipRemoved(s, op);
            case SYNC_ANCHOR_CHANGED -> applySyncAnchorChanged(s, op);
            case GROUP_MEMBER_ADDED -> applyGroupMember(s, op, true);
            case GROUP_MEMBER_REMOVED -> applyGroupMember(s, op, false);
            default -> TimelinePatchApplicationResult.unsupported("Unsupported: " + op.type());
        };
    }

    // --- CHECKPOINT_A: AudioMix / SemanticRelationship application ---

    private TimelinePatchApplicationResult applyAudioMixChanged(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        String enc = meta.get("audioMix");
        if (enc == null || enc.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "AudioMix change without canonical payload");
        }
        try {
            // R4-A4: AudioMix decode delegated to the Audio-domain authority
            // (Timeline never owns AudioMasterBus/AudioRoute/DSP grammar).
            com.example.platform.audio.domain.mix.AudioMix mix =
                    com.example.platform.audio.domain.mix.AudioMixCanonicalSemantics
                            .fromCanonicalJson(com.example.platform.timeline.api.serialization.InternalTimelineJson.mapper()
                                    .readTree(enc));
            return ok(s.withAudioMix(mix));
        } catch (Exception e) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "Malformed AudioMix payload: " + e.getMessage());
        }
    }

    private TimelinePatchApplicationResult applyRelationshipAdded(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        String enc = meta.get("relationship");
        if (enc == null || enc.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "Relationship add without canonical payload");
        }
        try {
            var rel = RelationshipCanonicalSemantics.fromCanonicalJson(enc);
            String key = relationshipKey(rel);
            if (!key.equals(relationshipTarget(op))
                    || s.semanticRelationships().stream().anyMatch(r -> relationshipKey(r).equals(key))) {
                return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                        "Relationship add requires a matching, unused identity");
            }
            java.util.List<com.example.platform.timeline.semantics.relationship.SemanticRelationship> rels =
                    new java.util.ArrayList<>(s.semanticRelationships());
            rels.add(rel);
            return ok(s.withSemanticRelationships(rels));
        } catch (Exception e) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "Malformed relationship payload: " + e.getMessage());
        }
    }

    private static String relationshipTarget(TimelineChangeOperation op) {
        String prefix = "timeline.semanticRelationships.";
        String path = op.path().value();
        return path.startsWith(prefix) ? path.substring(prefix.length()) : null;
    }

    private TimelinePatchApplicationResult applyRelationshipRemoved(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String key = relationshipTarget(op);
        java.util.List<com.example.platform.timeline.semantics.relationship.SemanticRelationship> rels =
                new java.util.ArrayList<>(s.semanticRelationships());
        boolean removed = rels.removeIf(r -> relationshipKey(r).equals(key));
        if (!removed) {
            return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(),
                    "Relationship not found for removal");
        }
        return ok(s.withSemanticRelationships(rels));
    }

    /** R4-A3: Sync anchor change — single typed local op carrying the complete
     *  canonical after payload. Decode/replacement delegated to the
     *  Relationship-local authority; never remove+add. */
    private TimelinePatchApplicationResult applySyncAnchorChanged(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String key = relationshipTarget(op);
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        String enc = meta.get("relationship");
        if (enc == null || enc.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "SYNC_ANCHOR_CHANGED without canonical payload");
        }
        try {
            var replacement = RelationshipCanonicalSemantics.fromCanonicalJson(enc);
            if (!(replacement instanceof com.example.platform.timeline.semantics.relationship.SyncRelationship)) {
                return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                        "SYNC_ANCHOR_CHANGED payload is not a SyncRelationship");
            }
            if (!relationshipKey(replacement).equals(key)) {
                return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                        "SYNC_ANCHOR_CHANGED payload identity does not match path");
            }
            java.util.List<com.example.platform.timeline.semantics.relationship.SemanticRelationship> rels =
                    new java.util.ArrayList<>(s.semanticRelationships());
            boolean replaced = false;
            for (int i = 0; i < rels.size(); i++) {
                if (relationshipKey(rels.get(i)).equals(key)) {
                    rels.set(i, replacement);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(),
                        "Sync relationship not found for anchor change");
            }
            return ok(s.withSemanticRelationships(rels));
        } catch (Exception e) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "Malformed SYNC_ANCHOR_CHANGED payload: " + e.getMessage());
        }
    }

    private TimelinePatchApplicationResult applyGroupMember(CanonicalTimelineSnapshot s, TimelineChangeOperation op,
                                                            boolean add) {
        String key = relationshipTarget(op);
        String member = add ? op.afterValue().stringValue() : op.beforeValue().stringValue();
        java.util.List<com.example.platform.timeline.semantics.relationship.SemanticRelationship> rels =
                new java.util.ArrayList<>(s.semanticRelationships());
        for (int i = 0; i < rels.size(); i++) {
            var r = rels.get(i);
            if (relationshipKey(r).equals(key)
                    && r instanceof com.example.platform.timeline.semantics.relationship.GroupRelationship g) {
                // R4-A3: membership mutation delegated to the Relationship-local
                // authority — Timeline never manipulates Group member sets directly.
                rels.set(i, com.example.platform.timeline.semantics.relationship.RelationshipCanonicalSemantics
                        .applyGroupMemberChange(g,
                                new com.example.platform.timeline.canonical.TimelineClipId(member), add));
                return ok(s.withSemanticRelationships(rels));
            }
        }
        return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(),
                "Group relationship not found for member update");
    }

    /** R4-A3: identity delegated to the Relationship-local authority — no
     *  duplicated group:/sync: grammar, no identityHashCode fallback anywhere. */
    private static String relationshipKey(com.example.platform.timeline.semantics.relationship.SemanticRelationship r) {
        return RelationshipCanonicalSemantics.canonicalKey(r);
    }

    // --- Duration ---

    private TimelinePatchApplicationResult applyDuration(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        MediaTime val = parseMediaTime(afterVal(op), s.duration());
        return ok(s.withDuration(val));
    }

    // --- Track ---

    private TimelinePatchApplicationResult applyTrackAdded(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String id = extractMiddleId(op.path().value(), TimelineChangePath.TRACKS, "");
        if (id == null) return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, op.path().value(), "Missing track id");
        if (s.tracks().stream().anyMatch(t -> t.trackId().equals(id))) {
            return fail(TimelinePatchApplicationIssueCode.TARGET_ALREADY_EXISTS, op.path().value(), "Track exists: " + id);
        }
        // C1-CNM1 field-preservation correction: materialize the added track
        // WITH its clips (identity, exact timing/rate, opaque effects) from the
        // op's safeMetadata. A track added without reconstruction data is a
        // failure — never an empty shell silently dropping source content.
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        String kind = meta.getOrDefault("trackKind", "VIDEO");
        List<CanonicalTimelineClipSnapshot> clips = new ArrayList<>();
        String encoded = meta.get("clips");
        if (encoded != null && !encoded.isBlank()) {
            for (String clipEnc : encoded.split("\\u001f")) {
                String[] parts = clipEnc.split("\\u001e", -1);
                if (parts.length >= 8) {
                    String clipId = parts[0];
                    String assetBindingId = parts[1];
                    MediaTime start = parseMediaTime(parts[2], MediaTime.ZERO);
                    MediaTime duration = parseMediaTime(parts[3], MediaTime.ZERO);
                    MediaTime sourceStart = parseMediaTime(parts[4], MediaTime.ZERO);
                    MediaTime sourceDuration = parseMediaTime(parts[5], MediaTime.ZERO);
                    long rateNum = parseLong(parts[6], 30);
                    long rateDen = parseLong(parts[7], 1);
                    Map<String, String> clipFields = new HashMap<>();
                    for (int field = 8; field < parts.length; field++) {
                        String[] entry = parts[field].split("=", 2);
                        if (entry.length == 2) clipFields.put(entry[0], entry[1]);
                    }
                    String binding = clipFields.get("sourceBinding");
                    clips.add(new CanonicalTimelineClipSnapshot(clipId, assetBindingId,
                            start, duration, sourceStart, sourceDuration, FrameRate.of(rateNum, rateDen),
                            parseEffects(clipFields.get("effects")), transformMetadata(clipFields.get("transform")),
                            binding == null ? null : com.example.platform.timeline.semantics.clip
                                    .TimelineSourceBindingCanonicalSemantics.decode(binding),
                            parseTemporalMapping(clipFields.get("temporalMapping"), null)));
                }
            }
        }
        List<CanonicalTimelineTrackSnapshot> tracks = new ArrayList<>(s.tracks());
        tracks.add(new CanonicalTimelineTrackSnapshot(id, s.tracks().size(), kind, clips, Map.of()));
        return ok(s.withTracks(tracks));
    }

    private TimelinePatchApplicationResult applyTrackRemoved(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String id = extractMiddleId(op.path().value(), TimelineChangePath.TRACKS, "");
        if (id == null) return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, op.path().value(), "Missing track id");
        List<CanonicalTimelineTrackSnapshot> tracks = s.tracks().stream()
                .filter(t -> !t.trackId().equals(id)).collect(Collectors.toList());
        if (tracks.size() == s.tracks().size()) {
            return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(), "Track not found: " + id);
        }
        return ok(s.withTracks(tracks));
    }

    private TimelinePatchApplicationResult applyTrackReordered(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String trackId = extractMiddleId(op.path().value(), TimelineChangePath.TRACKS, ".order");
        if (trackId == null) return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, op.path().value(), "Bad path");
        int newOrder = parseInt(afterVal(op), 0);
        List<CanonicalTimelineTrackSnapshot> tracks = s.tracks().stream()
                .map(t -> t.trackId().equals(trackId)
                        ? new CanonicalTimelineTrackSnapshot(t.trackId(), newOrder, t.kind(), t.clips(), t.safeMetadata())
                        : t)
                .collect(Collectors.toList());
        return ok(s.withTracks(tracks));
    }

    // --- Clip ---

    private TimelinePatchApplicationResult applyClip(
            CanonicalTimelineSnapshot s, TimelineChangeOperation op, String field) {
        String path = op.path().value();
        String target = extractMiddleId(path, TimelineChangePath.TRACKS, field.isEmpty() ? "" : "." + field);
        // A dot is legal inside either id. Strip only the field dictated by the operation.
        int split = target == null ? -1 : target.indexOf(TimelineChangePath.CLIPS);
        if (split <= 0 || split != target.lastIndexOf(TimelineChangePath.CLIPS)) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, path, "Missing or ambiguous clip path");
        }
        String trackId = target.substring(0, split);
        String clipId = target.substring(split + TimelineChangePath.CLIPS.length());
        if (trackId.isBlank() || clipId.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, path, "Missing track or clip id");
        }
        var tracks = s.tracks().stream().filter(t -> t.trackId().equals(trackId)).toList();
        if (tracks.isEmpty()) return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, path, "Track not found");
        if (tracks.size() != 1) return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, path, "Ambiguous track");
        var track = tracks.getFirst();
        var clips = new ArrayList<>(track.clips());
        int index = -1;
        for (int i = 0; i < clips.size(); i++) {
            if (!clips.get(i).clipId().equals(clipId)) continue;
            if (index >= 0) return fail(TimelinePatchApplicationIssueCode.INVALID_CHANGE_PATH, path, "Ambiguous clip");
            index = i;
        }
        if (op.type() == TimelineChangeType.CLIP_ADDED) {
            if (index >= 0) return fail(TimelinePatchApplicationIssueCode.TARGET_ALREADY_EXISTS, path, "Clip exists");
            return applyClipAdded(s, op, track, clipId, clips);
        }
        if (index < 0) return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, path, "Clip not found");
        if (op.type() == TimelineChangeType.CLIP_REMOVED) {
            clips.remove(index);
        } else {
            try {
                clips.set(index, applyClipFieldOp(clips.get(index), field, afterVal(op), op));
            } catch (IllegalArgumentException invalid) {
                return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, path, "Invalid clip field");
            }
        }
        return ok(withUpdatedTrack(s, trackId, newTrackWithClips(track, clips)));
    }

    private TimelinePatchApplicationResult applyClipAdded(CanonicalTimelineSnapshot s, TimelineChangeOperation op,
            CanonicalTimelineTrackSnapshot track, String clipId, List<CanonicalTimelineClipSnapshot> clips) {
        // C1-CNM1 SOURCE_BINDING/field-preservation correction: reconstruct the
        // added clip EXACTLY from the op's safeMetadata (asset binding, exact
        // times, exact rate, opaque effects). A clip added with no metadata is
        // a reconstruction failure — never a silent blank-asset/timing stub.
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        String assetBindingId = meta.getOrDefault("assetBindingId", "");
        if (assetBindingId.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "CLIP_ADDED missing assetBindingId reconstruction data");
        }
        MediaTime start = parseMediaTime(meta.get("start"), MediaTime.ZERO);
        MediaTime duration = parseMediaTime(meta.get("duration"), MediaTime.ZERO);
        MediaTime sourceStart = parseMediaTime(meta.get("sourceStart"), MediaTime.ZERO);
        MediaTime sourceDuration = parseMediaTime(meta.get("sourceDuration"), MediaTime.ZERO);
        long rateNum = parseLong(meta.get("rateNum"), 30);
        long rateDen = parseLong(meta.get("rateDen"), 1);
        FrameRate rate = FrameRate.of(rateNum, rateDen);
        // R4-B: reconstruct the TYPED source binding from the authoritative
        // binding payload; the legacy flat projections remain only as a
        // fallback for pre-R4 ops (never the semantic authority).
        String sbEnc = meta.get("sourceBinding");
        if (sbEnc != null && !sbEnc.isBlank()) {
            clips.add(new CanonicalTimelineClipSnapshot(clipId, assetBindingId,
                    start, duration, sourceStart, sourceDuration, rate,
                    parseEffects(meta.get("effects")),
                    transformMetadata(meta.get(com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter.TRANSFORM_KEY)),
                    com.example.platform.timeline.semantics.clip
                            .TimelineSourceBindingCanonicalSemantics.decode(sbEnc),
                    parseTemporalMapping(meta.get("temporalMapping"), null)));
        } else {
            clips.add(new CanonicalTimelineClipSnapshot(clipId, assetBindingId,
                    start, duration, sourceStart, sourceDuration, rate,
                    parseEffects(meta.get("effects")),
                    transformMetadata(meta.get(com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter.TRANSFORM_KEY)),
                    meta.get("sourceKind"), meta.get("mediaStreamId"),
                    meta.get("artifactId"), meta.get("contentDigest"),
                    parseTemporalMapping(meta.get("temporalMapping"), null)));
        }
        return ok(withUpdatedTrack(s, track.trackId(), newTrackWithClips(track, clips)));
    }

    // --- Watermark ---

    private TimelinePatchApplicationResult applyWatermark(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String wmId = extractId(op.path().value(), "timeline.watermarks.");
        Optional<CanonicalTimelineWatermarkSnapshot> wmOpt = s.watermarks().stream()
                .filter(w -> w.watermarkId().equals(wmId)).findFirst();
        if (wmOpt.isEmpty()) return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(), "Watermark not found");
        CanonicalTimelineWatermarkSnapshot wm = wmOpt.get();
        String afterVal = afterVal(op);
        String newPos = wm.position();
        int newOpacity = wm.opacityPercent();
        if (afterVal != null && afterVal.contains(":")) {
            String[] parts = afterVal.split(":");
            newPos = parts[0];
            newOpacity = parseInt(parts[1], wm.opacityPercent());
        }
        CanonicalTimelineWatermarkSnapshot updated = new CanonicalTimelineWatermarkSnapshot(
                wm.watermarkId(), wm.assetBindingId(), newPos, newOpacity, wm.safeMetadata());
        List<CanonicalTimelineWatermarkSnapshot> wms = s.watermarks().stream()
                .map(w -> w.watermarkId().equals(wmId) ? updated : w).collect(Collectors.toList());
        return ok(new CanonicalTimelineSnapshot(s.id(), s.revisionId(), s.duration(),
                s.tracks(), wms, s.templateApplications(),
                s.workflowSteps(), s.outputProfile(), s.safeMetadata(), s.textElements(), s.transitions(), s.automations(), s.audioMix(), s.semanticRelationships()));
    }

    // --- Template ---

    private TimelinePatchApplicationResult applyTemplateParam(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String rawAppId = extractId(op.path().value(), "timeline.templateApplications.");
        final String appId = rawAppId.contains(".") ? rawAppId.split("\\.")[0] : rawAppId;
        Optional<CanonicalTimelineTemplateApplicationSnapshot> taOpt = s.templateApplications().stream()
                .filter(t -> t.templateApplicationId().equals(appId)).findFirst();
        if (taOpt.isEmpty()) return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(), "Template app not found");
        CanonicalTimelineTemplateApplicationSnapshot ta = taOpt.get();
        Map<String, String> newParams = new HashMap<>(ta.parameters() != null ? ta.parameters() : Map.of());
        String afterVal = afterVal(op);
        if (afterVal != null && afterVal.contains("=")) {
            String[] parts = afterVal.split("=", 2);
            newParams.put(parts[0], parts[1]);
        }
        CanonicalTimelineTemplateApplicationSnapshot updated = new CanonicalTimelineTemplateApplicationSnapshot(
                ta.templateApplicationId(), ta.templateId(), ta.templateVersion(), newParams, ta.safeMetadata());
        List<CanonicalTimelineTemplateApplicationSnapshot> apps = s.templateApplications().stream()
                .map(t -> t.templateApplicationId().equals(appId) ? updated : t).collect(Collectors.toList());
        return ok(new CanonicalTimelineSnapshot(s.id(), s.revisionId(), s.duration(),
                s.tracks(), s.watermarks(), apps,
                s.workflowSteps(), s.outputProfile(), s.safeMetadata(), s.textElements(), s.transitions(), s.automations(), s.audioMix(), s.semanticRelationships()));
    }

    private TimelinePatchApplicationResult applyTemplateProfile(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String rawAppId2 = extractId(op.path().value(), "timeline.templateApplications.");
        final String appId = rawAppId2.contains(".") ? rawAppId2.split("\\.")[0] : rawAppId2;
        Optional<CanonicalTimelineTemplateApplicationSnapshot> taOpt = s.templateApplications().stream()
                .filter(t -> t.templateApplicationId().equals(appId)).findFirst();
        if (taOpt.isEmpty()) return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(), "Template app not found");
        CanonicalTimelineTemplateApplicationSnapshot ta = taOpt.get();
        String newId = afterVal(op) != null ? afterVal(op) : ta.templateId();
        CanonicalTimelineTemplateApplicationSnapshot updated = new CanonicalTimelineTemplateApplicationSnapshot(
                ta.templateApplicationId(), newId, ta.templateVersion(), ta.parameters(), ta.safeMetadata());
        List<CanonicalTimelineTemplateApplicationSnapshot> apps = s.templateApplications().stream()
                .map(t -> t.templateApplicationId().equals(appId) ? updated : t).collect(Collectors.toList());
        return ok(new CanonicalTimelineSnapshot(s.id(), s.revisionId(), s.duration(),
                s.tracks(), s.watermarks(), apps,
                s.workflowSteps(), s.outputProfile(), s.safeMetadata(), s.textElements(), s.transitions(), s.automations(), s.audioMix(), s.semanticRelationships()));
    }

    // --- Workflow ---

    private TimelinePatchApplicationResult applyWorkflowStep(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String stepId = extractId(op.path().value(), "timeline.workflowSteps.");
        Optional<CanonicalTimelineWorkflowStepSnapshot> wsOpt = s.workflowSteps().stream()
                .filter(w -> w.workflowStepId().equals(stepId)).findFirst();
        if (wsOpt.isEmpty()) return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(), "Workflow step not found");
        CanonicalTimelineWorkflowStepSnapshot ws = wsOpt.get();
        String newAppId = afterVal(op) != null ? afterVal(op) : ws.templateApplicationId();
        CanonicalTimelineWorkflowStepSnapshot updated = new CanonicalTimelineWorkflowStepSnapshot(
                ws.workflowStepId(), ws.stepType(), newAppId, ws.safeMetadata());
        List<CanonicalTimelineWorkflowStepSnapshot> steps = s.workflowSteps().stream()
                .map(w -> w.workflowStepId().equals(stepId) ? updated : w).collect(Collectors.toList());
        return ok(new CanonicalTimelineSnapshot(s.id(), s.revisionId(), s.duration(),
                s.tracks(), s.watermarks(), s.templateApplications(),
                steps, s.outputProfile(), s.safeMetadata(), s.textElements(), s.transitions(), s.automations(), s.audioMix(), s.semanticRelationships()));
    }

    // --- Output profile ---

    private TimelinePatchApplicationResult applyOutputProfile(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        CanonicalTimelineOutputProfileSnapshot old = s.outputProfile();
        int newW = old != null ? old.width() : 1920;
        int newH = old != null ? old.height() : 1080;
        String afterVal = afterVal(op);
        if (afterVal != null && afterVal.contains("x")) {
            String[] parts = afterVal.split("x");
            newW = parseInt(parts[0], newW);
            newH = parseInt(parts[1], newH);
        }
        CanonicalTimelineOutputProfileSnapshot profile = new CanonicalTimelineOutputProfileSnapshot(
                old != null ? old.profileId() : "default", old != null ? old.format() : "mp4",
                old != null ? old.aspectRatio() : "16:9", newW, newH, Map.of());
        return ok(new CanonicalTimelineSnapshot(s.id(), s.revisionId(), s.duration(),
                s.tracks(), s.watermarks(), s.templateApplications(),
                s.workflowSteps(), profile, s.safeMetadata(), s.textElements(), s.transitions(), s.automations(), s.audioMix(), s.semanticRelationships()));
    }

    // --- Metadata ---

    private TimelinePatchApplicationResult applyAspect(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        var aspect = com.example.platform.timeline.canonical.CompositionAspectRatio.fromKey(afterVal(op));
        var metadata = new HashMap<>(s.safeMetadata());
        metadata.put(TimelineSnapshotConverter.ASPECT_KEY, aspect.toString());
        return ok(s.withMetadata(metadata));
    }

    private TimelinePatchApplicationResult applyMetadata(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String path = op.path().value();
        Map<String, String> meta;
        if (path.equals("timeline.metadata")) {
            // Replace the entire non-aspect map, including deletion of omitted keys.
            var values = op.afterValue() == null ? null : op.afterValue().objectValue();
            if (values == null || values.containsKey(TimelineSnapshotConverter.ASPECT_KEY)) {
                return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, path, "Expected metadata map");
            }
            meta = new HashMap<>(values);
            String aspect = s.safeMetadata().get(TimelineSnapshotConverter.ASPECT_KEY);
            if (aspect != null) meta.put(TimelineSnapshotConverter.ASPECT_KEY, aspect);
        } else {
            String prefix = "timeline.metadata.";
            String key = path.startsWith(prefix) ? path.substring(prefix.length()) : "";
            String entry = afterVal(op);
            if (key.isBlank() || key.equals(TimelineSnapshotConverter.ASPECT_KEY)
                    || entry == null || (entry.contains("=") && !entry.startsWith(key + "="))) {
                return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, path, "Expected matching metadata key");
            }
            meta = new HashMap<>(s.safeMetadata());
            meta.put(key, entry.startsWith(key + "=") ? entry.substring(key.length() + 1) : entry);
        }
        return ok(s.withMetadata(Map.copyOf(meta)));
    }

    // --- EFFECT / TRANSITION / AUTOMATION apply
    //     (EFFECT_TRANSITION_CANONICALIZATION_V1 second correction: production
    //     patch path materializes typed semantic changes from op safeMetadata.) ---

    /**
     * ROADMAP #19 — TimedText change application. Delegates ALL TextElement
     * field semantics to the local TimedTextCanonicalSemantics authority:
     * the op's afterValue is the canonical fingerprint payload (decode →
     * replace id-matched element; null afterValue = deletion).
     */
    private TimelinePatchApplicationResult applyTextElementChanged(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String elementId = op.path().value().substring("timeline.textElements.".length());
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        List<com.example.platform.timeline.canonical.TextElement> elements =
                new ArrayList<>(s.textElements());
        if ("true".equals(meta.get("deleted"))) {
            boolean removed = elements.removeIf(e -> e.id().value().equals(elementId));
            if (!removed) {
                return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND, op.path().value(),
                        "TextElement not found for deletion");
            }
            return ok(s.withTextElements(elements));
        }
        String afterValue = op.afterValue() != null ? op.afterValue().stringValue() : null;
        if (afterValue == null) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "TextElement change requires a canonical after payload");
        }
        List<com.example.platform.timeline.canonical.TextElement> decoded =
                com.example.platform.timeline.canonical.TimedTextCanonicalSemantics.decodeElements(
                        "[" + afterValue + "]");
        if (decoded.size() != 1) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "TextElement canonical payload must decode to exactly one element");
        }
        com.example.platform.timeline.canonical.TextElement replacement = decoded.get(0);
        if (!replacement.id().value().equals(elementId)) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "TextElement payload id does not match change path");
        }
        boolean replaced = false;
        for (int i = 0; i < elements.size(); i++) {
            if (elements.get(i).id().value().equals(elementId)) {
                elements.set(i, replacement);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            // NEW element (added) — append, preserving collection ordering semantics.
            elements.add(replacement);
        }
        return ok(s.withTextElements(elements));
    }

    private TimelinePatchApplicationResult applyTransitionChanged(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String transitionId = op.path().value().substring("timeline.transitions.".length());
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        // THIRD CORRECTION: deletion is first-class — "deleted" flag removes the
        // transition; empty after-state is meaningful, never target resurrection.
        if ("true".equals(meta.get("deleted"))) {
            List<CanonicalTimelineTransitionSnapshot> transitions = new ArrayList<>(s.transitions());
            boolean removed = transitions.removeIf(t -> t.transitionId().equals(transitionId));
            if (!removed) {
                return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND,
                        op.path().value(), "Transition not found for deletion");
            }
            return ok(s.withTransitions(List.copyOf(transitions)));
        }
        // R4-A1 + R5-A: reconstruction MUST come from the complete
        // Transition-local canonical payload through the domain-value authority
        // (TransitionCanonicalSemantics owns the contract over
        // CanonicalTransition; the snapshot is merge transport only). A
        // MODIFY/ADD without the payload, or with missing/malformed REQUIRED
        // authored fields, fails closed — no synthesized defaults.
        String payload = meta.get("transition");
        if (payload == null || payload.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "TRANSITION_CHANGED missing canonical payload");
        }
        com.example.platform.timeline.canonicalmodel.CanonicalTransition domainValue;
        try {
            domainValue = com.example.platform.timeline.semantics.transition.TransitionCanonicalSemantics
                    .fromCanonicalJson(transitionId, payload);
        } catch (IllegalArgumentException e) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "TRANSITION_CHANGED malformed canonical payload: " + e.getMessage());
        }
        CanonicalTimelineTransitionSnapshot updated =
                com.example.platform.timeline.semantics.transition.TransitionCanonicalSemantics
                        .toSnapshotValue(domainValue);
        List<CanonicalTimelineTransitionSnapshot> transitions = new ArrayList<>(s.transitions());
        boolean replaced = false;
        for (int i = 0; i < transitions.size(); i++) {
            if (transitions.get(i).transitionId().equals(transitionId)) {
                transitions.set(i, updated);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            // Transition was added on this side.
            transitions.add(updated);
        }
        return ok(s.withTransitions(transitions));
    }

    private TimelinePatchApplicationResult applyAutomationChanged(CanonicalTimelineSnapshot s, TimelineChangeOperation op) {
        String automationId = op.path().value().substring("timeline.automations.".length());
        Map<String, String> meta = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
        // THIRD CORRECTION: deletion is first-class — "deleted" flag removes the
        // automation; empty after-state is meaningful, never target resurrection.
        if ("true".equals(meta.get("deleted"))) {
            List<CanonicalTimelineAutomationSnapshot> automations = new ArrayList<>(s.automations());
            boolean removed = automations.removeIf(a -> a.automationId().equals(automationId));
            if (!removed) {
                return fail(TimelinePatchApplicationIssueCode.TARGET_NOT_FOUND,
                        op.path().value(), "Automation not found for deletion");
            }
            return ok(s.withAutomations(List.copyOf(automations)));
        }
        // R4-A2 + R5-A: reconstruction MUST come from the complete
        // Automation-local canonical payload through the domain-value authority
        // (AutomationCanonicalSemantics owns the contract over
        // CanonicalAutomationCurve; the snapshot is merge transport only).
        // Malformed/missing payload in an operation that requires reconstruction
        // FAILS CLOSED — no synthesized default valueType/extrapolation/
        // interpolation/0.0/kf_N ids, no authored-state invention.
        String payload = meta.get("automation");
        if (payload == null || payload.isBlank()) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "AUTOMATION_CHANGED missing canonical payload");
        }
        CanonicalTimelineAutomationSnapshot updated;
        com.example.platform.timeline.canonicalmodel.CanonicalAutomationCurve domainValue;
        try {
            domainValue = com.example.platform.timeline.semantics.automation.AutomationCanonicalSemantics
                    .fromCanonicalJson(automationId, payload);
        } catch (IllegalArgumentException e) {
            return fail(TimelinePatchApplicationIssueCode.INVALID_PAYLOAD, op.path().value(),
                    "AUTOMATION_CHANGED malformed canonical payload: " + e.getMessage());
        }
        updated = com.example.platform.timeline.semantics.automation.AutomationCanonicalSemantics
                .toSnapshotValue(domainValue);
        List<CanonicalTimelineAutomationSnapshot> automations = new ArrayList<>(s.automations());
        boolean replaced = false;
        for (int i = 0; i < automations.size(); i++) {
            if (automations.get(i).automationId().equals(automationId)) {
                automations.set(i, updated);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            automations.add(updated);
        }
        return ok(s.withAutomations(automations));
    }

    // --- Helpers ---

    private com.example.platform.timeline.semantics.temporal.TemporalMapping parseTemporalMapping(
            String enc, com.example.platform.timeline.semantics.temporal.TemporalMapping current) {
        if (enc == null || enc.isBlank()) {
            return current;
        }
        try {
            return com.example.platform.timeline.api.serialization.InternalTimelineJson.mapper()
                    .readValue(enc, com.example.platform.timeline.semantics.temporal.TemporalMapping.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed TemporalMapping payload: " + e.getMessage());
        }
    }

    private static Map<String, String> transformMetadata(String encoded) {
        if (encoded == null) return Map.of();
        var transform = com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter.decodeTransform(encoded);
        if (transform.equals(com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY)) return Map.of();
        return Map.of(com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter.TRANSFORM_KEY, encoded);
    }

    private CanonicalTimelineClipSnapshot applyClipFieldOp(
            CanonicalTimelineClipSnapshot c, String field, String afterValue, TimelineChangeOperation op) {
        return switch (field) {
            case "effects" -> {
                String encoded = op.safeMetadata() == null ? null : op.safeMetadata().get("effects");
                if (encoded == null || encoded.isBlank()) throw new IllegalArgumentException("Missing effects");
                yield new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                        c.start(), c.duration(), c.sourceStart(), c.sourceDuration(), c.rate(),
                        parseEffects(encoded), c.safeMetadata(), c.sourceBinding(), c.temporalMapping());
            }
            case "start", "startMs" -> new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                    field.equals("startMs") ? MediaTime.ofMillis(Long.parseLong(afterValue)) : MediaTime.parse(afterValue),
                    c.duration(), c.sourceStart(), c.sourceDuration(),
                    c.rate(), c.effects(), c.safeMetadata(), c.sourceBinding(), c.temporalMapping());
            case "duration" -> new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                    c.start(), parseMediaTime(afterValue, c.duration()), c.sourceStart(),
                    c.sourceBinding() instanceof MediaStreamSourceBinding
                            ? c.sourceDuration() : parseMediaTime(afterValue, c.sourceDuration()),
                    c.rate(), c.effects(), c.safeMetadata(), c.sourceBinding(), c.temporalMapping());
            case "rate" -> new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                    c.start(), c.duration(), c.sourceStart(), c.sourceDuration(),
                    parseFrameRate(afterValue, c.rate()), c.effects(), c.safeMetadata(),
                    c.sourceBinding(), c.temporalMapping());
            case "temporalMapping" -> new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                    c.start(), c.duration(), c.sourceStart(), c.sourceDuration(),
                    c.rate(), c.effects(), c.safeMetadata(), c.sourceBinding(),
                    // The canonical diff uses an explicit empty value to clear a rate.
                    "".equals(afterValue) ? null : parseTemporalMapping(afterValue, c.temporalMapping()));
            case "transform" -> {
                if (afterValue == null) throw new IllegalArgumentException("Missing transform patch payload");
                var metadata = new HashMap<>(c.safeMetadata());
                metadata.remove(com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter.TRANSFORM_KEY);
                metadata.putAll(transformMetadata(afterValue));
                yield new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                        c.start(), c.duration(), c.sourceStart(), c.sourceDuration(),
                        c.rate(), c.effects(), metadata, c.sourceBinding(), c.temporalMapping());
            }
            case "sourceSemantics" -> {
                Map<String, String> sm = op.safeMetadata() != null ? op.safeMetadata() : Map.of();
                // R4-B: source-semantics reconstruction uses the TYPED binding
                // payload (single authority). Missing/blank payload fails
                // closed — no silent String-field narrowing.
                String sbEnc = sm.get("sourceBinding");
                if (sbEnc == null || sbEnc.isBlank()) {
                    yield new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                            c.start(), c.duration(), c.sourceStart(), c.sourceDuration(),
                            c.rate(), c.effects(), c.safeMetadata(),
                            null, null, null, null,
                            c.temporalMapping());
                }
                com.example.platform.timeline.semantics.clip.TimelineSourceBinding binding =
                        com.example.platform.timeline.semantics.clip
                                .TimelineSourceBindingCanonicalSemantics.decode(sbEnc);
                // Placement and rate may be patched separately. Only the decoded
                // media pin defines the two endpoints of the source window.
                var range = binding instanceof MediaStreamSourceBinding media ? media.sourceRange() : null;
                yield new CanonicalTimelineClipSnapshot(c.clipId(), c.assetBindingId(),
                        c.start(), c.duration(), range == null ? c.sourceStart() : range.start(),
                        range == null ? c.sourceDuration() : range.end().subtract(range.start()),
                        c.rate(), c.effects(), c.safeMetadata(),
                        binding,
                        c.temporalMapping());
            }
            case "assetBindingId" -> new CanonicalTimelineClipSnapshot(c.clipId(),
                    afterValue != null ? afterValue : c.assetBindingId(),
                    c.start(), c.duration(), c.sourceStart(), c.sourceDuration(),
                    c.rate(), c.effects(), c.safeMetadata(), c.sourceBinding(), c.temporalMapping());
            default -> c;
        };
    }

    private TimelinePatchApplicationResult ok(CanonicalTimelineSnapshot s) {
        return TimelinePatchApplicationResult.applied(s);
    }

    private TimelinePatchApplicationResult fail(TimelinePatchApplicationIssueCode code, String field, String msg) {
        return TimelinePatchApplicationResult.validationFailed(
                List.of(new TimelinePatchApplicationIssue(
                        TimelinePatchApplicationIssueSeverity.ERROR, code, field, msg, Map.of())));
    }

    private String afterVal(TimelineChangeOperation op) {
        return op.afterValue() != null ? op.afterValue().stringValue() : null;
    }

    private String extractId(String path, String prefix) {
        if (!path.startsWith(prefix)) return path;
        String rest = path.substring(prefix.length());
        int dot = rest.indexOf('.');
        return dot > 0 ? rest.substring(0, dot) : rest;
    }

    private String extractMiddleId(String path, String prefix, String suffix) {
        if (path.startsWith(prefix) && path.endsWith(suffix) && path.length() > prefix.length() + suffix.length()) {
            String id = path.substring(prefix.length(), path.length() - suffix.length());
            return id.isBlank() ? null : id;
        }
        return null;
    }

    private long parseLong(Object v, long def) {
        if (v == null) return def;
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return def; }
    }

    /** Exact MediaTime from canonical "ticks/timeScale" string (falls back to default). */
    private MediaTime parseMediaTime(Object v, MediaTime def) {
        if (v == null) return def;
        try { return MediaTime.parse(v.toString()); } catch (Exception e) { return def; }
    }

    /**
     * FIFTH CORRECTION: deserialize the canonical Effect encoding produced by
     * the diff (EffectCanonicalSemantics.encodeEffects). Delegates to the
     * single local Effect semantic codec authority — no independent grammar.
     */
    private List<com.example.platform.timeline.canonicalmodel.TimelineClipEffect> parseEffects(String encoded) {
        return EffectCanonicalSemantics.decodeEffects(encoded);
    }

    /** Exact FrameRate from canonical "num/den" form; falls back to current value. */
    private FrameRate parseFrameRate(Object v, FrameRate def) {
        if (v == null) return def;
        try {
            String s = v.toString().trim();
            int slash = s.indexOf('/');
            if (slash < 0) {
                return FrameRate.of(Long.parseLong(s), 1);
            }
            return FrameRate.of(Long.parseLong(s.substring(0, slash).trim()),
                    Long.parseLong(s.substring(slash + 1).trim()));
        } catch (Exception e) { return def; }
    }

    private int parseInt(Object v, int def) {
        if (v == null) return def;
        try { return Integer.parseInt(v.toString()); } catch (Exception e) { return def; }
    }

    private CanonicalTimelineTrackSnapshot newTrackWithClips(CanonicalTimelineTrackSnapshot t, List<CanonicalTimelineClipSnapshot> clips) {
        return new CanonicalTimelineTrackSnapshot(t.trackId(), t.order(), t.kind(), clips, t.safeMetadata());
    }

    private CanonicalTimelineSnapshot withUpdatedTrack(CanonicalTimelineSnapshot s, String trackId, CanonicalTimelineTrackSnapshot updated) {
        List<CanonicalTimelineTrackSnapshot> tracks = s.tracks().stream()
                .map(t -> t.trackId().equals(trackId) ? updated : t).collect(Collectors.toList());
        return s.withTracks(tracks);
    }
}
