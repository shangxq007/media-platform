package com.example.platform.timeline.patch;

import com.example.platform.timeline.canonical.TimelineClipId;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure domain engine for applying TimelinePatch to TimelineDocument.
 * No database, no mutation, deterministic.
 * Each operation sees the tracks and clip positions produced by its predecessors.
 */
public final class TimelinePatchEngine {

    private TimelinePatchEngine() {}

    /**
     * Apply patch to base document, returning new document.
     * Pure function: no mutation of input.
     */
    public static PatchApplicationResult apply(TimelineDocument base, TimelinePatch patch) {
        // Build indices for O(1) lookup
        Map<String, IndexedTrack> trackIndex = new LinkedHashMap<>();
        Map<TimelineClipId, IndexedClip> clipIndex = new LinkedHashMap<>();
        rebuildIndices(base.getTracks(), trackIndex, clipIndex);

        // Preflight validation
        List<PatchError> errors = preflight(patch, trackIndex, clipIndex);
        if (!errors.isEmpty()) {
            return PatchApplicationResult.failure(errors);
        }

        // Apply operations sequentially
        List<TimelineTrack> tracks = new ArrayList<>(base.getTracks());
        try {
            for (TimelinePatchOperation op : patch.operations()) {
                applyOperation(op, tracks, trackIndex, clipIndex);
                rebuildIndices(tracks, trackIndex, clipIndex);
            }
        } catch (PatchExecutionException e) {
            return PatchApplicationResult.failure(List.of(e.error()));
        }

        TimelineDocument result = new TimelineDocument(
                base.getSchemaVersion(),
                tracks,
                base.getMetadata(),
                base.getAudioMix(),
                base.getSemanticRelationships(),
                base.getTextElements(),
                base.getTransitions(),
                base.getAutomations());

        return PatchApplicationResult.success(result);
    }

    private static void applyOperation(
            TimelinePatchOperation op,
            List<TimelineTrack> tracks,
            Map<String, IndexedTrack> trackIndex,
            Map<TimelineClipId, IndexedClip> clipIndex) {
        switch (op) {
            case TimelinePatchOperation.AddTrack add ->
                    tracks.add(position(add, add.targetPosition(), tracks.size()), add.track());
            case TimelinePatchOperation.RemoveTrack remove ->
                    tracks.remove(trackIndex.get(remove.trackId()).position());
            case TimelinePatchOperation.UpdateTrackProperty update -> applyUpdateTrackProperty(update, tracks, trackIndex);
            case TimelinePatchOperation.ReorderTrack reorder -> {
                TimelineTrack track = tracks.remove(trackIndex.get(reorder.trackId()).position());
                tracks.add(position(reorder, reorder.targetPosition(), tracks.size()), track);
            }
            case TimelinePatchOperation.AddClip add -> applyAddClip(add, tracks, trackIndex);
            case TimelinePatchOperation.RemoveClip remove -> applyRemoveClip(remove, tracks, trackIndex, clipIndex);
            case TimelinePatchOperation.UpdateClipProperty update -> applyUpdateClipProperty(update, tracks, trackIndex, clipIndex);
            case TimelinePatchOperation.MoveClip move -> moveClip(move, tracks, trackIndex, clipIndex);
            case TimelinePatchOperation.ReorderClip reorder -> moveClip(new TimelinePatchOperation.MoveClip(
                    reorder.operationId(), reorder.clipId(), reorder.trackId(), reorder.trackId(), reorder.targetPosition()),
                    tracks, trackIndex, clipIndex);
        }
    }

    private static int position(TimelinePatchOperation op, int value, int size) {
        if (value < 0 || value > size) {
            throw new PatchExecutionException(new PatchError(PatchErrorCode.TIMELINE_PATCH_POSITION_INVALID,
                    "Invalid position: " + value, op.operationId(), null));
        }
        return value;
    }

    private static void applyUpdateTrackProperty(TimelinePatchOperation.UpdateTrackProperty op, List<TimelineTrack> tracks, Map<String, IndexedTrack> trackIndex) {
        IndexedTrack indexed = trackIndex.get(op.trackId());
        if (indexed == null) throw new PatchExecutionException("Track not found: " + op.trackId());
        TimelineTrack track = indexed.track();
        String currentValue = switch (op.property()) {
            case "name" -> track.name();
            case "type" -> track.type().name();
            default -> throw new PatchExecutionException("Unknown track property: " + op.property());
        };
        if (!Objects.equals(currentValue, op.expectedBefore())) {
            throw new PatchExecutionException("Precondition failed for track " + op.trackId() + " property " + op.property() + ": expected " + op.expectedBefore() + ", actual " + currentValue);
        }
        TimelineTrack updated = switch (op.property()) {
            case "name" -> new TimelineTrack(track.trackId(), op.newValue(), track.type(), track.clips());
            case "type" -> new TimelineTrack(track.trackId(), track.name(), TrackType.valueOf(op.newValue()), track.clips());
            default -> throw new PatchExecutionException("Unknown track property: " + op.property());
        };
        tracks.set(indexed.position(), updated);
    }

    private static void applyAddClip(TimelinePatchOperation.AddClip op, List<TimelineTrack> tracks, Map<String, IndexedTrack> trackIndex) {
        IndexedTrack indexed = trackIndex.get(op.targetTrackId());
        if (indexed == null) throw new PatchExecutionException("Target track not found: " + op.targetTrackId());
        TimelineTrack track = indexed.track();
        List<TimelineClip> clips = new ArrayList<>(track.clips());
        clips.add(position(op, op.targetPosition(), clips.size()), op.clip());
        replaceClips(tracks, indexed, clips);
    }

    private static void applyRemoveClip(TimelinePatchOperation.RemoveClip op, List<TimelineTrack> tracks, Map<String, IndexedTrack> trackIndex, Map<TimelineClipId, IndexedClip> clipIndex) {
        IndexedClip clipIdx = clipIndex.get(new TimelineClipId(op.clipId()));
        if (clipIdx == null) throw new PatchExecutionException("Clip not found: " + op.clipId());
        if (!clipIdx.trackId().equals(op.expectedTrackId())) {
            throw new PatchExecutionException("Clip " + op.clipId() + " not in expected track: " + op.expectedTrackId());
        }
        IndexedTrack trackIdx = trackIndex.get(op.expectedTrackId());
        TimelineTrack track = trackIdx.track();
        List<TimelineClip> clips = new ArrayList<>(track.clips());
        clips.remove(clipIdx.position());
        replaceClips(tracks, trackIdx, clips);
    }

    private static void applyUpdateClipProperty(TimelinePatchOperation.UpdateClipProperty op, List<TimelineTrack> tracks, Map<String, IndexedTrack> trackIndex, Map<TimelineClipId, IndexedClip> clipIndex) {
        IndexedClip clipIdx = clipIndex.get(new TimelineClipId(op.clipId()));
        if (clipIdx == null) throw new PatchExecutionException("Clip not found: " + op.clipId());
        IndexedTrack trackIdx = trackIndex.get(clipIdx.trackId());
        TimelineTrack track = trackIdx.track();
        TimelineClip clip = clipIdx.clip();
        String currentValue = switch (op.property()) {
            case "startTime" -> clip.getStartTime().toString();
            case "endTime" -> clip.getEndTime().toString();
            case "trimStart" -> clip.getTrimStart().toString();
            case "trimEnd" -> clip.getTrimEnd().toString();
            default -> throw new PatchExecutionException("Unknown clip property: " + op.property());
        };
        if (!Objects.equals(currentValue, op.expectedBefore())) {
            throw new PatchExecutionException("Precondition failed for clip " + op.clipId() + " property " + op.property() + ": expected " + op.expectedBefore() + ", actual " + currentValue);
        }
        TimelineClip updated = switch (op.property()) {
            case "startTime" -> new TimelineClip(clip.getClipId().value(),
                    clip.getMediaStreamId(), clip.getArtifactId(), clip.getContentDigest(),
                    parseMediaTime(op.newValue()), clip.getEndTime(), clip.getTrimStart(), clip.getTrimEnd(), clip.getSourceKind(),
                    clip.getTemporalMapping(), clip.getEffects(), clip.getTransform());
            case "endTime" -> new TimelineClip(clip.getClipId().value(),
                    clip.getMediaStreamId(), clip.getArtifactId(), clip.getContentDigest(),
                    clip.getStartTime(), parseMediaTime(op.newValue()), clip.getTrimStart(), clip.getTrimEnd(), clip.getSourceKind(),
                    clip.getTemporalMapping(), clip.getEffects(), clip.getTransform());
            case "trimStart" -> new TimelineClip(clip.getClipId().value(),
                    clip.getMediaStreamId(), clip.getArtifactId(), clip.getContentDigest(),
                    clip.getStartTime(), clip.getEndTime(), parseMediaTime(op.newValue()), clip.getTrimEnd(), clip.getSourceKind(),
                    clip.getTemporalMapping(), clip.getEffects(), clip.getTransform());
            case "trimEnd" -> new TimelineClip(clip.getClipId().value(),
                    clip.getMediaStreamId(), clip.getArtifactId(), clip.getContentDigest(),
                    clip.getStartTime(), clip.getEndTime(), clip.getTrimStart(), parseMediaTime(op.newValue()), clip.getSourceKind(),
                    clip.getTemporalMapping(), clip.getEffects(), clip.getTransform());
            default -> throw new PatchExecutionException("Unknown clip property: " + op.property());
        };
        List<TimelineClip> clips = new ArrayList<>(track.clips());
        clips.set(clipIdx.position(), updated);
        replaceClips(tracks, trackIdx, clips);
    }

    private static void moveClip(TimelinePatchOperation.MoveClip op, List<TimelineTrack> tracks,
            Map<String, IndexedTrack> trackIndex, Map<TimelineClipId, IndexedClip> clipIndex) {
        String clipId = op.clipId();
        String expectedSource = op.expectedSourceTrackId();
        String targetId = op.targetTrackId();
        IndexedClip clip = clipIndex.get(new TimelineClipId(clipId));
        if (clip == null || !clip.trackId().equals(expectedSource)) {
            throw new PatchExecutionException("Clip " + clipId + " not in expected source track: " + expectedSource);
        }
        IndexedTrack source = trackIndex.get(expectedSource);
        IndexedTrack target = trackIndex.get(targetId);
        List<TimelineClip> clips = new ArrayList<>(source.track().clips());
        TimelineClip moved = clips.remove(clip.position());
        if (!expectedSource.equals(targetId)) {
            replaceClips(tracks, source, clips);
            clips = new ArrayList<>(target.track().clips());
        }
        clips.add(position(op, op.targetPosition(), clips.size()), moved);
        replaceClips(tracks, target, clips);
    }

    private static void replaceClips(List<TimelineTrack> tracks, IndexedTrack indexed, List<TimelineClip> clips) {
        TimelineTrack track = indexed.track();
        tracks.set(indexed.position(), new TimelineTrack(track.trackId(), track.name(), track.type(), clips));
    }

    private static MediaTime parseMediaTime(String text) {
        if ("0".equals(text)) {
            return MediaTime.ZERO;
        }
        int slash = text.indexOf('/');
        if (slash < 1 || slash == text.length() - 1) {
            throw new IllegalArgumentException("Invalid exact MediaTime: " + text);
        }
        long num = Long.parseLong(text.substring(0, slash).trim());
        long den = Long.parseLong(text.substring(slash + 1).trim());
        if (den <= 0) {
            throw new IllegalArgumentException("MediaTime denominator must be > 0: " + text);
        }
        return MediaTime.ofRational(num, den);
    }

    private static void rebuildIndices(List<TimelineTrack> tracks, Map<String, IndexedTrack> trackIndex, Map<TimelineClipId, IndexedClip> clipIndex) {
        trackIndex.clear();
        clipIndex.clear();
        int ti = 0;
        for (TimelineTrack track : tracks) {
            trackIndex.put(track.trackId(), new IndexedTrack(track, ti));
            int ci = 0;
            for (TimelineClip clip : track.clips()) {
                clipIndex.put(clip.getClipId(), new IndexedClip(clip, track.trackId(), ci));
                ci++;
            }
            ti++;
        }
    }

    private static List<PatchError> preflight(TimelinePatch patch, Map<String, IndexedTrack> trackIndex, Map<TimelineClipId, IndexedClip> clipIndex) {
        List<PatchError> errors = new ArrayList<>();
        Set<String> operationIds = new HashSet<>();
        Set<String> addedTrackIds = new HashSet<>();
        Set<TimelineClipId> addedClipIds = new HashSet<>();
        Set<String> removedEntityIds = new HashSet<>();

        for (TimelinePatchOperation op : patch.operations()) {
            // Check duplicate operation IDs
            if (!operationIds.add(op.operationId())) {
                errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_CONFLICTING_OPERATIONS, "Duplicate operation ID: " + op.operationId(), op.operationId(), null));
                continue;
            }

            switch (op) {
                case TimelinePatchOperation.AddTrack add -> {
                    if (trackIndex.containsKey(add.track().trackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_ALREADY_EXISTS, "Track already exists: " + add.track().trackId(), add.operationId(), add.track().trackId()));
                    } else if (!addedTrackIds.add(add.track().trackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_ALREADY_EXISTS, "Track already added in patch: " + add.track().trackId(), add.operationId(), add.track().trackId()));
                    }
                    for (TimelineClip clip : add.track().clips()) {
                        checkAddedClip(clip.getClipId(), add.operationId(), clipIndex, addedClipIds, errors);
                    }
                }
                case TimelinePatchOperation.RemoveTrack remove -> {
                    if (!trackIndex.containsKey(remove.trackId()) || !removedEntityIds.add("track:" + remove.trackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Track not found: " + remove.trackId(), remove.operationId(), remove.trackId()));
                    }
                }
                case TimelinePatchOperation.UpdateTrackProperty update -> {
                    if (!trackIndex.containsKey(update.trackId()) || removedEntityIds.contains("track:" + update.trackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Track not found: " + update.trackId(), update.operationId(), update.trackId()));
                    }
                }
                case TimelinePatchOperation.ReorderTrack reorder -> {
                    if (!trackIndex.containsKey(reorder.trackId()) || removedEntityIds.contains("track:" + reorder.trackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Track not found: " + reorder.trackId(), reorder.operationId(), reorder.trackId()));
                    }
                }
                case TimelinePatchOperation.AddClip add -> {
                    if (!trackIndex.containsKey(add.targetTrackId()) || removedEntityIds.contains("track:" + add.targetTrackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Target track not found: " + add.targetTrackId(), add.operationId(), add.targetTrackId()));
                    }
                    checkAddedClip(add.clip().getClipId(), add.operationId(), clipIndex, addedClipIds, errors);
                }
                case TimelinePatchOperation.RemoveClip remove -> {
                    if (!clipIndex.containsKey(new TimelineClipId(remove.clipId())) || !removedEntityIds.add("clip:" + remove.clipId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Clip not found: " + remove.clipId(), remove.operationId(), remove.clipId()));
                    }
                }
                case TimelinePatchOperation.UpdateClipProperty update -> {
                    if (!clipIndex.containsKey(new TimelineClipId(update.clipId())) || removedEntityIds.contains("clip:" + update.clipId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Clip not found: " + update.clipId(), update.operationId(), update.clipId()));
                    }
                }
                case TimelinePatchOperation.MoveClip move -> {
                    if (!clipIndex.containsKey(new TimelineClipId(move.clipId())) || removedEntityIds.contains("clip:" + move.clipId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Clip not found: " + move.clipId(), move.operationId(), move.clipId()));
                    }
                    if (!trackIndex.containsKey(move.targetTrackId()) || removedEntityIds.contains("track:" + move.targetTrackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Target track not found: " + move.targetTrackId(), move.operationId(), move.targetTrackId()));
                    }
                }
                case TimelinePatchOperation.ReorderClip reorder -> {
                    if (!clipIndex.containsKey(new TimelineClipId(reorder.clipId())) || removedEntityIds.contains("clip:" + reorder.clipId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Clip not found: " + reorder.clipId(), reorder.operationId(), reorder.clipId()));
                    }
                    if (!trackIndex.containsKey(reorder.trackId()) || removedEntityIds.contains("track:" + reorder.trackId())) {
                        errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND, "Track not found: " + reorder.trackId(), reorder.operationId(), reorder.trackId()));
                    }
                }
            }
        }
        return errors;
    }

    private static void checkAddedClip(TimelineClipId id, String operationId, Map<TimelineClipId, IndexedClip> clips,
            Set<TimelineClipId> added, List<PatchError> errors) {
        if (clips.containsKey(id) || !added.add(id)) {
            errors.add(new PatchError(PatchErrorCode.TIMELINE_PATCH_TARGET_ALREADY_EXISTS,
                    "Clip already exists: " + id, operationId, id.value()));
        }
    }

    private record IndexedTrack(TimelineTrack track, int position) {}
    private record IndexedClip(TimelineClip clip, String trackId, int position) {}
}
