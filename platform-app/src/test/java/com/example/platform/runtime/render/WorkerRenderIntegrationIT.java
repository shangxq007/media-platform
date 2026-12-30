package com.example.platform.runtime.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactCommitRequest;
import com.example.platform.artifact.domain.ArtifactCommitService;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactQueryService;
import com.example.platform.artifact.domain.ArtifactReplicaBinding;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.config.providerinteroperability.ProviderInteroperabilityAuthority;
import com.example.platform.execution.binding.BoundGraphInputStore;
import com.example.platform.execution.binding.BoundGraphInputs;
import com.example.platform.execution.binding.BoundGraphReference;
import com.example.platform.execution.binding.ProviderBindingEntryService;
import com.example.platform.execution.compatibility.ProviderBoundaryCompatibilityDeclaration;
import com.example.platform.execution.compatibility.ProviderCandidate;
import com.example.platform.execution.domain.ExecutionPlanId;
import com.example.platform.execution.planning.ExecutionPlanningEntry;
import com.example.platform.execution.planning.PhysicalExecutionPlan;
import com.example.platform.execution.planning.PhysicalPlanningEntryService;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import com.example.platform.execution.taskgraph.GraphFinalOutput;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.persistence.binding.JooqBoundGraphInputStore;
import com.example.platform.providerplugin.ProviderCandidateProjection;
import com.example.platform.providerplugin.ProviderPluginCatalog;
import com.example.platform.render.app.renderplan.RenderPlanningEntryService;
import com.example.platform.render.domain.renderplan.CapabilityContext;
import com.example.platform.render.domain.renderplan.RenderCapabilityVocabulary;
import com.example.platform.render.domain.renderplan.RenderExtent;
import com.example.platform.render.domain.renderplan.RenderOutputRequirement;
import com.example.platform.render.domain.renderplan.RenderOutputRole;
import com.example.platform.render.domain.renderplan.RenderPlanStatus;
import com.example.platform.render.domain.renderplan.RenderPlanningResult;
import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.render.domain.renderplan.RenderRequest;
import com.example.platform.render.domain.renderplan.RenderRequestId;
import com.example.platform.render.domain.renderplan.RenderSourceResolutionState;
import com.example.platform.render.domain.renderplan.SourceResolutionInput;
import com.example.platform.runtime.PlatformFfmpegWorkerApplication;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.namespace.DataClassification;
import com.example.platform.storage.contract.namespace.NamespaceClass;
import com.example.platform.storage.contract.namespace.RegionPolicy;
import com.example.platform.storage.contract.namespace.StorageNamespace;
import com.example.platform.storage.contract.provider.StorageProvider;
import com.example.platform.storage.contract.read.IntegrityRequirement;
import com.example.platform.storage.contract.read.StorageReadRequest;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.app.TimelineRevisionQueryService;
import com.example.platform.timeline.app.TimelineRevisionSaveService;
import com.example.platform.timeline.api.revision.TimelineMutationContext;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries.RevisionSnapshotPayload;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshot;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotStore;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.version.TimelineRevision;
import com.example.platform.workerfabric.domain.LocalHostRegistrationLoop;
import com.example.platform.workflow.temporal.mediatask.MediaTaskWorkflow;
import com.example.platform.workflow.temporal.mediatask.MediaTaskWorkflowResult;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * P1-1A.5 E2E R2 — Conduit B single-JVM harness.
 *
 * <p>Boots the real ffmpeg WORKER application (real catalog, real runtime bindings, real media task
 * activity, real grant minter/admission, real in-process Temporal test server) and additionally
 * component-scans the real Timeline module so a real, durably-persisted Timeline Revision can be
 * written and re-read (hydrated). Planning/physical-planning/binding use the real production entry
 * services; bound-graph inputs are persisted through the real {@link JooqBoundGraphInputStore}.
 *
 * <p>Only ports orthogonal to the verified chain (authorization actor/decision) are stubbed; nothing
 * on the planning/binding/grant/admission/workflow/worker/ffmpeg path is mocked.
 */
@SpringBootTest(
        classes = {
            PlatformFfmpegWorkerApplication.class,
            WorkerRenderIntegrationIT.HarnessConfig.class
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.temporal.start-workers=true",
            "spring.temporal.test-server.enabled=true",
            "app.temporal.worker-required=true",
            "spring.main.web-application-type=none"
        })
@ActiveProfiles({"test", "temporal", "ffmpeg-worker"})
class WorkerRenderIntegrationIT extends PostgresTestContainerSupport {
    @Autowired
    WorkerRenderIntegrationIT(
            TimelineRevisionSaveService revisionSaveService,
            TimelineRevisionQueryService revisionQueryService,
            EffectSemanticSnapshotStore effectSnapshotStore,
            ProviderInteroperabilityAuthority interoperabilityAuthority,
            ProviderPluginCatalog providerPluginCatalog,
            BoundGraphInputStore boundGraphInputStore,
            LocalHostRegistrationLoop registrationLoop,
            WorkflowClient workflowClient,
            ArtifactCommitService artifactCommitService,
            ArtifactQueryService artifactQueryService,
            StorageProvider storageProvider,
            List<StorageProvider> storageProviders,
            JdbcTemplate jdbc) {
        this.revisionSaveService = revisionSaveService;
        this.revisionQueryService = revisionQueryService;
        this.effectSnapshotStore = effectSnapshotStore;
        this.interoperabilityAuthority = interoperabilityAuthority;
        this.providerPluginCatalog = providerPluginCatalog;
        this.boundGraphInputStore = boundGraphInputStore;
        this.registrationLoop = registrationLoop;
        this.workflowClient = workflowClient;
        this.artifactCommitService = artifactCommitService;
        this.artifactQueryService = artifactQueryService;
        this.storageProvider = storageProvider;
        this.storageProviders = storageProviders;
        this.jdbc = jdbc;
    }

    private static final String TENANT = "tenant-fr-e2e";
    private static final String PROJECT = "project-fr-e2e";

    // This inventory entry is local PG18 only. The controller binds the Gradle outputs
    // read-only and gives each attempt its own writable scratch outside the checkout.
    private static final Path WORK = attemptRoot();
    private static final Path PROVIDER_BUILD = providerBuild();
    private static final Path FFMPEG = runtimeTool("ffmpeg");
    private static final Path FFPROBE = runtimeTool("ffprobe");

    private static Path attemptRoot() {
        if (!PROVIDER.isIsolatedLocalResource() || !"pgsuite".equals(PROVIDER.runId())) {
            throw new IllegalStateException("Controlled local PG18 suite required");
        }
        Path scratch = Path.of(System.getProperty("media.platform.pg18.scratch"));
        if (!scratch.isAbsolute() || !scratch.equals(scratch.normalize()) || scratch.startsWith("/tmp")
                || !Files.isDirectory(scratch) || Files.isSymbolicLink(scratch) || !Files.isWritable(scratch)) {
            throw new IllegalStateException("Missing private worker scratch");
        }
        return scratch.resolve("worker-render-integration");
    }

    private static Path providerBuild() {
        try {
            Path tests = Path.of(WorkerRenderIntegrationIT.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (!tests.endsWith("_platform-app/classes/java/test") || !tests.equals(tests.toRealPath())
                    || Files.isWritable(tests)) {
                throw new IllegalStateException("Expected the read-only test build");
            }
            return tests.getParent().getParent().getParent().resolveSibling("_ffmpeg-provider-module");
        } catch (java.io.IOException | java.net.URISyntaxException e) {
            throw new IllegalStateException("Cannot verify the test build", e);
        }
    }

    private static Path readOnlyInput(String relative) {
        Path path = PROVIDER_BUILD.resolve(relative);
        try {
            if (path.isAbsolute() && path.equals(path.toRealPath()) && Files.isRegularFile(path)
                    && Files.isReadable(path) && !Files.isWritable(path)) {
                return path;
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Unavailable worker input " + relative, e);
        }
        throw new IllegalStateException("Invalid worker input " + relative);
    }

    private static Path runtimeTool(String name) {
        Path built = readOnlyInput("ffmpeg-runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl/" + name);
        Path mounted = Path.of("/usr/local/lib/media-platform/ffmpeg", name);
        try {
            if (Files.isSameFile(built, mounted) && mounted.equals(mounted.toRealPath())
                    && !Files.isWritable(mounted) && Files.isExecutable(mounted)) {
                return mounted;
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Missing read-only runtime for " + name, e);
        }
        throw new IllegalStateException("Wrong worker runtime for " + name);
    }

    @DynamicPropertySource
    static void harnessProperties(DynamicPropertyRegistry registry) throws Exception {
        // Apply the canonical migrations to the isolated PG18 database explicitly
        // (the worker context does not auto-run Flyway in this slice).
        org.flywaydb.core.Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .load()
                .migrate();

        installWorkerFixture();
        Files.createDirectory(WORK);
        Path plugins = Files.createDirectory(WORK.resolve("plugins"));
        Path workspace = Files.createDirectories(WORK.resolve("workspace"));
        Files.createDirectories(WORK.resolve("staging"));
        Files.createDirectories(WORK.resolve("work"));
        Files.createDirectories(WORK.resolve("object-store"));
        Files.createDirectories(WORK.resolve("local-storage"));

        // Provide the real provider plugin JAR to the PF4J host.
        Path pluginJar = readOnlyInput("libs/ffmpeg-provider-plugin-1.3.0.jar");
        Path staged = Files.copy(pluginJar, plugins.resolve(pluginJar.getFileName()));
        assertThat(Files.mismatch(pluginJar, staged)).isEqualTo(-1L);

        registry.add("platform.ffmpeg-worker.plugins-directory", () -> plugins.toString());
        registry.add("platform.ffmpeg-worker.workspace-root", () -> workspace.toString());
        registry.add("platform.ffmpeg-worker.staging-root", () -> WORK.resolve("staging").toString());
        registry.add("platform.ffmpeg-worker.work-root", () -> WORK.resolve("work").toString());
        registry.add("platform.ffmpeg-worker.sandbox.ffmpeg", () -> FFMPEG.toString());
        registry.add("platform.ffmpeg-worker.sandbox.ffprobe", () -> FFPROBE.toString());
        registry.add("platform.ffmpeg-worker.sandbox.bwrap", () -> "/usr/bin/bwrap");
        registry.add("platform.ffmpeg-worker.publication.project-id", () -> PROJECT);
        registry.add("platform.ffmpeg-worker.publication.storage-provider", () -> "local-object-store");
        registry.add("app.cover-image.storage.root", () -> WORK.resolve("object-store").toString());
        registry.add("app.storage.local-root", () -> WORK.resolve("local-storage").toString());
        registry.add("app.cover-image.work-root", () -> WORK.resolve("cover-work").toString());
        registry.add("platform.ffmpeg-worker.materialization-root", () -> WORK.resolve("materialized").toString());
    }

    /** The same reviewed CPU policy as the packaged local test, never learned from this Worker. */
    private static void installWorkerFixture() throws Exception {
        String policy = Files.readString(Path.of(System.getProperty("project.root.dir"),
                "scripts/dev/_local_validation/reviewed-test-cpu-5.json"));
        try (var connection = PROVIDER.openConnection()) {
            connection.setAutoCommit(false);
            var db = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(
                    connection, true));
            db.update("insert into identity.tenant(id,name,created_at) values (?,'FR-E2E',now())", TENANT);
            db.update("""
                    insert into identity.workspace(id,tenant_id,name,created_at,updated_at)
                    values ('workspace-fr-e2e',?,'FR-E2E',now(),now())
                    """, TENANT);
            db.update("""
                    insert into identity.project(id,tenant_id,workspace_id,name,created_at)
                    values (?,?,'workspace-fr-e2e','FR-E2E',now())
                    """, PROJECT, TENANT);
            db.update("insert into worker_fabric.wf_native_host values ('local',1)");
            db.update("""
                    insert into worker_fabric.wf_native_enrollment
                    (node_id,login_name,host_id,tenant_id,workspace_id,label,preset_version,policy_version,desired)
                    values ('local-ffmpeg',session_user,'local',?,'workspace-fr-e2e','FR-E2E',
                            'reviewed-test-cpu-5',1,?::jsonb)
                    """, TENANT, policy);
            connection.commit();
        }
    }

    @TestConfiguration
    @ComponentScan(
            basePackages = "com.example.platform.timeline",
            excludeFilters = {
                @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*Controller"),
                @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*Resource")
            })
    @Import(com.example.platform.config.InteroperabilityBootstrap.class)
    static class HarnessConfig {

        @Bean
        BoundGraphInputStore boundGraphInputStore(DSLContext dsl) {
            return new JooqBoundGraphInputStore(dsl);
        }

        /** Orthogonal to the verified chain: a permissive identity decision for the revision writer. */
        @Bean
        AuthorizationDecisionPort authorizationDecisionPort() {
            AuthorizationDecisionPort port = mock(AuthorizationDecisionPort.class);
            when(port.decide(any())).thenReturn(AuthorizationDecision.allow("e2e-harness"));
            return port;
        }

        @Bean
        CanonicalActorResolver canonicalActorResolver() {
            return mock(CanonicalActorResolver.class);
        }

        /** Jackson mapper: the worker (web=none) context does not auto-configure one. */
        @Bean
        com.fasterxml.jackson.databind.ObjectMapper objectMapper() {
            return new com.fasterxml.jackson.databind.ObjectMapper();
        }
    }

    private final TimelineRevisionSaveService revisionSaveService;
    private final TimelineRevisionQueryService revisionQueryService;
    private final EffectSemanticSnapshotStore effectSnapshotStore;
    private final ProviderInteroperabilityAuthority interoperabilityAuthority;
    private final ProviderPluginCatalog providerPluginCatalog;
    private final BoundGraphInputStore boundGraphInputStore;
    private final LocalHostRegistrationLoop registrationLoop;
    private final WorkflowClient workflowClient;
    private final ArtifactCommitService artifactCommitService;
    private final ArtifactQueryService artifactQueryService;
    private final StorageProvider storageProvider;
    private final List<StorageProvider> storageProviders;
    private final JdbcTemplate jdbc;

    @Test
    void firstRenderRunsEndToEndAndProducesARealH264Artifact() throws Exception {
        // ---- 1. seed a real source Artifact (bytes = repo fixture) ----
        Path source = Path.of(getClass().getResource("/render-output-fixture.mp4").toURI());
        Probe input = ffprobe(source);
        assertThat(input.codecName()).isEqualTo("h264");
        assertThat(input.width()).isEqualTo(16);
        assertThat(input.height()).isEqualTo(16);
        assertThat(input.decodedFrames()).isPositive();
        stage("source " + input);
        byte[] sourceBytes = Files.readAllBytes(source);
        String sourceDigestHex = sha256Hex(sourceBytes);
        ContentDigest sourceDigest = ContentDigest.sha256(sourceDigestHex);
        String sourceArtifactId = "art-" + UUID.randomUUID();
        var session = storageProvider.beginWrite("e2e-source", sourceNamespace(), sourceDigest, sourceBytes.length);
        storageProvider.write(session, sourceBytes, 0, sourceBytes.length);
        var written = storageProvider.completeWrite(session, sourceDigest);
        artifactCommitService.commit(new ArtifactCommitRequest(
                new ArtifactId(sourceArtifactId), TENANT, sourceDigest, sourceBytes.length,
                ArtifactMediaType.VIDEO, ArtifactKind.SOURCE_MEDIA, Artifact.CURRENT_SCHEMA_VERSION,
                written.objectId(), written.replicaId(), storageProvider.providerId(),
                ReplicaRole.PRIMARY, "local", "e2e-source-" + sourceArtifactId, List.of(),
                Instant.now(), Instant.now(), null, PROJECT));
        stage("seed source artifact");

        // ---- 2. write a real persisted Timeline Revision (real canonical writer) ----
        TimelineDocument document = document(sourceArtifactId, sourceDigestHex);
        CanonicalActor actor = CanonicalActor.user("actor-fr-e2e", TENANT, java.util.Set.of("owner"), "test");
        TimelineRevision saved = revisionSaveService.saveRevision(
                new TimelineMutationContext(TENANT, PROJECT, actor), null, document);
        String revisionId = saved.revisionId();
        stage("persist revision " + revisionId);

        // ---- 3. real read + hydrate ----
        TimelineRevision revision = revisionSaveService.findById(TENANT, revisionId);
        assertThat(revision).isNotNull();
        RevisionSnapshotPayload payload = revisionQueryService
                .getRevisionSnapshotPayload(PROJECT, TENANT, revisionId).orElseThrow();
        TimelineRevision hydrated = revision.hydrate(
                TimelineDocumentJsonSerializer.deserialize(payload.canonicalTimelineJson()));
        EffectSemanticSnapshot pinnedSnapshot = effectSnapshotStore.findById(
                PROJECT, TENANT, hydrated.effectSemanticSnapshotReference().snapshotId()).orElseThrow();
        stage("read + hydrate revision");

        // ---- 4. real #20 render planning ----
        RenderRequest renderRequest = new RenderRequest(
                new RenderRequestId(UUID.randomUUID().toString()),
                new RenderExtent(MediaTime.ofMillis(0), MediaTime.ofMillis(1000),
                        FrameRate.of(1, 1), new RenderRaster(320, 240)),
                List.of(RenderOutputRequirement.of(RenderOutputRole.RENDER_MASTER)));
        boolean sourceResolved = artifactQueryService
                .getArtifact(TENANT, new ArtifactId(sourceArtifactId)).isPresent();
        SourceResolutionInput sourceResolution = new SourceResolutionInput(java.util.Map.of(
                new ArtifactId(sourceArtifactId),
                sourceResolved ? RenderSourceResolutionState.RESOLVED : RenderSourceResolutionState.FAILED));
        CapabilityContext capabilityContext = new CapabilityContext(java.util.Set.of(
                RenderCapabilityVocabulary.videoDecode().capabilityId(),
                RenderCapabilityVocabulary.composite().capabilityId(),
                RenderCapabilityVocabulary.outputEncode().capabilityId()));
        RenderPlanningResult renderPlanningResult = new RenderPlanningEntryService().plan(
                hydrated, pinnedSnapshot, renderRequest, sourceResolution, capabilityContext);
        assertThat(renderPlanningResult.status())
                .as("render planning diagnostics: %s", renderPlanningResult.diagnostics())
                .isEqualTo(RenderPlanStatus.PLANNABLE);
        stage("#20 render planning PLANNABLE");

        // ---- 5. real #21 physical planning ----
        ExecutionPlanId executionPlanId = new ExecutionPlanId(UUID.randomUUID().toString());
        ExecutionPlanningEntry.PlanningResult planningResult =
                new PhysicalPlanningEntryService().plan(renderPlanningResult, executionPlanId);
        PhysicalExecutionPlan physicalPlan = planningResult.physicalExecutionPlan();
        stage("#21 physical plan units=" + physicalPlan.units().size());

        // ---- 6. real provider candidates + #22 binding ----
        List<ProviderCandidate> candidates = ProviderCandidateProjection.project(providerPluginCatalog);
        stage("catalog contributions=" + providerPluginCatalog.contributions().size()
                + " candidates=" + candidates.stream()
                        .map(c -> c.bindingPin().providerImplementationId().value()
                                + "/lowering=" + c.staticCompatibility().loweringSupport())
                        .toList());
        assertThat(candidates).as("provider catalog candidates").isNotEmpty();
        // This FFmpeg profile admits the default delivery raster only. Source dimensions
        // are not a request to keep the input size or permission to silently resize output.
        assertThat(candidates).singleElement().satisfies(candidate -> {
            var envelope = candidate.staticCompatibility().mediaLowering();
            assertThat(envelope.supportsRaster(new RenderRaster(input.width(), input.height()))).isFalse();
            assertThat(envelope.supportsRaster(renderRequest.extent().raster())).isTrue();
        });
        List<ProviderBoundaryCompatibilityDeclaration> declarations = interoperabilityAuthority.declarations();
        ProviderBindingEntryService.ProviderBindingOutcome binding =
                new ProviderBindingEntryService().bind(physicalPlan, candidates, declarations);
        var graph = binding.executableTaskGraph();
        assertThat(graph.tasks()).isNotEmpty();
        stage("#22 bound graph tasks=" + graph.tasks().size());

        // ---- 7. persist bound graph inputs (real JooqBoundGraphInputStore) ----
        String renderJobId = "rj_" + UUID.randomUUID().toString().replace("-", "");
        stage("units=" + physicalPlan.units().stream()
                .map(u -> u.operationKey() + "@temporalWindow=" + (u.temporalWindow() != null))
                .toList());
        BoundGraphInputs inputs = new BoundGraphInputs(
                physicalPlan, candidates, declarations, graph.digest());
        // Supply the queued, revision-pinned job that the submission service normally owns.
        assertThat(jdbc.update("""
                insert into render.render_job
                    (id,project_id,tenant_id,timeline_snapshot_id,timeline_revision_id,profile,status,
                     initiator_type,initiator_id,initiator_tenant_id,created_at,
                     graph_preparation_stage,graph_preparation_deadline)
                values (?,?,?,?,?,'test','QUEUED','USER','actor-fr-e2e',?,now(),
                        'BOUND_GRAPH_SAVE',clock_timestamp()+interval '10 minutes')
                """, renderJobId, PROJECT, TENANT, payload.snapshotId(), revisionId, TENANT)).isOne();
        BoundGraphReference reference = boundGraphInputStore.save(inputs, TENANT, renderJobId);
        BoundGraphInputs reloaded = boundGraphInputStore.load(reference);
        assertThat(reloaded.expectedExecutableTaskGraphDigest().sha256Hex())
                .isEqualTo(graph.digest().sha256Hex());
        stage("persist + reload bound graph inputs");

        // ---- 8. real worker registration + readiness (produces the grant authority evidence) ----
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.queryForObject("""
                        select count(*) from worker_fabric.wf_native_observation o
                        join worker_fabric.wf_native_enrollment n using(node_id)
                        where n.login_name=session_user and n.tenant_id=? and n.workspace_id='workspace-fr-e2e'
                          and n.policy_version=o.acknowledged and o.valid_until>clock_timestamp()
                          and o.incarnation=? and o.inventory->>'localMode' <> 'PROBE_FAILED'
                        """, Integer.class, TENANT, registrationLoop.workerRuntimeIncarnationId().value())).isOne());
        stage("worker registration and policy acknowledgement");

        // ---- 9. run the real workflow on the in-process Temporal test server (real worker) ----
        MediaTaskWorkflow workflow = workflowClient.newWorkflowStub(
                MediaTaskWorkflow.class,
                WorkflowOptions.newBuilder()
                        .setWorkflowId("render:" + TENANT + ":" + renderJobId)
                        .setTaskQueue("media-platform-tasks")
                        .build());
        MediaTaskWorkflowResult result = workflow.run(reference, TENANT);
        assertThat(result.status()).isEqualTo(MediaTaskWorkflowResult.STATUS_EXECUTED);
        stage("workflow EXECUTED tasks=" + result.executableTaskIds());

        // ---- 10. locate + read back the terminal render master artifact ----
        ExecutableTaskId terminalTaskId = GraphFinalOutput.requireRenderMaster(graph).id();
        assertThat(graph.taskDependencies()).noneMatch(edge -> edge.producerTaskId().equals(terminalTaskId));
        assertThat(result.tenantId()).isEqualTo(TENANT);
        assertThat(result.renderJobId()).isEqualTo(renderJobId);
        assertThat(result.finalOutput()).isNotNull();
        assertThat(result.finalOutput().taskId()).isEqualTo(terminalTaskId.sha256Hex());
        String finalArtifactId = result.finalOutput().artifactId();
        assertThat(jdbc.queryForObject("""
                select count(*) from render.render_graph_execution e
                join render.render_job j on j.id=e.job_id and j.project_id=e.project_id and j.tenant_id=e.tenant_id
                where e.tenant_id=? and e.project_id=? and e.job_id=? and j.timeline_revision_id=?
                  and j.status='COMPLETED' and e.final_task_id=? and e.expected_artifact_id=e.final_artifact_id
                  and e.final_artifact_id=? and e.task_attempt_id=? and e.task_generation=?
                """, Integer.class, TENANT, PROJECT, renderJobId, revisionId, terminalTaskId.sha256Hex(),
                finalArtifactId, result.finalOutput().taskAttemptId(), result.finalOutput().taskGeneration())).isOne();
        assertThat(jdbc.queryForObject("""
                select count(*) from entitlement.quota_usage_operation
                where tenant_id=? and idempotency_key=? and quota_key='render.job.create'
                  and signed_delta=1 and operation_kind='CONSUMPTION' and outcome='APPLIED'
                """, Integer.class, TENANT, "render-job:" + renderJobId + ":completion")).isOne();
        Artifact finalArtifact = artifactQueryService
                .getArtifact(TENANT, new ArtifactId(finalArtifactId)).orElseThrow();
        assertThat(finalArtifact.artifactKind()).isEqualTo(ArtifactKind.RENDER_MASTER);
        assertThat(finalArtifact.state()).isEqualTo(ArtifactState.AVAILABLE);
        assertThat(finalArtifact.byteLength()).isGreaterThan(0L);
        byte[] outputBytes = readBack(finalArtifact);
        assertThat(outputBytes).isNotEmpty();
        assertThat(sha256Hex(outputBytes)).isEqualTo(finalArtifact.contentDigest().canonicalValue());
        assertThat(sha256Hex(outputBytes)).isNotEqualTo(sourceDigestHex);
        stage("artifact read-back " + finalArtifactId + " bytes=" + outputBytes.length);

        // ---- 11. independent FFprobe verification of the read-back bytes ----
        Path output = Files.write(WORK.resolve("verified-output.mp4"), outputBytes);
        Probe probe = ffprobe(output);
        assertThat(probe.codecName()).isEqualTo("h264");
        assertThat(probe.width()).isEqualTo(renderRequest.extent().raster().width());
        assertThat(probe.height()).isEqualTo(renderRequest.extent().raster().height());
        assertThat(probe.durationSeconds()).isGreaterThan(0.0);
        assertThat(probe.decodedFrames()).isOne();
        stage("ffprobe " + probe);
    }

    /**
     * P1-1A.14: reads the produced Artifact's bytes through the typed {@link StorageProvider} SPI —
     * the same Phase-16 read path the other closed-loop harnesses use. The provider is resolved from
     * the Artifact's own replica binding (never a hard-coded backend path), and the read uses
     * {@link IntegrityRequirement#VERIFY_DIGEST}; the byte length is checked against the Artifact.
     */
    private byte[] readBack(Artifact artifact) {
        ArtifactReplicaBinding replica = artifactQueryService
                .listReplicas(TENANT, artifact.artifactId()).getFirst();
        TenantContext.set(TENANT);
        try {
            StorageProvider provider = providerFor(replica.providerId());
            byte[] bytes = provider.openRead(new StorageReadRequest(
                            replica.storageObjectId(), Optional.empty(), IntegrityRequirement.VERIFY_DIGEST))
                    .orElseThrow(() -> new IllegalStateException(
                            "StorageProvider " + replica.providerId().value()
                                    + " could not read object " + replica.storageObjectId().value()))
                    .readAllBytes();
            if (bytes.length != artifact.byteLength()) {
                throw new IllegalStateException("read-back length " + bytes.length
                        + " does not match Artifact byteLength " + artifact.byteLength());
            }
            return bytes;
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Artifact read-back failed", failure);
        } finally {
            TenantContext.clear();
        }
    }

    /** Resolves the exact registered StorageProvider for a replica's provider id (fail closed). */
    private StorageProvider providerFor(StorageProviderId providerId) {
        List<StorageProvider> matches = storageProviders.stream()
                .filter(candidate -> candidate.providerId().equals(providerId))
                .toList();
        if (matches.size() != 1) {
            throw new IllegalStateException("expected exactly one StorageProvider for "
                    + providerId.value() + " but found " + matches.size());
        }
        return matches.getFirst();
    }

    private Probe ffprobe(Path file) throws Exception {
        Process p = new ProcessBuilder(FFPROBE.toString(), "-v", "error", "-select_streams", "v:0",
                "-count_frames", "-show_entries", "stream=codec_name,width,height,nb_read_frames:format=duration",
                "-of", "default=noprint_wrappers=1", file.toString())
                .redirectErrorStream(true).start();
        String text = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(text).isZero();
        java.util.Map<String, String> values = new java.util.HashMap<>();
        text.lines().filter(l -> l.contains("=")).forEach(l -> {
            String[] kv = l.split("=", 2);
            values.put(kv[0], kv[1]);
        });
        return new Probe(values.get("codec_name"),
                Integer.parseInt(values.get("width")), Integer.parseInt(values.get("height")),
                Double.parseDouble(values.get("duration")), Integer.parseInt(values.get("nb_read_frames")));
    }

    private record Probe(String codecName, int width, int height, double durationSeconds, int decodedFrames) {}

    private static TimelineDocument document(String artifactId, String contentDigestHex) {
        TimelineClip clip = new TimelineClip(
                "clip-0", "stream-0", artifactId, contentDigestHex,
                MediaTime.ofMillis(0), MediaTime.ofMillis(1000),
                MediaTime.ofMillis(0), MediaTime.ofMillis(1000),
                "MEDIA_STREAM",
                ConstantRateTemporalMapping.of(1, 1, PlaybackDirection.FORWARD));
        return new TimelineDocument(
                TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track-1", "v1", TrackType.VIDEO, List.of(clip))),
                TimelineMetadata.empty(), AudioMix.EMPTY, List.of(), List.of());
    }

    private static StorageNamespace sourceNamespace() {
        return new StorageNamespace(TENANT, PROJECT, NamespaceClass.SOURCE,
                RegionPolicy.SINGLE_REGION, DataClassification.INTERNAL);
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void stage(String label) {
        System.out.println("[FR-E2E] " + label);
    }
}
