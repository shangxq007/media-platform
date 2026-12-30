package com.example.platform.render.app;

import static com.example.platform.typedschema.jooq.generated.render.tables.RenderJob.RENDER_JOB;

import com.example.platform.render.api.GraphRenderLifecycle.PreparationStage;
import com.example.platform.render.api.event.RenderFailureReason;
import com.example.platform.render.api.event.RenderJobFailedEvent;
import com.example.platform.render.api.event.RenderLifecycleEvents;
import com.example.platform.render.domain.RenderJobStatus;
import com.example.platform.render.infrastructure.GraphRenderExecutionRepository;
import com.example.platform.render.infrastructure.RenderJobRepository;
import java.time.Instant;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recover abandoned preparation only. Temporal and Execution own dispatched
 * attempts, including lease loss, retry and hard execution timeouts. Neither
 * age nor a restart proves that an execution has lost its fence.
 */
@Service
public class StaleRenderJobCompensationService {
    private final DSLContext dsl;
    private final RenderJobRepository jobs;
    private final GraphRenderExecutionRepository executions;
    private final RenderStateTransitions transitions;
    private final RenderLifecycleEvents events;

    public StaleRenderJobCompensationService(DSLContext dsl, RenderJobRepository jobs,
            GraphRenderExecutionRepository executions, RenderStateTransitions transitions,
            RenderLifecycleEvents events) {
        this.dsl = dsl;
        this.jobs = jobs;
        this.executions = executions;
        this.transitions = transitions;
        this.events = events;
    }

    @Transactional
    public int compensate() {
        // begin() serializes graph installation with the very same scoped row
        // lock. Never expire a replacement attempt or a dispatched graph.
        var expired = dsl.select(RENDER_JOB.TENANT_ID, RENDER_JOB.PROJECT_ID, RENDER_JOB.ID,
                        RENDER_JOB.GRAPH_PREPARATION_STAGE, RENDER_JOB.INITIATOR_TYPE,
                        RENDER_JOB.INITIATOR_ID, RENDER_JOB.INITIATOR_TENANT_ID)
                .from(RENDER_JOB)
                .where(RENDER_JOB.STATUS.eq(RenderJobStatus.QUEUED.name()),
                        RENDER_JOB.INITIATOR_TENANT_ID.eq(RENDER_JOB.TENANT_ID),
                        RENDER_JOB.GRAPH_PREPARATION_STAGE.isNotNull(),
                        RENDER_JOB.GRAPH_PREPARATION_DEADLINE.le(DSL.field("clock_timestamp()", Instant.class)))
                .forUpdate().skipLocked().fetch();
        int recovered = 0;
        for (var job : expired) {
            String tenant = job.get(RENDER_JOB.TENANT_ID);
            String project = job.get(RENDER_JOB.PROJECT_ID);
            String id = job.get(RENDER_JOB.ID);
            if (executions.find(tenant, project, id).isPresent()) continue;
            var stage = PreparationStage.valueOf(job.get(RENDER_JOB.GRAPH_PREPARATION_STAGE));
            String code = "GRAPH_PREPARATION_" + stage.name() + "_TIMEOUT";
            transitions.transition(id, project, RenderJobStatus.QUEUED, RenderJobStatus.FAILED, code);
            jobs.closeGraphPreparation(tenant, id, code);
            events.publishEvent(new RenderJobFailedEvent(id, project, RenderFailureReason.STALE_TIMEOUT,
                    Instant.now(), RenderJobRepository.initiatorFrom(job), RenderJobStatus.FAILED));
            recovered++;
        }
        return recovered;
    }
}
