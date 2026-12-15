package com.example.platform.render.api;

import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.render.api.event.RenderLifecycleEvents;
import com.example.platform.render.app.event.RenderLifecyclePublisher;
import static com.example.platform.typedschema.jooq.generated.render.tables.RenderJob.RENDER_JOB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.render.app.RenderAcceptanceContextService;
import com.example.platform.render.app.RenderJobService;
import com.example.platform.render.app.RenderJobStatusHistoryRepository;
import com.example.platform.render.infrastructure.RenderJobRepository;
import org.jooq.DSLContext;

public final class RenderTransactions {
    private RenderTransactions() {}
    public static RenderLifecycleEvents events(OutboxEventService outbox) {
        return new RenderLifecyclePublisher(outbox);
    }

    public static RenderJobService planningJobs(DSLContext dsl) {
        return new RenderJobService(
                new RenderJobRepository(dsl),

                mock(RenderLifecycleEvents.class),
                new RenderJobStatusHistoryRepository(dsl),
                null,
                mock(ProjectReadQuery.class),
                mock(CanonicalActorResolver.class),
                mock(AuthorizationDecisionPort.class),
                mock(RenderAcceptanceContextService.class));
    }

    public static void assertQueued(DSLContext dsl, String id, String project, String tenant) {
        var row = dsl.select(RENDER_JOB.PROJECT_ID, RENDER_JOB.TENANT_ID, RENDER_JOB.STATUS)
                .from(RENDER_JOB).where(RENDER_JOB.ID.eq(id)).fetchOne();
        assertThat(row).isNotNull();
        assertThat(row.get(RENDER_JOB.PROJECT_ID)).isEqualTo(project);
        assertThat(row.get(RENDER_JOB.TENANT_ID)).isEqualTo(tenant);
        assertThat(row.get(RENDER_JOB.STATUS)).isEqualTo("QUEUED");
    }

    public static void installMetadata(org.springframework.context.annotation.AnnotationConfigApplicationContext context) {
        context.registerBean(com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository.class);
        var definition = new org.springframework.beans.factory.support.RootBeanDefinition(
                com.example.platform.render.app.asset.AssetSemanticMetadataService.class);
        definition.setInstanceSupplier(() -> new com.example.platform.render.app.asset.AssetSemanticMetadataService(
                context.getBean(com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository.class),
                context.getBean(com.example.platform.artifact.api.event.ArtifactMetadataEventPublisher.class),
                context.getBean(com.example.platform.render.app.asset.AssetRegistryService.class)));
        context.registerBeanDefinition("assetSemanticMetadataService", definition);
    }
}
