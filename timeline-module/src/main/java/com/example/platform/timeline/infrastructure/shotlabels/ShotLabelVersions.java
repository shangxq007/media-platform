package com.example.platform.timeline.infrastructure.shotlabels;

import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Shot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Repository;

import static com.example.platform.typedschema.jooq.generated.timeline.tables.RevisionShotLabels.REVISION_SHOT_LABELS;

@Repository
public class ShotLabelVersions {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DSLContext dsl;

    public ShotLabelVersions(DSLContext dsl) {
        this.dsl = dsl;
    }

    public record Scope(String tenant, String project, String revision) {}
    public record Version(int version, UUID saveId, String savedBy, List<Shot> shots) {}

    public Optional<Version> latest(Scope scope) {
        var t = REVISION_SHOT_LABELS;
        return dsl.select(t.LABEL_VERSION, t.SAVE_ID, t.SAVED_BY, t.SHOTS).from(t)
                .where(t.TENANT_ID.eq(scope.tenant()).and(t.PROJECT_ID.eq(scope.project())).and(t.REVISION_ID.eq(scope.revision())))
                .orderBy(t.LABEL_VERSION.desc()).limit(1)
                .fetchOptional(row -> {
                    try {
                        List<Shot> shots = JSON.readValue(row.value4().data(), new TypeReference<>() {});
                        return new Version(row.value1(), row.value2(), row.value3(), shots);
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException("Stored shot labels are invalid", e);
                    }
                });
    }

    public boolean hasSaveId(Scope scope, UUID saveId) {
        var t = REVISION_SHOT_LABELS;
        var request = t.TENANT_ID.eq(scope.tenant()).and(t.PROJECT_ID.eq(scope.project()))
                .and(t.REVISION_ID.eq(scope.revision())).and(t.SAVE_ID.eq(saveId));
        return dsl.fetchExists(dsl.selectOne().from(t).where(request));
    }

    /** Only one writer can append the next version, including on an empty scope. */
    public boolean append(Scope scope, Version next) {
        var t = REVISION_SHOT_LABELS;
        try {
            return dsl.insertInto(t)
                    .columns(t.TENANT_ID, t.PROJECT_ID, t.REVISION_ID, t.LABEL_VERSION, t.SAVE_ID, t.SAVED_BY, t.SHOTS)
                    .values(scope.tenant(), scope.project(), scope.revision(), next.version(), next.saveId(),
                            next.savedBy(), JSONB.valueOf(JSON.writeValueAsString(next.shots())))
                    .onConflictDoNothing().execute() == 1;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not encode shot labels", e);
        }
    }
}
