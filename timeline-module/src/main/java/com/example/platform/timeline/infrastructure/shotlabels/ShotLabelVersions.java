package com.example.platform.timeline.infrastructure.shotlabels;

import com.example.platform.timeline.api.shotlabels.EditorialVocabulary;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Before;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Shot;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Source;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record4;
import org.springframework.stereotype.Repository;

import static com.example.platform.typedschema.jooq.generated.timeline.tables.RevisionShotLabels.REVISION_SHOT_LABELS;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineRevision.TIMELINE_REVISION;

@Repository
public class ShotLabelVersions {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DSLContext dsl;

    public ShotLabelVersions(DSLContext dsl) {
        this.dsl = dsl;
    }

    public record Scope(String tenant, String project, String revision) {}
    public record Version(int version, UUID saveId, String savedBy, EditorialVocabulary vocabulary, List<Shot> shots) {}
    private record Payload(EditorialVocabulary vocabulary, List<Shot> shots) {}

    public Optional<Version> latest(Scope scope) {
        return latest(dsl, scope);
    }

    public Optional<Version> latest(DSLContext tx, Scope scope) {
        return read(tx, scope, null);
    }

    public <T> T writeLocked(Scope scope, Function<DSLContext, T> write) {
        return dsl.transactionResult(config -> {
            DSLContext tx = config.dsl();
            lockScope(tx, scope);
            return write.apply(tx);
        });
    }

    /**
     * Order label saves and guarded first Applies on the existing revision row.
     * NO KEY UPDATE conflicts with the other writer, but allows foreign-key references.
     * Read the labels in a separate statement after the lock so a blocked writer
     * observes the winner's committed version at PostgreSQL READ COMMITTED.
     */
    public static void lockScope(DSLContext tx, Scope scope) {
        var r = TIMELINE_REVISION;
        tx.select(r.ID).from(r)
                .where(r.TENANT_ID.eq(scope.tenant()).and(r.PROJECT_ID.eq(scope.project()))
                        .and(r.ID.eq(scope.revision())))
                .forNoKeyUpdate().fetchOptional()
                .orElseThrow(() -> new IllegalArgumentException("Pinned shot label revision not found"));
    }

    public static int latestVersion(DSLContext tx, Scope scope) {
        var t = REVISION_SHOT_LABELS;
        return tx.select(t.LABEL_VERSION).from(t).where(matches(scope))
                .orderBy(t.LABEL_VERSION.desc()).limit(1).fetchOptional(t.LABEL_VERSION).orElse(0);
    }

    public Optional<Version> find(Scope scope, int version) {
        return read(dsl, scope, version);
    }

    private static org.jooq.Condition matches(Scope scope) {
        var t = REVISION_SHOT_LABELS;
        return t.TENANT_ID.eq(scope.tenant()).and(t.PROJECT_ID.eq(scope.project())).and(t.REVISION_ID.eq(scope.revision()));
    }

    private Optional<Version> read(DSLContext tx, Scope scope, Integer version) {
        var t = REVISION_SHOT_LABELS;
        var match = matches(scope);
        if (version != null) match = match.and(t.LABEL_VERSION.eq(version));
        return tx.select(t.LABEL_VERSION, t.SAVE_ID, t.SAVED_BY, t.SHOTS).from(t)
                .where(match).orderBy(t.LABEL_VERSION.desc()).limit(1).fetchOptional(ShotLabelVersions::decode);
    }

    private static Version decode(Record4<Integer, UUID, String, JSONB> row) {
        try {
            var stored = JSON.readTree(row.value4().data());
            // V3 immutable records are read with their original vocabulary. Only the versioned envelope is written.
            Payload payload = stored.isArray()
                    ? new Payload(EditorialVocabulary.historical(), JSON.convertValue(stored, new TypeReference<List<Shot>>() {}))
                    : JSON.treeToValue(stored, Payload.class);
            if (payload.vocabulary() == null || payload.shots() == null
                    || payload.shots().stream().anyMatch(shot -> shot == null || !payload.vocabulary().contains(shot.label()))) {
                throw new IllegalStateException("Stored shot labels have unresolved vocabulary references");
            }
            return new Version(row.value1(), row.value2(), row.value3(), payload.vocabulary(), payload.shots());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored shot labels are invalid", e);
        }
    }

    public List<Source> sources(String tenant, String project, int destinationNumber, Before before) {
        var t = REVISION_SHOT_LABELS;
        var r = TIMELINE_REVISION;
        var match = t.TENANT_ID.eq(tenant).and(t.PROJECT_ID.eq(project)).and(r.REVISION_NUMBER.lt(destinationNumber));
        if (before != null) {
            match = match.and(r.REVISION_NUMBER.lt(before.revisionNumber())
                    .or(r.REVISION_NUMBER.eq(before.revisionNumber()).and(t.LABEL_VERSION.lt(before.version()))));
        }
        return dsl.select(r.ID, r.CONTENT_HASH, r.REVISION_NUMBER, t.LABEL_VERSION)
                .from(t).join(r).on(r.ID.eq(t.REVISION_ID).and(r.PROJECT_ID.eq(t.PROJECT_ID)).and(r.TENANT_ID.eq(t.TENANT_ID)))
                .where(match).orderBy(r.REVISION_NUMBER.desc(), t.LABEL_VERSION.desc()).limit(50).fetch(row -> new Source(row.value1(), row.value2(), row.value3(), row.value4()));
    }


    public boolean hasSaveId(DSLContext tx, Scope scope, UUID saveId) {
        var t = REVISION_SHOT_LABELS;
        return tx.fetchExists(tx.selectOne().from(t).where(matches(scope).and(t.SAVE_ID.eq(saveId))));
    }

    /** Only one writer can append the next version, including on an empty scope. */
    public boolean append(DSLContext tx, Scope scope, Version next) {
        var t = REVISION_SHOT_LABELS;
        try {
            return tx.insertInto(t)
                    .columns(t.TENANT_ID, t.PROJECT_ID, t.REVISION_ID, t.LABEL_VERSION, t.SAVE_ID, t.SAVED_BY, t.SHOTS)
                    .values(scope.tenant(), scope.project(), scope.revision(), next.version(), next.saveId(),
                            next.savedBy(), JSONB.valueOf(JSON.writeValueAsString(new Payload(next.vocabulary(), next.shots()))))
                    .onConflictDoNothing().execute() == 1;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not encode shot labels", e);
        }
    }
}
