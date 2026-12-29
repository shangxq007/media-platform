package com.example.platform.render.infrastructure.asset;

import com.example.platform.render.domain.asset.search.SearchProjection;
import java.time.LocalDateTime;
import org.jooq.impl.DSL;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.analytics.tables.SearchProjection.SEARCH_PROJECTION;


@Repository
public class SearchProjectionRepository {

    private final DSLContext dsl;

    public SearchProjectionRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    /** Only update derived observation text. Never replace catalog labels, rights or publication state. */
    public void indexObservation(String tenant, String project, String id, String text) {
        var t = SEARCH_PROJECTION;
        var now = LocalDateTime.now();
        var empty = encode(List.of());
        int rows = dsl.insertInto(t)
                .set(t.ARTIFACT_ID, id).set(t.TENANT_ID, tenant).set(t.PROJECT_ID, project)
                .set(t.TRANSCRIPT_TEXT, text).set(t.UPDATED_AT, now)
                .set(t.SCENE_LABELS, empty).set(t.OBJECTS, empty).set(t.PEOPLE, empty).set(t.BRANDS, empty)
                .onConflict(t.ARTIFACT_ID).doUpdate()
                .set(t.TRANSCRIPT_TEXT, text).set(t.UPDATED_AT, now).setNull(t.SEARCH_VECTOR)
                .where(t.TENANT_ID.eq(tenant), t.PROJECT_ID.eq(project)).execute();
        if (rows != 1) throw new IllegalStateException("Observation scope mismatch");
    }

    public void upsert(SearchProjection proj) {
        upsert(proj, false);
    }

    public void indexSource(SearchProjection proj) {
        upsert(proj, true);
    }

    private void upsert(SearchProjection proj, boolean sourceOnly) {
        LocalDateTime now = LocalDateTime.now();
        String searchText = proj.searchText() != null ? proj.searchText() : "";
        var t = SEARCH_PROJECTION;
        // Only the PostgreSQL full-text functions need native expressions. Bind all text.
        var vector = DSL.field("to_tsvector('simple', {0})", t.SEARCH_VECTOR.getDataType(), DSL.val(searchText));
        var row = dsl.newRecord(t.fields());
        row.set(t.ARTIFACT_ID, proj.assetId());
        row.set(t.TENANT_ID, proj.tenantId());
        row.set(t.PROJECT_ID, proj.projectId());
        row.set(t.FILENAME, proj.filename());
        row.set(t.ASSET_TYPE, proj.assetType());
        row.set(t.TRANSCRIPT_TEXT, proj.transcriptText());
        row.set(t.SCENE_LABELS, encode(proj.sceneLabels()));
        row.set(t.OBJECTS, encode(proj.objects()));
        row.set(t.BRANDS, encode(proj.brands()));
        row.set(t.PEOPLE, encode(proj.people()));
        row.set(t.CLASSIFICATION, proj.classification());
        row.set(t.LICENSE, proj.license());
        row.set(t.PUBLISH_STATUS, proj.publishStatus());
        row.set(t.SEARCH_TEXT, searchText);
        row.set(t.UPDATED_AT, now);
        var update = dsl.insertInto(t).set(row).set(t.SEARCH_VECTOR, vector)
                .onConflict(t.ARTIFACT_ID).doUpdate();
        // Refresh only catalog-owned fields. Transcription, tags, rights and publication have other writers.
        var fields = sourceOnly ? update.set(t.FILENAME, proj.filename()).set(t.ASSET_TYPE, proj.assetType())
                .set(t.SCENE_LABELS, row.get(t.SCENE_LABELS)).set(t.SEARCH_TEXT, searchText).set(t.UPDATED_AT, now)
                : update.set(row);
        if (fields.set(t.SEARCH_VECTOR, vector)
                .where(t.TENANT_ID.eq(proj.tenantId()), t.PROJECT_ID.eq(proj.projectId()))
                .execute() != 1) throw new IllegalStateException("Projection scope mismatch");
    }

    public record CatalogText(String id, String text, List<String> labels) {}
    public record CatalogHit(String id, boolean indexed, boolean matches, double rank) {}

    /** One scoped join. Missing or obsolete projections use the same PG tokenizer and rank as indexed rows. */
    public List<CatalogHit> searchWindow(String tenant, String project, List<CatalogText> window, String query) {
        if (window.isEmpty()) return List.of();
        var t = SEARCH_PROJECTION;
        org.jooq.Table<?> inputs = DSL.values(window.stream().map(s -> DSL.row(s.id(), s.text(), encode(s.labels())))
                .toArray(org.jooq.Row3[]::new)).as("authorized_sources", "source_id", "source_text", "labels");
        var id = inputs.field(0, String.class);
        var text = inputs.field(1, String.class);
        var labels = inputs.field(2, String.class);
        var valid = t.SEARCH_VECTOR.isNotNull().and(t.SEARCH_TEXT.eq(text)).and(t.SCENE_LABELS.eq(labels));
        var derived = DSL.field("to_tsvector('simple', {0})", t.SEARCH_VECTOR.getDataType(), text);
        var vector = DSL.when(valid, t.SEARCH_VECTOR).otherwise(derived);
        var terms = DSL.field("plainto_tsquery('simple', {0})", Object.class, DSL.val(query));
        var match = query.isEmpty() ? DSL.trueCondition()
                : DSL.condition("{0} @@ {1}", vector, terms).or(text.containsIgnoreCase(query));
        var rank = query.isEmpty() ? DSL.inline(0d) : DSL.field("ts_rank({0}, {1})", Double.class, vector, terms);
        return dsl.select(id, valid, match, rank).from(inputs).leftJoin(t)
                .on(t.ARTIFACT_ID.eq(id), t.TENANT_ID.eq(tenant), t.PROJECT_ID.eq(project))
                .fetch(row -> new CatalogHit(row.value1(), Boolean.TRUE.equals(row.value2()), row.value3(), row.value4()));
    }

    public Optional<SearchProjection> findByAssetId(String tenantId, String projectId, String assetId) {
        Record r = dsl.select().from(SEARCH_PROJECTION)
                .where(SEARCH_PROJECTION.ARTIFACT_ID.eq(assetId))
                .and(SEARCH_PROJECTION.TENANT_ID.eq(tenantId))
                .and(SEARCH_PROJECTION.PROJECT_ID.eq(projectId)).fetchOne();
        return r == null || !current(r) ? Optional.empty() : Optional.of(map(r));
    }

    public List<SearchProjection> ftsSearch(String query, String tenantId, String projectId, int limit) {
        if (query == null || query.isBlank()) return listByProject(tenantId, projectId, limit);
        var t = SEARCH_PROJECTION;
        var terms = DSL.field("plainto_tsquery('simple', {0})", Object.class, DSL.val(query));
        var score = DSL.field("ts_rank({0}, {1})", Double.class, t.SEARCH_VECTOR, terms);
        return dsl.select(t.fields()).select(score).from(t)
                .where(t.TENANT_ID.eq(tenantId), t.PROJECT_ID.eq(projectId))
                .and(DSL.condition("{0} @@ {1}", t.SEARCH_VECTOR, terms).or(t.SEARCH_TEXT.containsIgnoreCase(query)))
                .orderBy(score.desc(), t.ARTIFACT_ID.asc()).limit(limit)
                .fetch().stream().filter(SearchProjectionRepository::current)
                .map(row -> map(row, row.get(score))).toList();
    }

    public List<SearchProjection> listByProject(String tenantId, String projectId, int limit) {
        return dsl.select().from(SEARCH_PROJECTION)
                .where(SEARCH_PROJECTION.PROJECT_ID.eq(projectId))
                .and(SEARCH_PROJECTION.TENANT_ID.eq(tenantId))
                .orderBy(SEARCH_PROJECTION.UPDATED_AT.desc(), SEARCH_PROJECTION.ARTIFACT_ID.asc())
                .limit(limit)
                .fetch().stream().filter(SearchProjectionRepository::current).map(SearchProjectionRepository::map).toList();
    }

    public void delete(String assetId) {
        dsl.deleteFrom(SEARCH_PROJECTION)
                .where(SEARCH_PROJECTION.ARTIFACT_ID.eq(assetId)).execute();
    }

    private static SearchProjection map(Record r) { return map(r, 0); }

    private static SearchProjection map(Record r, double score) {
        return new SearchProjection(
                r.get(SEARCH_PROJECTION.ARTIFACT_ID),
                r.get(SEARCH_PROJECTION.TENANT_ID),
                r.get(SEARCH_PROJECTION.PROJECT_ID),
                r.get(SEARCH_PROJECTION.FILENAME),
                r.get(SEARCH_PROJECTION.ASSET_TYPE),
                r.get(SEARCH_PROJECTION.TRANSCRIPT_TEXT),
                parseList(r.get(SEARCH_PROJECTION.SCENE_LABELS)),
                parseList(r.get(SEARCH_PROJECTION.OBJECTS)),
                parseList(r.get(SEARCH_PROJECTION.BRANDS)),
                parseList(r.get(SEARCH_PROJECTION.PEOPLE)),
                r.get(SEARCH_PROJECTION.CLASSIFICATION),
                r.get(SEARCH_PROJECTION.LICENSE),
                r.get(SEARCH_PROJECTION.PUBLISH_STATUS),
                r.get(SEARCH_PROJECTION.SEARCH_TEXT), score);
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PREFIX = "json.v1:";

    // Legacy comma-delimited data is ambiguous. Require an authoritative rebuild.
    private static boolean current(Record row) {
        var t = SEARCH_PROJECTION;
        return List.of(t.SCENE_LABELS, t.OBJECTS, t.BRANDS, t.PEOPLE).stream()
                .allMatch(field -> row.get(field) != null && row.get(field).startsWith(PREFIX));
    }

    private static String encode(List<String> values) {
        try {
            return PREFIX + JSON.writeValueAsString(values);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid search labels", invalid);
        }
    }

    private static List<String> parseList(String text) {
        try {
            return JSON.readValue(text.substring(PREFIX.length()),
                    new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid projection payload", invalid);
        }
    }
}
