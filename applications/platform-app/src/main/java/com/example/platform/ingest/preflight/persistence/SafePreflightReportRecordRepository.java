package com.example.platform.ingest.preflight.persistence;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.media.tables.IngestPreflightSafeReportRecords.INGEST_PREFLIGHT_SAFE_REPORT_RECORDS;


@Repository
public class SafePreflightReportRecordRepository {

    private final DSLContext dsl;

    public SafePreflightReportRecordRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    private static org.jooq.Condition scope(String tenantId, String projectId) {
        var t = INGEST_PREFLIGHT_SAFE_REPORT_RECORDS;
        return t.TENANT_ID.eq(tenantId).and(t.PROJECT_ID.eq(projectId))
                .and(t.ACCESS_SCOPE.eq("DEV_ONLY")).and(t.PERSISTENCE_MODE.eq("DEV_PREVIEW_EPHEMERAL_ONLY"))
                .and(t.DELETED_AT.isNull());
    }

    private static org.jooq.Condition visible(String tenantId, String projectId) {
        var t = INGEST_PREFLIGHT_SAFE_REPORT_RECORDS;
        return scope(tenantId, projectId).and(t.LIFECYCLE_STATE.in("RECORDED", "REDACTED"))
                .and(t.EXPIRED_AT.isNull()).and(t.EXPIRES_AT.gt(LocalDateTime.now(ZoneOffset.UTC)));
    }

    public List<SafePreflightReportRecord> findVisible(String tenantId, String projectId, String productId) {
        var t = INGEST_PREFLIGHT_SAFE_REPORT_RECORDS;
        var condition = visible(tenantId, projectId);
        if (productId != null) condition = condition.and(t.RAW_MEDIA_PRODUCT_ID.eq(productId));
        return dsl.selectFrom(t).where(condition).orderBy(t.CREATED_AT.desc(), t.ID.desc()).fetch(this::mapRecord);
    }

    public Optional<SafePreflightReportRecord> findByIdAndTenantProject(Long id, String tenantId, String projectId) {
        var t = INGEST_PREFLIGHT_SAFE_REPORT_RECORDS;
        return dsl.selectFrom(t).where(visible(tenantId, projectId)).and(t.ID.eq(id)).fetchOptional(this::mapRecord);
    }

    public record ExpiredReports(long count, Instant oldest, Instant newest) {}

    public ExpiredReports expiredReports(String tenantId, String projectId, Instant now) {
        var t = INGEST_PREFLIGHT_SAFE_REPORT_RECORDS;
        var row = dsl.select(org.jooq.impl.DSL.count(), org.jooq.impl.DSL.min(t.EXPIRES_AT),
                        org.jooq.impl.DSL.max(t.EXPIRES_AT))
                .from(t).where(scope(tenantId, projectId))
                .and(t.EXPIRES_AT.le(LocalDateTime.ofInstant(now, ZoneOffset.UTC)))
                .and(t.RETENTION_DAYS.between(1, 7))
                .and(t.LIFECYCLE_STATE.in("RECORDED", "EXPIRED")).fetchSingle();
        return new ExpiredReports(row.value1(), utc(row.value2()), utc(row.value3()));
    }

    private static Instant utc(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private SafePreflightReportRecord mapRecord(Record r) {
        return new SafePreflightReportRecord(
            r.get("id", Long.class),
            r.get("tenant_id", String.class),
            r.get("project_id", String.class),
            r.get("raw_media_product_id", String.class),
            r.get("upload_attempt_id", String.class),
            utc(r.get("created_at", LocalDateTime.class)),
            utc(r.get("expires_at", LocalDateTime.class)),
            r.get("lifecycle_state", String.class),
            r.get("persistence_mode", String.class),
            r.get("access_scope", String.class),
            r.get("retention_days", Integer.class),
            r.get("report_only_mode", Boolean.class),
            r.get("fail_open", Boolean.class),
            r.get("overall_decision", String.class),
            r.get("warning_count", Integer.class),
            r.get("finding_count", Integer.class),
            r.get("reject_candidate_count", Integer.class),
            r.get("declared_mime", String.class),
            r.get("detected_mime", String.class),
            r.get("mime_mismatch", Boolean.class),
            r.get("content_type_confidence", Double.class),
            r.get("duration_ms", Long.class),
            r.get("width", Integer.class),
            r.get("height", Integer.class),
            r.get("container_format", String.class),
            r.get("video_codec", String.class),
            r.get("audio_codec", String.class),
            r.get("has_video", Boolean.class),
            r.get("has_audio", Boolean.class),
            r.get("tika_detector_success", Boolean.class),
            r.get("ffprobe_detector_success", Boolean.class),
            r.get("detector_warning_codes", String.class),
            r.get("policy_profile", String.class),
            r.get("policy_mode", String.class),
            r.get("policy_decision", String.class),
            r.get("policy_finding_count", Integer.class),
            r.get("policy_reject_candidate_count", Integer.class),
            r.get("policy_user_safe_message_codes", String.class),
            r.get("policy_finding_codes", String.class),
            r.get("upload_continues", Boolean.class),
            r.get("blocking", Boolean.class),
            utc(r.get("redacted_at", LocalDateTime.class)),
            utc(r.get("expired_at", LocalDateTime.class)),
            utc(r.get("deleted_at", LocalDateTime.class)),
            r.get("schema_version", Integer.class)
        );
    }
}
