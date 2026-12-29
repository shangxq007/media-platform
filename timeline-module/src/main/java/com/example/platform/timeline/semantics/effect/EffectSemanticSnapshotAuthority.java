package com.example.platform.timeline.semantics.effect;

import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.clip.MediaClip;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Objects;

/**
 * ROADMAP20 authority-integration correction: the DOMAIN-OWNED Effect semantic
 * snapshot authority. Constructed with the authoritative dependencies —
 * {@link EffectDefinitionVersionRegistry} (durable) and
 * {@link EffectSemanticSnapshotStore} (durable) — so callers cannot substitute
 * registry/store/ID inputs (blocker 3 + blocker 4).
 *
 * <p>Minting is domain-authority only:
 * <ul>
 *   <li>{@link #mintEmpty()} — authoritative EMPTY semantics for new
 *       no-effect canonical revisions (KNOWN EMPTY, never MISSING);</li>
 *   <li>{@link #mintFromAuthoredState(List, List, TimelineDocument)} — typed
 *       authored-state minting bound to the canonical document (target context
 *       derived from canonical TimelineTrack.type — blocker 5).</li>
 * </ul>
 *
 * <p>Caller cannot choose: snapshotId (generated internally), registry
 * implementation, arbitrary clip-context function. Definitions are supplied by
 * an authoritative domain source (typed authoring input; a future
 * catalog authority replaces this — never a Render caller list).
 */
public final class EffectSemanticSnapshotAuthority {


    /** Typed target context derived from the canonical document (not trackId strings). */
    public record EffectTargetContext(
            String trackId, String clipId, TrackType trackType, MediaClip.TimeRange clipExtent) {
        public EffectTargetContext {
            Objects.requireNonNull(trackId, "trackId");
            Objects.requireNonNull(clipId, "clipId");
            Objects.requireNonNull(trackType, "trackType");
            Objects.requireNonNull(clipExtent, "clipExtent");
        }
    }

    private final EffectDefinitionVersionRegistry registry;
    private final EffectSemanticSnapshotStore store;

    public EffectSemanticSnapshotAuthority(
            EffectDefinitionVersionRegistry registry, EffectSemanticSnapshotStore store) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.store = Objects.requireNonNull(store, "store");
    }

    /** Durable registry (production authority dependency, fixed by construction). */
    public EffectDefinitionVersionRegistry registry() {
        return registry;
    }

    /** Durable store (production authority dependency, fixed by construction). */
    public EffectSemanticSnapshotStore store() {
        return store;
    }

    /**
     * Authoritative EMPTY semantics for a NEW no-effect canonical revision.
     * Deterministic empty content digest; generated domain-owned id.
     */
    public EffectSemanticSnapshot mintEmpty() {
        return EffectSemanticSnapshotAuthorityInternal.mintEmpty(registry);
    }

    /**
     * Domain-internal typed authored-state minting (future Effect authoring
     * entry; used today by domain fixtures). NOT a caller bypass: the snapshot
     * id is generated internally, the durable registry is fixed by
     * construction, and target context comes from the canonical document.
     */
    public EffectSemanticSnapshot mintFromAuthoredState(
            List<EffectInstance> effects,
            List<EffectInstance.EffectDefinition> authoritativeDefinitions,
            TimelineDocument document) {
        Objects.requireNonNull(document, "document");
        List<EffectInstance> instances = effects == null ? List.of() : effects;
        List<EffectInstance.EffectDefinition> defs =
                authoritativeDefinitions == null ? List.of() : List.copyOf(authoritativeDefinitions);
        if (instances.isEmpty()) {
            return mintEmpty();
        }
        return EffectSemanticSnapshotAuthorityInternal.mintFromEntries(
                authoredEntries(instances, defs, document), registry, EffectSemanticSnapshotId.generate());
    }

    private static List<EffectSemanticEntry> authoredEntries(
            List<EffectInstance> instances,
            List<EffectInstance.EffectDefinition> defs,
            TimelineDocument document) {
        record Key(String id, String version) {}
        var resolved = new HashMap<Key, EffectInstance.EffectDefinition>();
        for (var definition : defs) {
            var key = new Key(definition.definitionId(), definition.version());
            var previous = resolved.putIfAbsent(key, definition);
            if (previous != null && !previous.equals(definition)) {
                throw new IllegalArgumentException(
                        "D1/I2: authoritative definition collection carries conflicting content for '"
                                + key.id() + "@" + key.version() + "' — FAIL CLOSED "
                                + "(EFFECT_DEFINITION_VERSION_CONTENT_IS_IMMUTABLE_V1)");
            }
        }
        List<EffectSemanticEntry> entries = new ArrayList<>();
        for (EffectInstance effect : instances) {
            if (effect.automationBindings() != null && !effect.automationBindings().isEmpty()) {
                throw new IllegalArgumentException(
                        "UNVERIFIED_EFFECT_AUTOMATION_REFERENCES_FAIL_CLOSED_V1: effect "
                                + effect.effectInstanceId() + " carries non-empty automationBindings "
                                + "— unsupported in effect-semantics-v1 (SA5)");
            }
            if (!(effect.target() instanceof ClipEffectTarget clipTarget)) {
                throw new IllegalArgumentException(
                        "Effect " + effect.effectInstanceId() + " must carry a ClipEffectTarget");
            }
            // target context from the CANONICAL document (TrackType + clip extent)
            EffectTargetContext target = resolveTargetContext(
                    document, clipTarget.trackId(), clipTarget.clipId(),
                    effect.effectInstanceId());
            var definition = resolved.get(new Key(effect.effectDefinitionId(), effect.effectDefinitionVersion()));
            if (definition == null) {
                throw new IllegalArgumentException(
                        "D6: definition " + effect.effectDefinitionId() + "@"
                                + effect.effectDefinitionVersion() + " cannot be resolved exactly");
            }
            entries.add(EffectSemanticSnapshotAuthorityInternal.authoredEntry(
                    effect.effectInstanceId(), new java.util.LinkedHashMap<>(effect.parameters()),
                    target.trackId(), target.clipId(), target.trackType(), definition, effect.enabled()));
        }
        return entries;
    }

    /**
     * ROADMAP20 authority-integration (§12/§21): mints the authoritative
     * Effect snapshot AND durably persists it inside the caller's physical
     * transaction, with definition-version identity enforced transaction-
     * scoped (advisory-lock serialization for the durable registry).
     * No-Effect state mints authoritative EMPTY.
     */
    public EffectSemanticSnapshot mintAndPersistTx(
            org.jooq.DSLContext tx, String projectId, String tenantId,
            java.util.List<EffectInstance> effects,
            java.util.List<EffectInstance.EffectDefinition> authoritativeDefinitions,
            TimelineDocument document) {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(tenantId, "tenantId");
        List<EffectInstance> instances = effects == null ? List.of() : effects;
        // Registration and persistence share the revision writer's connection.
        var definitions = authoritativeDefinitions == null || instances.isEmpty()
                ? List.<EffectInstance.EffectDefinition>of() : List.copyOf(authoritativeDefinitions);
        var snapshot = EffectSemanticSnapshotAuthorityInternal.mintFromEntriesNoRegister(
                authoredEntries(instances, definitions, document), EffectSemanticSnapshotId.generate());
        for (var entry : snapshot.entries()) {
            registry.registerTx(tx, entry.definitionSnapshot());
        }
        store.storeTx(tx, projectId, tenantId, snapshot);
        return snapshot;
    }

    /** Validates preserved bindings against the new Timeline. Effect extent is derived from the clip. */
    public void validatePreservedTargets(EffectSemanticSnapshot snapshot, TimelineDocument document) {
        for (var entry : snapshot.entries()) {
            switch (entry.target()) {
                case ClipEffectTarget binding -> {
                    var target = resolveTargetContext(document, binding.trackId(), binding.clipId(),
                            entry.effectInstanceId());
                    EffectSemanticSnapshotAuthorityInternal.deriveMediaType(
                            target.trackType(), entry.definitionSnapshot().supportedMediaTypes());
                }
            }
        }
    }

    /** Resolves the typed target context from the canonical document (track type from TrackType). */
    private static EffectTargetContext resolveTargetContext(
            TimelineDocument document, String trackId, String clipId,
            String effectId) {
        // typed target from the canonical document — no wire encoding, no
        // trackId string heuristics
        if (trackId == null || clipId == null) {
            throw new IllegalArgumentException(
                    "Effect '" + effectId + "' must carry a typed ClipEffectTarget "
                            + "to bind target context canonically");
        }
        for (TimelineTrack track : document.getTracks()) {
            if (!track.trackId().equals(trackId)) {
                continue;
            }
            for (var clip : track.clips()) {
                if (!clip.getClipId().value().equals(clipId)) {
                    continue;
                }
                MediaClip.TimeRange extent = new MediaClip.TimeRange(
                        clip.getStartTime(), clip.getEndTime());
                return new EffectTargetContext(trackId, clipId, track.type(), extent);
            }
        }
        throw new IllegalArgumentException(
                "Effect '" + effectId + "' targets clip " + trackId + "/" + clipId
                        + " which does not exist in the canonical document — FAIL CLOSED (T2/T5)");
    }
}
