package com.example.platform.render.infrastructure;

import com.example.platform.render.domain.RenderJobKey;
import com.example.platform.render.domain.RenderJobKey.*;
import org.jooq.impl.DSL;
import com.example.platform.render.api.GraphRenderLifecycle.PreparationStage;
import com.example.platform.render.domain.RenderJobStatus;

import com.example.platform.render.app.dto.RenderJobResponse;
import com.example.platform.render.app.dto.RenderJobResult;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.render.api.request.RenderInitiator;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.render.tables.RenderJob.RENDER_JOB;
import static com.example.platform.typedschema.jooq.generated.render.tables.RenderGraphExecution.RENDER_GRAPH_EXECUTION;
import static com.example.platform.typedschema.jooq.generated.render.tables.RenderJobStatusHistory.RENDER_JOB_STATUS_HISTORY;

@Repository
@org.springframework.modulith.NamedInterface("infrastructure")
public class RenderJobRepository {

    private final DSLContext dsl;

    public RenderJobRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void create(RenderJobKey key,
            String timelineSnapshotId, String profile, RenderJobStatus status,
            RenderInitiator initiator, OffsetDateTime createdAt) {
        requireInitiatorTenant(key.tenant().value(), initiator);
        dsl.insertInto(RENDER_JOB)
                .columns(RENDER_JOB.ID, RENDER_JOB.PROJECT_ID, RENDER_JOB.TENANT_ID,
                        RENDER_JOB.TIMELINE_SNAPSHOT_ID, RENDER_JOB.PROFILE,
                        RENDER_JOB.STATUS, RENDER_JOB.INITIATOR_TYPE, RENDER_JOB.INITIATOR_ID,
                        RENDER_JOB.INITIATOR_TENANT_ID, RENDER_JOB.CREATED_AT)
                .values(key.job().value(), key.project().value(), key.tenant().value(),
                        timelineSnapshotId, profile, status.name(), initiator.actorType().name(),
                        initiator.actorId(), initiator.tenantId(), createdAt.toLocalDateTime())
                .execute();
    }

    public Optional<RenderJobKey> findKey(String jobId) {
        return dsl.select(RENDER_JOB.TENANT_ID, RENDER_JOB.PROJECT_ID, RENDER_JOB.ID)
                .from(RENDER_JOB).where(RENDER_JOB.ID.eq(jobId))
                .fetchOptional(row -> new RenderJobKey(new Tenant(row.value1()),
                        new Project(row.value2()), new Job(row.value3())));
    }

    public Optional<RenderJobResponse> findById(String jobId) {
        Record record = dsl.select(RENDER_JOB.ID, RENDER_JOB.PROJECT_ID,
                        RENDER_JOB.TENANT_ID,
                        RENDER_JOB.TIMELINE_SNAPSHOT_ID, RENDER_JOB.PROFILE,
                        RENDER_JOB.STATUS)
                .from(RENDER_JOB)
                .where(RENDER_JOB.ID.eq(jobId))
                .fetchOne();
        if (record == null) return Optional.empty();
        return Optional.of(mapToResponse(record));
    }

    public Optional<RenderJobResponse> findByIdAndProjectAndTenant(String jobId, String projectId, String tenantId) {
        Record record = dsl.select(RENDER_JOB.ID, RENDER_JOB.PROJECT_ID,
                        RENDER_JOB.TENANT_ID,
                        RENDER_JOB.TIMELINE_SNAPSHOT_ID, RENDER_JOB.PROFILE,
                        RENDER_JOB.STATUS)
                .from(RENDER_JOB)
                .where(RENDER_JOB.ID.eq(jobId))
                .and(RENDER_JOB.PROJECT_ID.eq(projectId))
                .and(RENDER_JOB.TENANT_ID.eq(tenantId))
                .fetchOne();
        if (record == null) return Optional.empty();
        return Optional.of(mapToResponse(record));
    }

    /** Preparation can fail before an execution exists. Read the job and its matching attempt together. */
    public Optional<RenderJobResult> findResult(String tenant, String project, String job) {
        var execution = RENDER_GRAPH_EXECUTION;
        var history = RENDER_JOB_STATUS_HISTORY;
        // A graph can terminate before an attempt is created. Never guess among several old terminals.
        org.jooq.Field<String> terminalCode = DSL.select(DSL.max(history.ERROR_CODE)).from(history)
                .where(history.JOB_ID.eq(RENDER_JOB.ID), history.TO_STATUS.eq(RENDER_JOB.STATUS),
                        history.TO_STATUS.in("FAILED", "CANCELLED"))
                .having(DSL.count().eq(1)).asField("terminal_code");
        return dsl.select(RENDER_JOB.ID, RENDER_JOB.PROJECT_ID, RENDER_JOB.TIMELINE_REVISION_ID,
                        RENDER_JOB.STATUS, RENDER_JOB.ERROR_MESSAGE, execution.ATTEMPT_ID,
                        execution.GENERATION, execution.FINAL_ARTIFACT_ID, execution.FAILURE_CODE, terminalCode)
                .from(RENDER_JOB)
                .leftJoin(execution).on(execution.JOB_ID.eq(RENDER_JOB.ID),
                        execution.PROJECT_ID.eq(RENDER_JOB.PROJECT_ID), execution.TENANT_ID.eq(RENDER_JOB.TENANT_ID))
                .where(scoped(tenant, job), RENDER_JOB.PROJECT_ID.eq(project))
                .fetchOptional(row -> {
                    String status = row.get(RENDER_JOB.STATUS);
                    String attempt = row.get(execution.ATTEMPT_ID);
                    return new RenderJobResult(row.get(RENDER_JOB.ID), row.get(RENDER_JOB.PROJECT_ID),
                            row.get(RENDER_JOB.TIMELINE_REVISION_ID), status, attempt, row.get(execution.GENERATION),
                            "COMPLETED".equals(status) ? row.get(execution.FINAL_ARTIFACT_ID) : null,
                            publicFailure(status, attempt == null ? row.get(terminalCode) : row.get(execution.FAILURE_CODE),
                                    attempt == null ? row.get(RENDER_JOB.ERROR_MESSAGE) : null));
                });
    }

    private static String publicFailure(String status, String code, String message) {
        if ("FAILED".equals(status) && message != null) {
            for (var stage : PreparationStage.values()) {
                String prefix = "GRAPH_PREPARATION_" + stage.name();
                if (message.equals(prefix + "_FAILED") || message.equals(prefix + "_TIMEOUT")) return message;
            }
        }
        if (code == null || !("FAILED".equals(status) || "CANCELLED".equals(status))) return null;
        return switch (code) {
            case "GRAPH_CANCELLED", "GRAPH_EXECUTION_FAILED",
                 "CAPACITY_WAIT_EXPIRED", "NO_ELIGIBLE_EXECUTION_CAPACITY" -> code;
            default -> null;
        };
    }

    public List<RenderJobResponse> listByProjectAndTenant(String projectId, String tenantId) {
        return dsl.select(RENDER_JOB.ID, RENDER_JOB.PROJECT_ID,
                        RENDER_JOB.TIMELINE_SNAPSHOT_ID, RENDER_JOB.PROFILE,
                        RENDER_JOB.STATUS)
                .from(RENDER_JOB)
                .where(RENDER_JOB.TENANT_ID.eq(tenantId))
                .and(RENDER_JOB.PROJECT_ID.eq(projectId))
                .fetch(r -> mapToResponse(r));
    }

    public Record requireScopedJobForUpdate(String tenantId,String jobId) {
        return dsl.selectFrom(RENDER_JOB)
                .where(RENDER_JOB.TENANT_ID.eq(tenantId), RENDER_JOB.ID.eq(jobId))
                .forUpdate().fetchOptional()
                .orElseThrow(() -> new IllegalArgumentException("Render job not found for tenant"));
    }

    private static org.jooq.Condition scoped(String tenant, String job) {
        return RENDER_JOB.TENANT_ID.eq(tenant).and(RENDER_JOB.ID.eq(job));
    }

    public void markGraphPreparation(String tenantId, String jobId) {
        // Measure the deadline from the database wall clock, not the JVM or transaction start.
        if (dsl.update(RENDER_JOB).set(RENDER_JOB.GRAPH_PREPARATION_STAGE, PreparationStage.INPUTS.name())
                .set(RENDER_JOB.GRAPH_PREPARATION_DEADLINE,
                        DSL.field("clock_timestamp() + interval '10 minutes'", java.time.Instant.class))
                .where(scoped(tenantId, jobId), RENDER_JOB.STATUS.eq(RenderJobStatus.QUEUED.name()),
                        RENDER_JOB.GRAPH_PREPARATION_STAGE.isNull()).execute() != 1)
            throw new IllegalStateException("graph preparation could not be recorded");
    }

    public void graphPreparationStage(String tenantId, String jobId, PreparationStage stage) {
        if (dsl.update(RENDER_JOB).set(RENDER_JOB.GRAPH_PREPARATION_STAGE, stage.name())
                .where(scoped(tenantId, jobId), RENDER_JOB.STATUS.eq(RenderJobStatus.QUEUED.name()),
                        RENDER_JOB.GRAPH_PREPARATION_DEADLINE.isNotNull()).execute() != 1)
            throw new IllegalStateException("graph preparation no longer current");
    }

    public void closeGraphPreparation(String tenantId, String jobId, String failureCode) {
        dsl.update(RENDER_JOB).setNull(RENDER_JOB.GRAPH_PREPARATION_STAGE)
                .setNull(RENDER_JOB.GRAPH_PREPARATION_DEADLINE)
                .set(RENDER_JOB.ERROR_MESSAGE, failureCode).where(scoped(tenantId, jobId)).execute();
    }

    public int compareAndSetStatus(RenderJobKey key,
                                   RenderJobStatus from, RenderJobStatus to) {
        return dsl.update(RENDER_JOB).set(RENDER_JOB.STATUS, to.name())
                .set(RENDER_JOB.UPDATED_AT, java.time.Instant.now())
                .where(scoped(key),
                        RENDER_JOB.STATUS.eq(from.name())).execute();
    }

    public Optional<String> findTenantIdById(String jobId) {
        Record record = dsl.select(RENDER_JOB.TENANT_ID)
                .from(RENDER_JOB)
                .where(RENDER_JOB.ID.eq(jobId))
                .fetchOne();
        if (record == null) return Optional.empty();
        return Optional.ofNullable(record.get(RENDER_JOB.TENANT_ID));
    }

    public Record requireJobRecord(String jobId) {
        Record job = dsl.select(RENDER_JOB.ID, RENDER_JOB.PROJECT_ID, RENDER_JOB.TENANT_ID,
                        RENDER_JOB.PROFILE, RENDER_JOB.TIMELINE_SNAPSHOT_ID,
                        RENDER_JOB.STATUS, RENDER_JOB.ERROR_MESSAGE,
                        RENDER_JOB.INITIATOR_TYPE, RENDER_JOB.INITIATOR_ID, RENDER_JOB.INITIATOR_TENANT_ID)
                .from(RENDER_JOB)
                .where(RENDER_JOB.ID.eq(jobId))
                .fetchOne();
        if (job == null) {
            throw new IllegalArgumentException("Render job not found: " + jobId);
        }
        return job;
    }

    private static org.jooq.Condition scoped(RenderJobKey key) {
        return scoped(key.tenant().value(), key.job().value()).and(RENDER_JOB.PROJECT_ID.eq(key.project().value()));
    }

    public void pinIncrementalReference(RenderJobKey key, Job previous) {
        int n = dsl.update(RENDER_JOB).set(RENDER_JOB.INCREMENTAL_REFERENCE_JOB_ID, previous.value())
                .where(scoped(key),
                        RENDER_JOB.STATUS.eq(RenderJobStatus.QUEUED.name()),
                        RENDER_JOB.GRAPH_PREPARATION_STAGE.eq(PreparationStage.DISPATCH.name()),
                        RENDER_JOB.INCREMENTAL_REFERENCE_JOB_ID.isNull()).execute();
        if (n != 1) throw new IllegalStateException("Incremental reference already frozen or Job no longer preparing");
    }

    public void pinRevision(RenderJobKey key, String revisionId) {
        if (dsl.update(RENDER_JOB)
                .set(RENDER_JOB.TIMELINE_REVISION_ID, revisionId)
                .where(scoped(key), RENDER_JOB.TIMELINE_REVISION_ID.isNull())
                .execute() != 1) {
            throw new IllegalStateException("render job revision could not be pinned");
        }
    }

    private RenderJobResponse mapToResponse(Record record) {
        return new RenderJobResponse(
                record.get(RENDER_JOB.ID),
                record.get(RENDER_JOB.PROJECT_ID),
                record.get(RENDER_JOB.TIMELINE_SNAPSHOT_ID),
                record.get(RENDER_JOB.PROFILE),
                record.get(RENDER_JOB.STATUS)
        );
    }

    public static RenderInitiator initiatorFrom(Record record) {
        return RenderInitiator.restore(
                ActorType.valueOf(record.get(RENDER_JOB.INITIATOR_TYPE)),
                record.get(RENDER_JOB.INITIATOR_ID),
                record.get(RENDER_JOB.INITIATOR_TENANT_ID));
    }

    private static void requireInitiatorTenant(String tenantId, RenderInitiator initiator) {
        if (initiator == null) {
            throw new NullPointerException("initiator must not be null");
        }
        if (!tenantId.equals(initiator.tenantId())) {
            throw new IllegalArgumentException("Render initiator tenant does not match request tenant");
        }
    }

    // === Metrics Queries ===

}
