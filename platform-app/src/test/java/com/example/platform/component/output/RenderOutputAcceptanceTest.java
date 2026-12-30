package com.example.platform.component.output;

import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.storage.api.*;
import com.example.platform.storage.api.StorageObjectIssuance.*;
import com.example.platform.storage.app.*;
import com.example.platform.storage.app.identity.*;
import com.example.platform.storage.domain.*;
import com.example.platform.storage.domain.identity.*;
import com.example.platform.artifact.app.*;
import com.example.platform.artifact.domain.*;
import com.example.platform.artifact.contract.*;
import com.example.platform.artifact.contract.ArtifactScope;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.entitlement.api.commercial.QuotaConsumptionRequest;
import com.example.platform.entitlement.app.QuotaFixture;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.render.infrastructure.RenderJobRepository;
import com.example.platform.render.app.*;
import com.example.platform.render.app.event.*;
import com.example.platform.render.api.event.*;
import com.example.platform.outbox.app.*;
import com.example.platform.audit.app.*;
import com.example.platform.render.api.request.RenderInitiator;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.entitlement.api.commercial.QuotaConsumptionPort;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Storage recovery, owner facts and project-scoped source recovery, retained after legacy Render retirement. */
class RenderOutputAcceptanceTest extends PostgresTestContainerSupport {
    static final String SCHEMA=isolatedSchemaName();
    static AnnotationConfigApplicationContext context;
    static Path root;
    static JdbcTemplate jdbc;
    static BlobStorage backend;
    static StorageOutputPort output;
    static StoragePlacementQuery placements;
    static TransactionTemplate tx;
    static DataSource admin;
    static OutboxEventService rawOutbox;
    static OutboxEventDispatcher dispatcher;
    @EnableTransactionManagement(proxyTargetClass=true) static class Transactions {}
    @BeforeAll static void setup() throws Exception {
        root=Files.createTempDirectory("ep04-output-");
        admin=createDataSource();
        new JdbcTemplate(admin).execute("create schema "+SCHEMA);
        Flyway.configure().dataSource(jdbcUrl(),username(),password()).locations("classpath:db/migration")
            .schemas("public").defaultSchema("public").load().migrate();
        var ds=new DriverManagerDataSource(jdbcUrl()+(jdbcUrl().contains("?")?"&":"?")+"currentSchema="+SCHEMA,username(),password());
        var manager=new DataSourceTransactionManager(ds); tx=new TransactionTemplate(manager);
        jdbc=new JdbcTemplate(ds);
        context=new AnnotationConfigApplicationContext(); context.register(Transactions.class);
        context.registerBean("transactionManager",DataSourceTransactionManager.class,()->manager);
        context.registerBean(JdbcTemplate.class,()->jdbc);
        context.registerBean(DSLContext.class,()->DSL.using(new TransactionAwareDataSourceProxy(ds),SQLDialect.POSTGRES,new org.jooq.conf.Settings()));
        context.registerBean(Clock.class,Clock::systemUTC);
        backend = com.example.platform.storage.OutputRecoveryFixture.install(context, root);
        context.registerBean(OutboxEventRouter.class,()->new OutboxEventRouter(List.of(new RenderOutboxEvents(),new com.example.platform.artifact.api.event.ArtifactOutboxEvents(),new com.example.platform.audit.api.event.AuditOutboxEvents())));
        context.registerBean(PostgresNotificationService.class);
        context.registerBean(OutboxEventService.class,()->{
            rawOutbox=spy(new OutboxEventService(context.getBean(DSLContext.class),3,context.getBean(PostgresNotificationService.class),context.getBean(OutboxEventRouter.class)));return rawOutbox;});
        context.registerBean(AuditService.class,()->new AuditService(context.getBean(DSLContext.class),null));
        context.registerBean(AuditEventHandler.class);
        com.example.platform.notification.ReviewNotificationFixture.install(context);
        context.registerBean(OutboxEventDispatcher.class,()->new OutboxEventDispatcher(context.getBean(OutboxEventService.class),context,context.getBean(OutboxEventRouter.class),3,new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
        context.registerBean(com.example.platform.artifact.api.event.ArtifactMetadataEventPublisher.class);
        context.registerBean(com.example.platform.artifact.app.ArtifactCatalogRepository.class);
        context.registerBean(com.example.platform.artifact.app.ArtifactRelationRepository.class);
        context.registerBean(com.example.platform.artifact.app.ArtifactCatalogService.class);
        com.example.platform.render.api.RenderTransactions.installMetadata(context);
        context.registerBean(com.example.platform.outbox.coordination.PlatformJobRepository.class);
        context.registerBean(com.example.platform.outbox.coordination.PlatformTaskRepository.class);
        context.registerBean(com.example.platform.outbox.coordination.PlatformCoordinationService.class);
        context.registerBean(com.example.platform.render.app.asset.AssetSearchConsumer.class);
        context.refresh();
        jdbc.update("insert into identity.tenant(id,name,created_at) values ('ep04-tenant','test',now())");
        jdbc.update("insert into identity.project(id,tenant_id,name,created_at) values ('project','ep04-tenant','test',now())");
        dispatcher=context.getBean(OutboxEventDispatcher.class);
        output=context.getBean(StorageOutputPort.class); placements=context.getBean(StoragePlacementQuery.class);
    }
    @BeforeEach void tenant(){TenantContext.set("ep04-tenant");reset(backend);reset(rawOutbox);
    }
    @AfterAll static void close() throws Exception {
        if(context!=null)context.close();
        if(admin!=null){new JdbcTemplate(admin).execute("drop schema "+SCHEMA+" restrict");closeDataSource(admin);}
        if(root!=null)try(var files=Files.walk(root)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
    }

    @AfterEach void clear(){TenantContext.clear();}

    String file(String name) throws Exception {
        try(var source=getClass().getResourceAsStream("/render-output-fixture.mp4")){
            java.util.Objects.requireNonNull(source,"deterministic media fixture");
            Files.copy(source,root.resolve(name));
        }return name;
    }

    StorageOutputPort.OutputCommand command(String key,String path){return new StorageOutputPort.OutputCommand(new StorageOwnershipScope("ep04-tenant","project"),new IssuanceIdempotencyKey(key),path,"video/mp4");}

    long count(String table){return jdbc.queryForObject("select count(*) from "+table,Long.class);}

    long jobEvents(String job){return jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?",Long.class,job);}

    Record decodeFact(String type,String aggregate) {
        var row=jdbc.queryForMap("select * from infrastructure.outbox_events where event_type=? and aggregate_id=? order by created_at desc limit 1",type,aggregate);
        return context.getBean(OutboxEventRouter.class).decode(type,((Number)row.get("event_version")).intValue(),(String)row.get("aggregate_type"),aggregate,(String)row.get("payload")).payload();
    }

    byte[] previewBytes() throws Exception {
        try(var input=getClass().getResourceAsStream("/render-output-fixture.mp4")){return Objects.requireNonNull(input).readAllBytes();}
    }

    private static final StorageOwnershipScope PROJECT = new StorageOwnershipScope("ep04-tenant", "project");

    private StorageOutputPort.WrittenOutput source(String key, byte[] bytes) {
        return context.getBean(StorageSourceUploadPort.class).writeSource(PROJECT,
                new IssuanceIdempotencyKey(key), new java.io.ByteArrayInputStream(bytes), bytes.length, "video/mp4");
    }

    @Test void originalReceiptReplayDoesNotOverrideCurrentStorageQuarantine() throws Exception {
        var c=command("quarantine-key",file("quarantine.mp4"));var original=output.write(c).issuance();
        jdbc.update("update storage.storage_object_placement set placement_state='QUARANTINED' where object_id=?",original.objectId().value());
        assertEquals(original,placements.find(c.owner(),c.key()).orElseThrow());
        assertThrows(IllegalStateException.class,()->placements.read(c.owner(),c.key()));
        assertThrows(IllegalArgumentException.class,()->placements.read(c.owner(),original.objectId(),original.placement().replicaId()));
    }

    @Test void changedInputRetryCannotOverwriteAcceptedOutput() throws Exception {
        String path=file("changed.mp4"); var c=command("changed-key",path);var accepted=output.write(c);
        byte[] original=placements.read(c.owner(),c.key());Files.writeString(root.resolve(path),"changed bytes");
        assertThrows(RuntimeException.class,()->output.write(c));
        assertArrayEquals(original,placements.read(c.owner(),c.key()));assertEquals(accepted.issuance(),placements.find(c.owner(),c.key()).orElseThrow());
        verify(backend,times(1)).put(any());
    }

    @Test void partialWriteHasNoReceiptAndRetryUsesSameIntent() throws Exception {
        String path=file("partial.mp4");var c=command("partial-key",path);
        doAnswer(i->{backend.getClass();throw new IllegalStateException("backend unavailable");}).when(backend).put(any());
        assertThrows(IllegalStateException.class,()->output.write(c));assertTrue(placements.find(c.owner(),c.key()).isEmpty());
        String object=jdbc.queryForObject("select object_id from storage.storage_write_intent where issuance_idempotency_key=?",String.class,c.key().value());
        reset(backend);var result=output.write(c);assertEquals(object,result.issuance().objectId().value());
    }

    @Test void corruptReadbackCannotIssueReceiptOrCommitArtifact() throws Exception {
        String path=file("corrupt.mp4"); var c=command("corrupt-key",path);
        doReturn(Optional.empty(), Optional.of(new java.io.ByteArrayInputStream(new byte[]{1,2,3})))
                .when(backend).open(anyString(),anyString());
        assertThrows(IllegalStateException.class,()->output.write(c));assertTrue(placements.find(c.owner(),c.key()).isEmpty());
        verify(backend).put(any());
        reset(backend);
        assertNotNull(output.write(c));
        verify(backend,never()).put(any());
    }

    @Test void missingEmptyTraversalAndSymlinkSourceRejectedBeforeWrite() throws Exception {
        assertThrows(RuntimeException.class,()->output.write(command("missing","missing.mp4")));
        Files.write(root.resolve("empty.mp4"),new byte[0]);assertThrows(RuntimeException.class,()->output.write(command("empty","empty.mp4")));
        assertThrows(RuntimeException.class,()->output.write(command("escape","../escape.mp4")));
        Path outside=Files.createTempFile("ep04-outside-",".mp4");try{Files.createSymbolicLink(root.resolve("link.mp4"),outside);
            assertThrows(RuntimeException.class,()->output.write(command("link","link.mp4")));}finally{Files.deleteIfExists(outside);}
        verify(backend,never()).put(any());
    }

    @Test void enrichmentUpdateAppendRollbackAndDuplicateSearchIntentUseActualScope() throws Exception {
        var service=context.getBean(com.example.platform.render.app.asset.AssetSemanticMetadataService.class);
        String digest = "a".repeat(64);
        String tenant = "ep04-tenant";
        String id = "metadata-fact";
        jdbc.update("insert into artifacts.artifact(id,tenant_id,project_id,workspace_id,content_digest,byte_length,media_type,artifact_kind,state,schema_version,created_at)"
                + " values (?,?,'project','project',?,1,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())", id, tenant, digest);
        var before = AssetSemanticMetadata.empty(id, digest);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        jdbc.update("insert into render.asset_semantic_metadata(artifact_id,asset_version,status,semantic_json,created_at) values (?,?,'PENDING',?,now())",
                id, digest, json.writeValueAsString(before));
        var capability = SemanticCapability.ASR;
        assertThrows(IllegalArgumentException.class,
                () -> service.evaluate(tenant, "project", id, "b".repeat(64), capability));
        assertEquals("CAPABILITY_UNAVAILABLE", assertThrows(IllegalStateException.class,
                () -> service.evaluate(tenant, "project", id, digest, capability)).getMessage());
        assertEquals(0, jobEvents(id));
        var provider = mock(SemanticMetadataProvider.class);
        when(provider.providerName()).thenReturn("fixture");
        when(provider.capability()).thenReturn(capability);
        var request = SemanticMetadataRequest.of(id, digest, "VIDEO", null);
        when(provider.supports(request)).thenReturn(true);
        var updated = new AssetSemanticMetadata(id, digest, AssetSemanticMetadata.EnrichmentStatus.COMPLETE,
                "en", List.of(Transcript.of("fixture", "en", "spoken fixture", 1, List.of())),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), before.createdAt(), Instant.now());
        when(provider.analyze(request)).thenReturn(SemanticMetadataResult.success(updated, "fixture"));
        context.getBean(com.example.platform.render.app.asset.SemanticMetadataProviderRegistry.class).register(provider);
        var observation = service.evaluate(tenant, "project", id, digest, capability);
        jdbc.update("update render.asset_semantic_metadata set asset_version=? where artifact_id=?", "b".repeat(64), id);
        assertThrows(IllegalStateException.class, () -> service.completeEnrichment(observation));
        jdbc.update("update render.asset_semantic_metadata set asset_version=? where artifact_id=?", digest, id);
        doThrow(new IllegalStateException("metadata append unavailable")).when(rawOutbox).append(argThat(a->a.type()==com.example.platform.artifact.api.event.ArtifactOutboxEvents.ASSETENRICHEDEVENT));
        assertThrows(IllegalStateException.class,()->service.completeEnrichment(observation));assertEquals("PENDING", jdbc.queryForObject("select status from render.asset_semantic_metadata where artifact_id=?", String.class, id));assertEquals(0,jobEvents(before.assetId()));
        reset(rawOutbox);var fact=service.completeEnrichment(observation);
        assertEquals(digest, fact.assetVersion());
        verify(provider, times(1)).analyze(request);
        assertThrows(IllegalStateException.class, () -> service.completeEnrichment(observation));
        assertTrue(dispatcher.processOnce(eventIds(before.assetId()).getFirst()));
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            List<java.util.concurrent.Future<?>> futures=new ArrayList<>();
            for(int i=0;i<2;i++)futures.add(pool.submit(()->{TenantContext.set("ep04-tenant");try{context.publishEvent(fact);}finally{TenantContext.clear();}}));
            for(var future:futures)future.get(30,java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals(1L,jdbc.queryForObject("select count(*) from execution.platform_job where aggregate_id='metadata-fact'",Long.class));
        assertEquals(1L,jdbc.queryForObject("select count(*) from execution.platform_task t join execution.platform_job j on t.job_id=j.id where j.aggregate_id='metadata-fact'",Long.class));
        assertEquals("ep04-tenant",jdbc.queryForObject("select tenant_id from execution.platform_job where aggregate_id='metadata-fact'",String.class));
        assertEquals("project",jdbc.queryForObject("select project_id from execution.platform_job where aggregate_id='metadata-fact'",String.class));
        assertEquals(1L,jdbc.queryForObject("select count(*) from notification.notification_event where subject_id='metadata-fact'",Long.class));
        var jobId = jdbc.queryForObject("select id from execution.platform_job where aggregate_id=?", String.class, id);
        var job = context.getBean(com.example.platform.outbox.coordination.PlatformJobRepository.class)
                .findById(jobId).orElseThrow();
        var task = context.getBean(com.example.platform.outbox.coordination.PlatformTaskRepository.class)
                .listByJob(jobId).getFirst();
        var handler = context.getBean(com.example.platform.render.app.asset.SearchReindexTaskHandler.class);
        handler.execute(com.example.platform.outbox.coordination.TaskExecutionContext.of(job, task));
        assertEquals("spoken fixture", jdbc.queryForObject(
                "select transcript_text from analytics.search_projection where artifact_id=?", String.class, id));
        var index = context.getBean(com.example.platform.render.app.sources.ProjectSourceIndex.class);
        var source = new com.example.platform.render.app.sources.ProjectSourceIndex.Source(
                id, digest, "sample.mp4", "VIDEO", 1, List.of("garden"));
        var window = List.of(source);
        var missing = index.search(tenant, "project", window, "spoken", "VIDEO");
        assertEquals(1, missing.matches().size());
        assertEquals("MISSING_PROJECTION", missing.coverage().name());
        index.index(tenant, "project", source);
        var indexed = index.search(tenant, "project", window, "spoken", "VIDEO");
        assertEquals("INDEXED", indexed.coverage().name());
        assertEquals(missing.matches(), indexed.matches());
        assertTrue(indexed.matches().getFirst().rank() > 0);
        assertEquals(1, index.search(tenant, "project", window, "sample", "").matches().size());
        assertTrue(index.search(tenant, "project", window, "spoken", "IMAGE").matches().isEmpty());
        assertTrue(index.search(tenant, "project", window, "transcriptId", "").matches().isEmpty());
        assertThrows(IllegalStateException.class, () -> index.search(tenant, "other", window, "spoken", ""));
        var altered = new com.example.platform.artifact.api.event.AssetEnrichedEvent(fact.factId(),
                new com.example.platform.artifact.api.event.AssetMetadataReference(tenant,id,"b".repeat(64),"project"),
                fact.assetType(),fact.enrichmentStatus(),fact.capabilities(),fact.updatedAt());
        assertThrows(IllegalArgumentException.class, () -> context.getBean(
                com.example.platform.render.app.asset.AssetSearchConsumer.class).onAssetEnriched(altered));
        var wrongType = new com.example.platform.artifact.api.event.AssetEnrichedEvent(fact.factId(), fact.reference(),
                "AUDIO", fact.enrichmentStatus(), fact.capabilities(), fact.updatedAt());
        assertThrows(IllegalArgumentException.class, () -> context.getBean(
                com.example.platform.render.app.asset.AssetSearchConsumer.class).onAssetEnriched(wrongType));
        assertEquals(1L, jdbc.queryForObject("select count(*) from execution.platform_job where aggregate_id=?", Long.class, id));
        assertThrows(IllegalArgumentException.class,()->service.evaluate("ep04-tenant","wrong-project",id,digest,capability));
        TenantContext.set("foreign");assertThrows(IllegalArgumentException.class,()->service.evaluate("foreign","project",id,digest,capability));TenantContext.set("ep04-tenant");
        jdbc.update("update render.asset_semantic_metadata set asset_version='v4' where artifact_id='metadata-fact'");
        assertThrows(IllegalStateException.class,()->service.completeEnrichment(observation));assertEquals(1,jobEvents(before.assetId()));
        TenantContext.set("foreign");assertThrows(RuntimeException.class,()->service.completeEnrichment(observation));
    }

    @Test void actualAnomalyObservationUsesAuditCatalogAndProductionDispatcher() {
        var service=new UsageAnomalyDetectionService(context.getBean(OutboxEventService.class));
        for(int i=0;i<11;i++)service.analyzeSubmission("ep04-tenant","anomaly-test","default","test");
        var row=jdbc.queryForMap("select * from infrastructure.outbox_events where event_type='audit.usage.anomaly.detected' order by created_at desc limit 1");
        var fact=assertInstanceOf(com.example.platform.audit.api.event.UsageAnomalyDetectedEvent.class,decodeFact("audit.usage.anomaly.detected",(String)row.get("aggregate_id")));
        assertEquals("ep04-tenant",fact.tenantId());assertEquals("anomaly-test",fact.userId());assertEquals("render_burst",fact.ruleType());
        assertTrue(dispatcher.processOnce((String)row.get("id")));assertFalse(dispatcher.processOnce((String)row.get("id")));
        assertNotNull(service.getRiskProfile("ep04-tenant","anomaly-test")); // Detector state is still process-local.
    }

    @Test void retiredOtherDomainDurableContractsAreDeadLetteredWithoutEffects() {
        long audits=count("policy.audit_records"),notifications=count("notification.notification_event");int n=0;
        for(String type:List.of("artifact.created","asset.enriched","render.delivery.completed","render.delivery.failed",
            "com.example.platform.shared.events.ArtifactCreatedEvent","com.example.platform.shared.events.AssetEnrichedEvent",
            "com.example.platform.shared.events.AssetRegisteredEvent","com.example.platform.shared.events.AssetMetadataUpdatedEvent",
            "com.example.platform.shared.events.RenderDeliveryCompletedEvent","com.example.platform.shared.events.RenderDeliveryFailedEvent",
            "com.example.platform.shared.events.UsageAnomalyDetectedEvent")) {
            String id="other-retired-"+n++;jdbc.update("insert into infrastructure.outbox_events(id,aggregate_type,aggregate_id,event_type,event_version,payload,status,retry_count,max_retries,created_at) values (?,'unused','unused',?,1,'{}','PENDING',0,3,now())",id,type);
            assertFalse(dispatcher.processOnce(id));assertEquals("DEAD_LETTER",jdbc.queryForObject("select status from infrastructure.outbox_events where id=?",String.class,id));
        }
        assertEquals(audits,count("policy.audit_records"));assertEquals(notifications,count("notification.notification_event"));
    }

    @Test void reindexIntentTransactionRollbackAndConflictingReplayAreExplicit() {
        var service=context.getBean(com.example.platform.outbox.coordination.PlatformCoordinationService.class);
        assertThrows(IllegalStateException.class,()->tx.execute(status->{
            service.createJobWithTaskOnce("intent-rollback",com.example.platform.outbox.coordination.JobType.SEARCH_REINDEX,"ASSET","intent-asset","ep04-tenant","project","{}","REINDEX",com.example.platform.sandbox.execution.TaskCapability.REINDEX);
            throw new IllegalStateException("consumer rollback");
        }));
        assertEquals(0L,jdbc.queryForObject("select count(*) from execution.platform_job where aggregate_id='intent-asset'",Long.class));
        var first=service.createJobWithTaskOnce("intent-rollback",com.example.platform.outbox.coordination.JobType.SEARCH_REINDEX,"ASSET","intent-asset","ep04-tenant","project","{}","REINDEX",com.example.platform.sandbox.execution.TaskCapability.REINDEX);
        var duplicate=service.createJobWithTaskOnce("intent-rollback",com.example.platform.outbox.coordination.JobType.SEARCH_REINDEX,"ASSET","intent-asset","ep04-tenant","project","{}","REINDEX",com.example.platform.sandbox.execution.TaskCapability.REINDEX);
        assertEquals(first,duplicate);assertEquals(1,service.listTasks(first.id()).size());
        assertThrows(IllegalArgumentException.class,()->service.createJobWithTaskOnce("intent-rollback",com.example.platform.outbox.coordination.JobType.SEARCH_REINDEX,"ASSET","different","ep04-tenant","project","{}","REINDEX",com.example.platform.sandbox.execution.TaskCapability.REINDEX));
        assertEquals(1L,jdbc.queryForObject("select count(*) from execution.platform_job where aggregate_id='intent-asset'",Long.class));
    }

    @Test void sourceRetryReturnsTheSameReceiptWithoutClaimingProductOrArtifact() throws Exception {
        long products=count("render.product"), artifacts=count("artifacts.artifact"), events=count("infrastructure.outbox_events");
        var result=source("source-real",previewBytes());
        assertEquals(result.issuance(),source("source-real",previewBytes()).issuance());
        assertEquals(products,count("render.product"));
        assertArrayEquals(previewBytes(),placements.read(PROJECT,new IssuanceIdempotencyKey("source-real")));
        String object=result.issuance().objectId().value();
        assertEquals("CANONICAL_COMMITTED",jdbc.queryForObject("select intent_state from storage.storage_write_intent where object_id=?",String.class,object));
        assertEquals(1,jdbc.queryForObject("select count(*) from storage.storage_object_placement where object_id=? and placement_state='AVAILABLE'",Integer.class,object));
        assertEquals(artifacts,count("artifacts.artifact"));assertEquals(events,count("infrastructure.outbox_events"));
    }

    @Test void downstreamRollbackPreservesSourceReceiptAndRetryUsesSamePlacement() throws Exception {
        byte[] bytes=previewBytes();
        var key=new IssuanceIdempotencyKey("source-rollback");
        long intents=count("storage.storage_write_intent");
        var failure=assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(status->{
            source(key.value(),bytes);
            throw new IllegalStateException("after storage commit");
        }));
        assertEquals("after storage commit",failure.getMessage());
        var before=placements.find(PROJECT,key).orElseThrow();
        assertEquals(before,source(key.value(),bytes).issuance());
        assertEquals(intents+1,count("storage.storage_write_intent"));
        verify(backend,times(1)).put(any());
    }

    @Test void sourceIncompletePhysicalWriteRejectsAndResumesOnlyItsOwnIntent() throws Exception {
        long products=count("render.product");
        doAnswer(call->{var command=(PutObjectCommand)call.getArgument(0);
            com.example.platform.storage.OutputRecoveryFixture.local(root).put(new PutObjectCommand(command.bucket(),command.objectKey(),new byte[]{1},command.contentType()));
            throw new IllegalStateException("partial write fixture");}).when(backend).put(any());
        assertThrows(IllegalStateException.class,()->source("preview-partial",previewBytes()));assertEquals(products,count("render.product"));
        verifyConflictAndRestoreFixture("preview-partial", new byte[]{1});
        assertArrayEquals(previewBytes(),placements.read(PROJECT,new IssuanceIdempotencyKey("preview-partial")));
        assertEquals(products,count("render.product"));
    }

    @Test void sourcePlacementMismatchAndDigestMismatchReject() throws Exception {
        long products=count("render.product");
        doAnswer(call->{call.callRealMethod();return new StorageObjectRef(backend.code(),"artifacts","unrelated");}).when(backend).put(any());
        assertThrows(IllegalStateException.class,()->source("preview-bad-placement",previewBytes()));assertEquals(products,count("render.product"));
        reset(backend);doAnswer(call->{var command=(PutObjectCommand)call.getArgument(0);
            return com.example.platform.storage.OutputRecoveryFixture.local(root).put(new PutObjectCommand(command.bucket(),command.objectKey(),new byte[]{7,8},command.contentType()));
        }).when(backend).put(any());
        assertThrows(IllegalStateException.class,()->source("preview-bad-digest",previewBytes()));assertEquals(products,count("render.product"));
        verifyConflictAndRestoreFixture("preview-bad-digest", new byte[]{7,8});
        source("preview-bad-placement",previewBytes());
        verify(backend,never()).put(any());
        assertEquals(products,count("render.product"));
    }

    private void verifyConflictAndRestoreFixture(String key, byte[] damaged) throws Exception {
        var captured = org.mockito.ArgumentCaptor.forClass(PutObjectCommand.class);
        verify(backend).put(captured.capture());
        var command = captured.getValue();
        var issuance = new IssuanceIdempotencyKey(key);
        assertTrue(placements.find(PROJECT, issuance).isEmpty());
        reset(backend);
        assertThrows(IllegalStateException.class, () -> source(key, previewBytes()));
        verify(backend, never()).put(any());
        assertTrue(placements.find(PROJECT, issuance).isEmpty());
        var local = com.example.platform.storage.OutputRecoveryFixture.local(root);
        assertArrayEquals(damaged, local.get(command.bucket(), command.objectKey()).orElseThrow());

        // Simulate separate repair in this disposable test store. Replay itself must never replace bytes.
        byte[] original = previewBytes();
        local.put(new PutObjectCommand(command.bucket(), command.objectKey(), original, command.contentType()));
        var accepted = source(key, original).issuance();
        assertEquals("sources/" + accepted.objectId().value() + "/output", command.objectKey());
        assertArrayEquals(original, placements.read(PROJECT, issuance));
        verify(backend, never()).put(any());
    }

    @Test void conflictingSourceRetryAndQuarantinedReadAreRefused() throws Exception {
        var result=source("source-integrity",previewBytes());
        assertThrows(com.example.platform.storage.OutputRecoveryFixture.issuanceConflict(),
                ()->source("source-integrity",new byte[]{2,3}));
        jdbc.update("update storage.storage_object_placement set placement_state='QUARANTINED' where object_id=?",
                result.issuance().objectId().value());
        assertThrows(IllegalStateException.class,()->placements.read(PROJECT,new IssuanceIdempotencyKey("source-integrity")));
    }

    @Test void changedPlacementCannotReachSourceCallbackOrCommitAndCharge() throws Exception {
        var key = new IssuanceIdempotencyKey("source-live-check");
        var original = source(key.value(), previewBytes()).issuance();
        var location = original.placement();
        var replica = location.replicaId().value();
        var now = Instant.now();
        var admission = new ArtifactUploadAdmission(ArtifactUploadAdmission.CURRENT_CONTRACT_VERSION,
                new ArtifactScope(PROJECT.tenantId(), "workspace", PROJECT.projectId()),
                new ArtifactStorageReference(original.objectId(), location.replicaId(),
                        location.location().providerId(), original.receipt().receiptId(), key.value()),
                location.committedDigest(), location.committedLength(),
                new ArtifactTechnicalMetadata(ArtifactKind.SOURCE_MEDIA, ArtifactMediaType.VIDEO,
                        Map.of("mimeType", "video/mp4")),
                new ArtifactAuditFacts("actor", key.value(), now),
                new ArtifactLifecycleFacts(ArtifactState.AVAILABLE, now),
                new ArtifactLineageFacts(List.of(), "source-upload", 1), key.value(), "decision");
        var factory = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        var duration = MediaTime.ofMillis(1000);
        factory.addBean("probe", (ArtifactSourceProbePort) (id, path, mime) ->
                new ArtifactSourceFacts(duration, List.of(
                        new ArtifactSourceFacts.Stream("s0", ArtifactSourceFacts.Kind.VIDEO, duration))));
        var commits = mock(ArtifactCommitService.class);
        var upload = new ArtifactSourceFixture();
        var service = upload.admission(placements, commits,
                factory.getBeanProvider(ArtifactSourceProbePort.class), tx.getTransactionManager());
        var prepared = service.prepare(admission);
        var quota = QuotaFixture.usage(jdbc);
        var charge = new QuotaConsumptionRequest(
                PrincipalRef.tenantScoped(PROJECT.tenantId(), PrincipalType.ORGANIZATION, PROJECT.tenantId()),
                "artifact.source.upload", location.committedLength(), now, now.plusSeconds(3600),
                key.value(), key.value(), "source media upload", now);
        long operations = count("entitlement.quota_usage_operation");
        long usage = count("entitlement.quota_usage");
        long artifacts = count("artifacts.artifact");
        assertEquals(1, jdbc.update("""
                update storage.storage_object_placement set placement_state='QUARANTINED' where replica_id=?
                """, replica));
        clearInvocations(backend);
        assertThrows(IllegalArgumentException.class, () -> service.prepare(admission));
        assertThrows(IllegalStateException.class, () -> placements.withVerifiedSource(PROJECT, key,
                path -> fail("quarantined source must not reach the reader")));
        verifyNoInteractions(backend);
        var denied = assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            assertTrue(quota.consume(charge).allowed());
            assertEquals(operations + 1, count("entitlement.quota_usage_operation"));
            service.admitPrepared(prepared, admission);
        }));
        assertEquals("source receipt changed before commit", denied.getMessage());
        verifyNoInteractions(commits);
        upload.assertNoObservations();
        assertEquals(operations, count("entitlement.quota_usage_operation"));
        assertEquals(usage, count("entitlement.quota_usage"));
        assertEquals(artifacts, count("artifacts.artifact"));
        assertEquals(original, placements.find(PROJECT, key).orElseThrow());
    }

    @Test void availableReplicaWithChangedNamespaceVersionOrRegionIsNotTheIssuedSource() throws Exception {
        var issued = source("source-changed-placement", previewBytes()).issuance();
        var id = issued.placement().replicaId();
        for (String change : List.of("namespace_class='DELIVERY'", "namespace_tenant_id='other'",
                "namespace_project_id=null", "region_policy='COUNTRY_BOUND'",
                "data_classification='RESTRICTED'", "provider_version_token='changed'",
                "region=null", "provider_correlation_id='other-placement'")) {
            tx.executeWithoutResult(status -> {
                assertEquals(1, jdbc.update("update storage.storage_object_placement set " + change
                        + " where replica_id=?", id.value()));
                assertTrue(placements.findPlacement(PROJECT, issued.objectId(), id).isEmpty(), change);
                assertEquals(issued, placements.find(PROJECT, issued.receipt().idempotencyKey()).orElseThrow());
                status.setRollbackOnly();
            });
            assertEquals(issued, placements.findPlacement(PROJECT, issued.objectId(), id).orElseThrow());
        }
    }

    @Test void missingProjectEmptyBytesAndForeignTenantCannotStartSourceWrite() throws Exception {
        long intents=count("storage.storage_write_intent");
        var port=context.getBean(StorageSourceUploadPort.class);
        byte[] bytes=previewBytes();
        assertThrows(IllegalArgumentException.class,()->port.writeSource(StorageOwnershipScope.tenant("ep04-tenant"),
                new IssuanceIdempotencyKey("missing-project"),new java.io.ByteArrayInputStream(bytes),bytes.length,"video/mp4"));
        assertThrows(IllegalArgumentException.class,()->source("empty",new byte[0]));
        TenantContext.set("foreign");
        try { assertThrows(com.example.platform.shared.web.PlatformException.class,()->source("foreign",bytes)); }
        finally { TenantContext.set("ep04-tenant"); }
        assertEquals(intents,count("storage.storage_write_intent"));verify(backend,never()).put(any());
    }

    @Test void concurrentSourceReplayKeepsOnePlacement() throws Exception {
        byte[] bytes=previewBytes();
        var accepted=source("concurrent-source",bytes).issuance();
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<StorageOutputPort.WrittenOutput> retry=()->{
                TenantContext.set("ep04-tenant");
                try {return source("concurrent-source",bytes);} finally {TenantContext.clear();}
            };
            for(var call:executor.invokeAll(List.of(retry,retry)))assertEquals(accepted,call.get().issuance());
        }
        verify(backend,times(1)).put(any());
        assertEquals(1,jdbc.queryForObject("select count(*) from storage.storage_object_placement where object_id=? and placement_state='AVAILABLE'",Integer.class,accepted.objectId().value()));
    }
    List<String> eventIds(String job){return jdbc.queryForList("select id from infrastructure.outbox_events where aggregate_id=? order by created_at,id",String.class,job);}
}
