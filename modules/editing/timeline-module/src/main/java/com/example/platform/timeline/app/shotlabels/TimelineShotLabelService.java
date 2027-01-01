package com.example.platform.timeline.app.shotlabels;

import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.api.shotlabels.EditorialVocabulary;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.infrastructure.shotlabels.ShotLabelVersions;
import com.example.platform.timeline.infrastructure.shotlabels.ShotLabelVersions.Scope;
import com.example.platform.timeline.infrastructure.shotlabels.ShotLabelVersions.Version;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public final class TimelineShotLabelService implements TimelineShotLabels {
    private static final Version UNSAVED = new Version(0, null, null, EditorialVocabulary.historical(), List.of());
    private final TimelineRevisionQueries revisions;
    private final ShotLabelVersions versions;

    public TimelineShotLabelService(TimelineRevisionQueries revisions, ShotLabelVersions versions) {
        this.revisions = revisions;
        this.versions = versions;
    }

    @Override
    public Optional<List<Source>> sources(String tenant, String project, String destination, String hash, Before before) {
        if (before != null && (before.revisionNumber() < 0 || before.version() < 1)) {
            throw new IllegalArgumentException("Invalid saved shot label cursor");
        }
        return revisions.findById(project, tenant, destination).map(info -> {
            requireHash(info, hash);
            return versions.sources(tenant, project, info.revisionNumber(), before);
        });
    }

    @Override
    public Optional<Saved> load(String tenant, String project, String revision, String hash, Integer version) {
        if (version != null && version < 1) throw new IllegalArgumentException("Invalid saved shot label version");
        return revisions.findById(project, tenant, revision).flatMap(info -> {
            requireHash(info, hash);
            var scope = new Scope(tenant, project, revision);
            return version == null ? Optional.of(saved(scope, info.contentHash(), versions.latest(scope).orElse(UNSAVED)))
                    : versions.find(scope, version).map(found -> saved(scope, info.contentHash(), found));
        });
    }

    @Override
    public Optional<Result> save(String tenant, String project, String revision, String actor, Save command) {
        if (command == null || command.saveId() == null || command.expectedVersion() == null
                || command.expectedVersion() < 0 || command.document() == null) {
            throw new IllegalArgumentException("A label save requires its request ID, expected version and document");
        }
        var packet = command.document();
        if (!SCHEMA.equals(packet.schemaVersion()) || !project.equals(packet.projectId())
                || !revision.equals(packet.baseRevisionId()) || packet.vocabulary() == null || packet.shots() == null) {
            throw new IllegalArgumentException("Shot label document does not match the selected project revision");
        }
        var scope = new Scope(tenant, project, revision);
        return revisions.findById(project, tenant, revision).flatMap(info -> {
            requireHash(info, packet.baseContentHash());
            return revisions.getRevisionSnapshotPayload(project, tenant, revision).map(snapshot -> {
                var shots = validateShots(snapshot.canonicalTimelineJson(), packet.vocabulary(), packet.shots());
                return versions.writeLocked(scope, tx -> {
                    var current = versions.latest(tx, scope).orElse(UNSAVED);
                    if (Objects.equals(command.saveId(), current.saveId()) || command.expectedVersion() != current.version()) {
                        return new Result(!isReplay(command, actor, shots, current), saved(scope, info.contentHash(), current));
                    }
                    if (current.version() > 0 && packet.vocabulary().sameReference(current.vocabulary())
                            && !packet.vocabulary().equals(current.vocabulary())) {
                        throw new IllegalArgumentException("That vocabulary reference already identifies a different definition");
                    }
                    if (packet.vocabulary().equals(current.vocabulary()) && shots.equals(current.shots())) {
                        return new Result(versions.hasSaveId(tx, scope, command.saveId()), saved(scope, info.contentHash(), current));
                    }
                    if (current.version() == Integer.MAX_VALUE) return new Result(true, saved(scope, info.contentHash(), current));
                    var next = new Version(current.version() + 1, command.saveId(), actor, packet.vocabulary(), shots);
                    if (versions.append(tx, scope, next)) return new Result(false, saved(scope, info.contentHash(), next));
                    return new Result(true, saved(scope, info.contentHash(), current));
                });
            });
        });
    }

    private static boolean isReplay(Save command, String actor, List<Shot> shots, Version version) {
        return command.saveId().equals(version.saveId()) && actor.equals(version.savedBy())
                && command.expectedVersion() == version.version() - 1 && shots.equals(version.shots())
                && command.document().vocabulary().equals(version.vocabulary());
    }

    private static Saved saved(Scope scope, String hash, Version version) {
        return new Saved(version.version(), new Document(SCHEMA, scope.project(), scope.revision(), hash, version.vocabulary(), version.shots()));
    }

    private static void requireHash(TimelineRevisionQueries.RevisionInfo info, String hash) {
        if (hash == null || !hash.equals(info.contentHash())) {
            throw new IllegalArgumentException("Shot labels do not match the pinned revision and content hash");
        }
    }

    private record ClipKey(String trackId, String clipId) {}

    private static List<Shot> validateShots(String json, EditorialVocabulary vocabulary, List<Shot> shots) {
        var document = TimelineDocumentJsonSerializer.deserialize(json);
        var known = new HashSet<ClipKey>();
        for (var track : document.getTracks()) {
            if (track.type() != TrackType.VIDEO) continue;
            for (var clip : track.clips()) known.add(new ClipKey(track.trackId(), clip.getClipId().value()));
        }
        var seen = new HashSet<ClipKey>();
        for (var shot : shots) {
            if (shot == null || !vocabulary.contains(shot.label())) throw new IllegalArgumentException("Each video shot requires a known label");
            var key = new ClipKey(shot.trackId(), shot.clipId());
            if (!known.contains(key)) throw new IllegalArgumentException("Shot label references a video clip not in the pinned revision");
            if (!seen.add(key)) throw new IllegalArgumentException("Duplicate shot label");
        }
        return shots.stream().sorted(Comparator.comparing(Shot::trackId).thenComparing(Shot::clipId)).toList();
    }
}
