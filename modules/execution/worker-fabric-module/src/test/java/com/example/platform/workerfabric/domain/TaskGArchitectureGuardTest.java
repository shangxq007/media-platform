package com.example.platform.workerfabric.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Complete mechanical zero-guard matrix for Roadmap #22 Epoch 3 Task G.
 *
 * <p>Correction 3 repository-wide structural scan evidence:
 *
 * <ul>
 *   <li>{@code EXECUTION_LIFECYCLE_MUTATION_OUTSIDE_WORKER_FABRIC_COUNT}: active Spring authority
 *       annotations plus lease/task field types and lifecycle-state mutation structure.
 *   <li>{@code RENDER_SPECIFIC_RUNTIME_AUTHORITY_COUNT}: active Spring authority annotations in
 *       render farm code plus registration/heartbeat/claim endpoint or persistence structure.
 *   <li>{@code WORKER_RUNTIME_HOST_CAPACITY_AUTHORITY_COUNT}: record components, field declarations,
 *       and maps whose types bind host capacity to a WorkerRuntime identity.
 *   <li>{@code ROADMAP_23_GLOBAL_OPTIMIZER_IMPLEMENTATION_COUNT}: every production Java type and
 *       method definition naming global/DRF/fairness/cost/deadline/locality/GPU-packing execution
 *       optimization.
 * </ul>
 *
 * <p>The expected manifested count for each scan is zero. Existing worker-fabric-local reflection
 * and source guards remain below as independent, narrower checks.
 */
class TaskGArchitectureGuardTest {

    private static final Path REPO_ROOT = repoRoot();
    private static final Path WORKER_MAIN = REPO_ROOT.resolve("modules/execution/worker-fabric-module/src/main/java");
    private static final Path WORKER_DOMAIN =
            WORKER_MAIN.resolve("com/example/platform/workerfabric/domain");
    private static final Path WORKER_INFRASTRUCTURE =
            WORKER_MAIN.resolve("com/example/platform/workerfabric/infrastructure");
    private static final Path STATIC_MAIN = REPO_ROOT.resolve("modules/rendering/media-execution-plan-module/src/main/java");

    private static final Pattern TYPE_DEFINITION = Pattern.compile(
            "(?m)^\\s*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed)\\s+)*"
                    + "(?:class|interface|record|enum)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\b");
    private static final Pattern WORKER_RUNTIME_SCOPED_CAPACITY_DECLARATION = Pattern.compile(
            "(?i)\\b(?:HostResourceSnapshot|SchedulableCapacity|CapacitySnapshot|ReservedResources)"
                    + "\\s+(?:workerRuntime(?:Host)?(?:Capacity|ResourceSnapshot)|"
                    + "runtimeScoped(?:Host)?Capacity|capacityByWorkerRuntime|"
                    + "hostCapacityByWorkerRuntime)\\b");
    private static final Pattern WORKER_RUNTIME_CAPACITY_MAP = Pattern.compile(
            "(?s)\\bMap\\s*<\\s*WorkerRuntime(?:Id|IncarnationId)\\s*,\\s*"
                    + "(?:HostResourceSnapshot|SchedulableCapacity|CapacitySnapshot|ReservedResources)\\b");
    private static final Pattern ACTIVE_SPRING_AUTHORITY = Pattern.compile(
            "(?m)^\\s*@(RestController|Controller|Service|Repository|Component)\\b");
    private static final Pattern EXECUTION_AUTHORITY_FIELD_TYPE = Pattern.compile(
            "(?s)\\b(?:PlatformTask|RenderJobLeaseRecord|JobLeaseRepository(?:\\.JobLease)?|"
                    + "RenderJobQueue|RenderWorkerService|TaskLease|ExecutionAttempt|"
                    + "ExecutionAssignment|Reservation)\\s+[A-Za-z_$][A-Za-z0-9_$]*\\b"
                    + "|\\b(?:RENDER_JOB_LEASE|PLATFORM_TASK)\\.(?:STATUS|STARTED_AT|COMPLETED_AT)\\b");
    private static final Pattern EXECUTION_LIFECYCLE_MUTATION = Pattern.compile(
            "(?s)(?:\\.set\\([^\\n]*(?:STATUS|STATE)[^\\n]*"
                    + "(?:COMPLETED|FAILED|LEASED|EXPIRED|RELEASED|RECOVERY_HOLD|QUEUED)"
                    + "|\\b(?:completeTask|failTask|expireLease|expireStaleLeases|renewLease|"
                    + "claimNextJob|leaseAndRun|resetStaleLeases|markCompleted|markFailed)\\s*\\()");
    private static final Pattern RENDER_RUNTIME_ENDPOINT_STRUCTURE = Pattern.compile(
            "(?s)@RequestMapping\\([^)]*render-workers[^)]*\\).*"
                    + "@PostMapping\\([^)]*(?:register|heartbeat|claim|leases)[^)]*\\)");
    private static final Pattern RENDER_RUNTIME_PERSISTENCE_STRUCTURE = Pattern.compile(
            "(?s)\\b(?:RENDER_WORKER|RENDER_JOB_LEASE)\\.(?:STATUS|WORKER_ID|LEASE_ID)\\b.*"
                    + "(?:\\.update\\(|\\.insertInto\\()");
    private static final Pattern RENDER_RUNTIME_DEPENDENCY_STRUCTURE = Pattern.compile(
            "(?s)private\\s+final\\s+(?:RenderWorkerService|RenderWorkerRegistryService|"
                    + "RenderWorkerRepository|RenderJobLeaseService|RenderJobLeaseRepository|"
                    + "JobLeaseRepository|RenderJobQueue)\\s+[A-Za-z_$][A-Za-z0-9_$]*\\b");
    private static final Pattern ROADMAP_23_OPTIMIZER_TYPE = Pattern.compile(
            "(?i)^(?:(?:Roadmap23|Global|CrossProvider|DominantResourceFairness|DominantResource|"
                    + "Drf|FairShare|Fairness|Fair|Cost|Deadline|Locality|GpuPacking|GpuPack)"
                    + "[A-Za-z0-9_$]*(?:Optimizer|Scheduler|Matcher|Planner)"
                    + "|(?:Execution|Work|Placement)[A-Za-z0-9_$]*(?:DominantResourceFairness|"
                    + "DominantResource|Drf|FairShare|Fairness|Fair|Cost|Deadline|Locality|"
                    + "GpuPacking|GpuPack)"
                    + "[A-Za-z0-9_$]*(?:Optimizer|Scheduler|Matcher|Planner))$");
    private static final Pattern ROADMAP_23_OPTIMIZER_METHOD = Pattern.compile(
            "\\b(?:optimizeGlobalPlacement|optimizeGlobalSchedule|applyDominantResourceFairness|"
                    + "applyDrf|optimizeFairness|optimizeCostPlacement|optimizeDeadlinePlacement|"
                    + "optimizeLocality|scheduleByDeadline|rankByCost|selectForLocality|"
                    + "selectByFairShare|packGpus|packGpuDevices)\\s*\\(");

    private static final List<String> RUNTIME_STATE_TOKENS = List.of(
            "WorkerRuntimeId",
            "WorkerRuntimeIncarnationId",
            "PhysicalHostId",
            "PhysicalHostIncarnationId",
            "HostResourceSnapshot",
            "SchedulableCapacity",
            "DeviceId",
            "ExecutionBackend",
            "ExecutionAssignment",
            "Reservation",
            "TaskLease",
            "ExecutionAttempt",
            "ExecutionOwnershipGeneration",
            "ProviderProbeResult",
            "ObservedUsage");

    @Test
    void renderSpecificRuntimeAuthorityCountIsZero() {
        assertThat(activeRenderRuntimeAuthorities())
                .as("RENDER_SPECIFIC_RUNTIME_AUTHORITY_COUNT=0; structural scan="
                        + "**/src/main/java/**/*.java for Spring authority annotations plus "
                        + "render-worker endpoint/persistence behavior")
                .isEmpty();

        String source = javaSources(WORKER_MAIN);
        assertThat(source)
                .doesNotContain(
                        "com.example.platform.render",
                        "RenderJobLease",
                        "RenderFarmWorkerController",
                        "RenderProvider");
    }

    @Test
    void executionLifecycleStateMutationOutsideWorkerFabricCountIsZero() {
        assertThat(activeExecutionLifecycleAuthoritiesOutsideWorkerFabric())
                .as("EXECUTION_LIFECYCLE_MUTATION_OUTSIDE_WORKER_FABRIC_COUNT=0; "
                        + "structural scan=**/src/main/java/**/*.java excluding worker-fabric "
                        + "for Spring authority annotations + lease/task field types + "
                        + "completion/failure/expiry state mutation")
                .isEmpty();
    }

    @Test
    void hostResourceSnapshotGenerationRegressionAcceptanceCountIsZero() {
        String registration = source(WORKER_INFRASTRUCTURE.resolve(
                "JooqWorkerFabricRegistrationBoundary.java"));
        String migration = source(REPO_ROOT.resolve(
                "applications/platform-app/src/main/resources/db/migration/V1__baseline.sql"));
        assertThat(registration)
                .contains(
                        "wf_host_snapshot_generation_authority.current_generation",
                        "< excluded.current_generation",
                        "strictly greater than durable authority");
        assertThat(migration)
                .contains(
                        "wf_reject_snapshot_generation_regression",
                        "new.current_generation <= old.current_generation",
                        "wf_host_snapshot_publication_immutable",
                        "before update or delete on wf_host_resource_snapshot",
                        "wf_snapshot_device_membership_immutable",
                        "before update or delete on wf_host_resource_snapshot_device",
                        "wf_snapshot_device_insert_during_publication",
                        "publication_transaction_id <> txid_current()");
    }

    @Test
    void workerRuntimeHostCapacityAuthorityCountIsZero() {
        assertThat(workerRuntimeHostCapacityAuthorityDefinitions())
                .as("WORKER_RUNTIME_HOST_CAPACITY_AUTHORITY_COUNT=0; "
                        + "scan=**/src/main/java/**/*.java")
                .isEmpty();

        assertRecordComponentsExclude(
                WorkerRuntimeDescriptor.class,
                CapacitySnapshot.class,
                HostResourceSnapshot.class,
                SchedulableCapacity.class,
                ReservedResources.class);
        assertRecordComponentsExclude(
                WorkerRuntimeAvailability.class,
                CapacitySnapshot.class,
                HostResourceSnapshot.class,
                SchedulableCapacity.class,
                ReservedResources.class);
    }

    @Test
    void workerReportedCapacityOverridesCentralReservationCountIsZero() {
        String source = source(WORKER_DOMAIN.resolve("SchedulableCapacity.java"));
        assertThat(source)
                .contains(
                        "STATIC_CAPACITY - ACTIVE_RESERVATIONS - RECOVERY_HOLD_RESERVATIONS",
                        "unavailable.add(active)",
                        "unavailable.add(recoveryHold)",
                        "observationContradictsStaticCapacity(snapshot)")
                .doesNotContain("observedUsage().cpu", "observedUsage().memory");
    }

    @Test
    void perRuntimeHostCapacityDuplicationCountIsZero() {
        assertRecordComponentsExclude(
                SchedulableCapacity.class,
                WorkerRuntimeId.class,
                WorkerRuntimeIncarnationId.class,
                WorkerRuntimeAvailability.class,
                WorkerRuntimeReporterRef.class);
    }

    @Test
    void deviceCapacityWorkerScopedDuplicationCountIsZero() {
        assertThat(componentTypes(DeviceResourceCapacity.class))
                .contains(DeviceId.class)
                .doesNotContain(WorkerRuntimeId.class, WorkerRuntimeIncarnationId.class);
        assertThat(componentTypes(CapacitySnapshot.class))
                .doesNotContain(WorkerRuntimeId.class, WorkerRuntimeIncarnationId.class);
    }

    @Test
    void hostResourceSnapshotWithoutHostIdentityCountIsZero() {
        assertThat(componentTypes(HostResourceSnapshot.class)).contains(PhysicalHostId.class);
    }

    @Test
    void hostResourceSnapshotWithoutHostIncarnationCountIsZero() {
        assertThat(componentTypes(HostResourceSnapshot.class))
                .contains(PhysicalHostIncarnationId.class);
    }

    @Test
    void schedulableCapacityCrossHostSnapshotAcceptanceCountIsZero() {
        assertThat(source(WORKER_DOMAIN.resolve("SchedulableCapacity.java")))
                .contains(
                        "validateHostSnapshot(snapshot, hostAvailability)",
                        "hostAvailability.matchesCurrentIncarnation(",
                        "reservation host scope does not match host resource snapshot");
    }

    @Test
    void staleHostIncarnationAssignmentAcceptanceCountIsZero() {
        assertThat(componentTypes(ExecutionAssignment.class))
                .contains(PhysicalHostId.class, PhysicalHostIncarnationId.class);
        assertThat(source(WORKER_DOMAIN.resolve("CentralWorkMatcher.java")))
                .contains(
                        "requestWork.physicalHostIncarnationId()",
                        "RequestWorkFailureReason.HOST_INCARNATION_MISMATCH");
    }

    @Test
    void staleRuntimeIncarnationAssignmentAcceptanceCountIsZero() {
        assertThat(componentTypes(ExecutionAssignment.class))
                .contains(WorkerRuntimeId.class, WorkerRuntimeIncarnationId.class);
        assertThat(source(WORKER_DOMAIN.resolve("CentralWorkMatcher.java")))
                .contains(
                        "requestWork.workerRuntimeIncarnationId()",
                        "RequestWorkFailureReason.RUNTIME_INCARNATION_MISMATCH");
    }

    @Test
    void multipleActivePlacementAuthoritiesPerTaskCountIsZero() {
        assertThat(source(WORKER_DOMAIN.resolve("ExecutionBackendSelectionSet.java")))
                .contains(
                        "unique.putIfAbsent(selection.executableTaskId(), selection)",
                        "ONE_WORKLOAD_ONE_ACTIVE_PLACEMENT_AUTHORITY_V1");
    }

    @Test
    void openCuePlatformHostPlacementAuthorityCountIsZero() {
        assertRecordComponentsExclude(
                OpenCueFarmBackend.class,
                PhysicalHostId.class,
                PhysicalHostIncarnationId.class,
                WorkerRuntimeId.class,
                WorkerRuntimeIncarnationId.class,
                DeviceId.class);
        assertRecordComponentsExclude(
                OpenCueBackendExecutionHandle.class,
                PhysicalHostId.class,
                PhysicalHostIncarnationId.class,
                WorkerRuntimeId.class,
                WorkerRuntimeIncarnationId.class,
                DeviceId.class);
        assertThat(ExecutionBackend.OPEN_CUE_FARM.placementAuthorityScope())
                .isEqualTo(PlacementAuthorityScope.BACKEND_DELEGATED);
    }

    @Test
    void openCueRqdAsCanonicalWorkerRuntimeCountIsZero() {
        assertThat(javaSourcesWithFileNamePrefix(WORKER_DOMAIN, "OpenCue"))
                .doesNotContain("RQD", "Rqd", "WorkerRuntimeId", "WorkerRuntimeIncarnationId");
    }

    @Test
    void remoteProviderFakePhysicalHostCountIsZero() {
        remoteProviderRecords().forEach(type -> assertRecordComponentsExclude(
                type, PhysicalHostId.class, PhysicalHostIncarnationId.class));
    }

    @Test
    void remoteProviderFakeWorkerRuntimeCountIsZero() {
        remoteProviderRecords().forEach(type -> assertRecordComponentsExclude(
                type, WorkerRuntimeId.class, WorkerRuntimeIncarnationId.class));
    }

    @Test
    void remoteProviderNativeTaskLeaseCountIsZero() {
        remoteProviderRecords().forEach(type -> assertRecordComponentsExclude(
                type, TaskLease.class, LeaseId.class, ReservationId.class));
    }

    @Test
    void executionAssignmentProviderRebindCountIsZero() {
        assertRecordComponentsExclude(ExecutionAssignment.class, ProviderBindingPin.class);
        assertThat(componentNames(ExecutionAssignment.class))
                .noneMatch(name -> name.matches("(?i).*(provider|binding|implementation).*"));
    }

    @Test
    void duplicateActiveNativeLeaseCountIsZero() {
        assertThat(source(repoRoot().resolve(
                "applications/platform-app/src/main/resources/db/migration/V1__baseline.sql")))
                .contains(
                        "create unique index ux_wf_one_active_native_lease_per_task",
                        "on wf_task_lease (task_id) where active");
    }

    @Test
    void leaseExpiryImmediateResourceReleaseCountIsZero() {
        String lifecycle = source(WORKER_INFRASTRUCTURE.resolve("JooqExecutionLifecycleBoundary.java"));
        String expiry = methodRegion(lifecycle, "expireLease", "disconnectWorker");
        assertThat(expiry)
                .contains("ReservationState.RECOVERY_HOLD")
                .doesNotContain("ReservationState.RELEASED");
    }

    @Test
    void recoveryHoldSchedulableCapacityCountIsZero() {
        assertThat(new Reservation(
                                ReservationId.of("task-g-reservation"),
                                PhysicalHostId.of("task-g-host"),
                                ReservationKind.TASK,
                                ReservedResources.none(),
                                ReservationState.RECOVERY_HOLD)
                        .keepsCapacityUnavailable())
                .isTrue();
        assertThat(source(WORKER_DOMAIN.resolve("SchedulableCapacity.java")))
                .contains("unavailable.add(recoveryHold)");
    }

    @Test
    void staleGenerationAuthoritativeCompletionCountIsZero() {
        assertThat(componentTypes(ExecutionObservation.class))
                .contains(ExecutionAttemptId.class, ExecutionOwnershipGeneration.class);
        assertThat(source(WORKER_INFRASTRUCTURE.resolve("JooqAtomicAssignmentGrantBoundary.java")))
                .contains(
                        "o.current_attempt_id = a.attempt_id",
                        "o.current_generation = a.generation",
                        "StaleOwnershipGenerationException");
    }

    @Test
    void backendSuccessEqualsTaskCompletedCountIsZero() {
        String source = source(WORKER_DOMAIN.resolve("CompletionFence.java"));
        assertThat(source)
                .contains(
                        "expectedOutputValidation().isValid()",
                        "artifactCommitEvidencePort.committedEvidenceFor(evidence)",
                        "completionAuthorityPort.completeIfCurrent(evidence");
        assertThat(source.indexOf("committedEvidenceFor(evidence)"))
                .isLessThan(source.indexOf("completeIfCurrent(evidence"));
    }

    @Test
    void messageQueueExecutionStateAuthorityCountIsZero() {
        assertRecordComponentsExclude(
                DurableDeliveryPort.DeliveryReceipt.class,
                ExecutionAttemptState.class,
                CompletionDecision.class,
                ExecutableTaskId.class);
        assertRecordComponentsExclude(
                OutboxDeliveryIntent.class,
                ExecutionAttemptState.class,
                CompletionDecision.class,
                ExecutableTaskId.class);
    }

    @Test
    void serverlessExecutionStateAuthorityCountIsZero() {
        assertThat(importCount(javaSources(WORKER_MAIN), "(?i)(cloudflare|aws\\.lambda|serverless)"))
                .isZero();
    }

    @Test
    void camelExecutionStateAuthorityCountIsZero() {
        assertThat(importCount(javaSources(WORKER_MAIN), "org\\.apache\\.camel"))
                .isZero();
    }

    @Test
    void executionObservationDirectDbAuthorityCountIsZero() {
        String observationSources = source(WORKER_DOMAIN.resolve("ExecutionObservation.java"))
                + source(WORKER_DOMAIN.resolve("ExecutionObservationIngestionPort.java"));
        assertThat(observationSources)
                .doesNotContain("org.jooq", "java.sql", "DSLContext", "JdbcTemplate");
    }

    @Test
    void etgRuntimeStateFieldCountIsZero() {
        assertStaticTypeHasNoRuntimeState(
                "com/example/platform/execution/taskgraph/ProviderBoundExecutableTaskGraph.java");
        assertStaticTypeHasNoRuntimeState(
                "com/example/platform/execution/taskgraph/ExecutableTask.java");
    }

    @Test
    void physicalExecutionPlanRuntimeStateFieldCountIsZero() {
        assertStaticTypeHasNoRuntimeState(
                "com/example/platform/execution/planning/PhysicalExecutionPlan.java");
    }

    @Test
    void providerFeasibilityViewRuntimeStateFieldCountIsZero() {
        assertStaticTypeHasNoRuntimeState(
                "com/example/platform/execution/compatibility/ProviderFeasibilityView.java");
    }

    @Test
    void roadmap23GlobalOptimizerImplementationCountIsZero() {
        Pattern definition = Pattern.compile(
                "(?m)^(?:public\\s+)?(?:final\\s+)?(?:class|interface|record|enum)\\s+"
                        + "(?:GlobalOptimizer|Roadmap23\\w*Optimizer)\\b");
        assertThat(allProductionJavaFiles().stream()
                        .map(TaskGArchitectureGuardTest::source)
                        .filter(text -> definition.matcher(text).find()))
                .isEmpty();

        Set<String> semanticImplementations = new TreeSet<>(
                typeDefinitionsMatching(ROADMAP_23_OPTIMIZER_TYPE));
        allProductionJavaFiles().forEach(path -> {
            String executableSource = stripComments(source(path));
            if (ROADMAP_23_OPTIMIZER_METHOD.matcher(executableSource).find()) {
                semanticImplementations.add(relative(path) + "#optimizer-method");
            }
        });
        assertThat(semanticImplementations)
                .as("ROADMAP_23_GLOBAL_OPTIMIZER_IMPLEMENTATION_COUNT=0; "
                        + "scan=**/src/main/java/**/*.java")
                .isEmpty();
    }

    @Test
    void productionJavaDiscoveryDetectsCanonicalModuleForbiddenContent(@TempDir Path repositoryRoot)
            throws IOException {
        Path forbidden = writeJava(
                repositoryRoot,
                "canonical-module/src/main/java/example/GlobalOptimizer.java",
                "final class GlobalOptimizer {}\n");

        assertThat(typeDefinitionsMatching(repositoryRoot, ROADMAP_23_OPTIMIZER_TYPE))
                .containsExactly(relative(repositoryRoot, forbidden) + "#GlobalOptimizer");
    }

    @Test
    void productionJavaDiscoveryExcludesAdministrativeWorktreeContent(@TempDir Path repositoryRoot)
            throws IOException {
        writeJava(
                repositoryRoot,
                ".worktrees/child/module/src/main/java/example/GlobalOptimizer.java",
                "final class GlobalOptimizer {}\n");

        assertThat(typeDefinitionsMatching(repositoryRoot, ROADMAP_23_OPTIMIZER_TYPE)).isEmpty();
    }

    @Test
    void productionJavaDiscoveryExcludesGitAdministrativeStorage(@TempDir Path repositoryRoot)
            throws IOException {
        writeJava(
                repositoryRoot,
                ".git/administrative/src/main/java/example/GlobalOptimizer.java",
                "final class GlobalOptimizer {}\n");

        assertThat(typeDefinitionsMatching(repositoryRoot, ROADMAP_23_OPTIMIZER_TYPE)).isEmpty();
    }

    @Test
    void productionJavaDiscoveryExcludesBuildOutput(@TempDir Path repositoryRoot)
            throws IOException {
        writeJava(
                repositoryRoot,
                "module/build/generated/src/main/java/example/GlobalOptimizer.java",
                "final class GlobalOptimizer {}\n");

        assertThat(typeDefinitionsMatching(repositoryRoot, ROADMAP_23_OPTIMIZER_TYPE)).isEmpty();
    }

    @Test
    void productionJavaDiscoveryDetectsNestedNewModuleForbiddenContent(@TempDir Path repositoryRoot)
            throws IOException {
        Path forbidden = writeJava(
                repositoryRoot,
                "components/nested/new-module/src/main/java/example/GlobalOptimizer.java",
                "final class GlobalOptimizer {}\n");

        assertThat(typeDefinitionsMatching(repositoryRoot, ROADMAP_23_OPTIMIZER_TYPE))
                .containsExactly(relative(repositoryRoot, forbidden) + "#GlobalOptimizer");
    }

    @Test
    void productionJavaDiscoveryScansAdministrativeRootLookalikes(@TempDir Path repositoryRoot)
            throws IOException {
        Path worktreesLookalike = writeJava(
                repositoryRoot,
                ".worktrees-backup/module/src/main/java/example/GlobalOptimizer.java",
                "final class GlobalOptimizer {}\n");
        Path gitLookalike = writeJava(
                repositoryRoot,
                ".git-shadow/module/src/main/java/example/CostOptimizer.java",
                "final class CostOptimizer {}\n");

        assertThat(typeDefinitionsMatching(repositoryRoot, ROADMAP_23_OPTIMIZER_TYPE))
                .containsExactly(
                        relative(repositoryRoot, gitLookalike) + "#CostOptimizer",
                        relative(repositoryRoot, worktreesLookalike) + "#GlobalOptimizer");
    }

    @Test
    void productionJavaDiscoveryIsMateriallyPopulated() {
        assertThat(allProductionJavaFiles()).hasSizeGreaterThan(100);
    }

    @Test
    void retiredRenderLeaseMechanicsCannotReturnInAnotherPackage() {
        var renderMain = REPO_ROOT.resolve("modules/rendering/render-module/src/main/java");
        assertThat(WORKER_DOMAIN.resolve("TaskLease.java")).isRegularFile();
        assertThat(WORKER_INFRASTRUCTURE.resolve("JooqExecutionLifecycleBoundary.java")).isRegularFile();
        assertThat(productionJavaFiles(renderMain)).isNotEmpty();
        assertThat(retiredRenderLeaseMechanics(renderMain))
                .as("The Render module cannot recreate an independent lease or compensation authority")
                .isEmpty();
    }

    @Test
    void renderLeaseGuardDetectsAllFormerMechanics(@TempDir Path sourceRoot) throws IOException {
        var moved = Files.createDirectories(sourceRoot.resolve("other/packageName"));
        Files.writeString(moved.resolve("Record.java"), "record Record(long leaseVersion, String heartbeatTokenHash) {}");
        Files.writeString(moved.resolve("Repository.java"),
                "class Repository { DSLContext db; RenderJobLeaseRecord current; }");
        Files.writeString(moved.resolve("Service.java"),
                "class Service { private final RenderJobLeaseRepository repo; RenderJobLeaseRecord current; }");
        Files.writeString(moved.resolve("Compensation.java"),
                "class Compensation { private final RenderJobLeaseService service; void expireStaleLeases() {} }");
        Files.writeString(moved.resolve("Status.java"), "enum Status { CLAIMED, RENEWED, RELEASED, EXPIRED, FAILED }");
        Files.writeString(moved.resolve("Unrelated.java"), "record Unrelated(long leaseVersion) {}");
        assertThat(retiredRenderLeaseMechanics(sourceRoot)).containsExactlyInAnyOrder(
                "other/packageName/Record.java", "other/packageName/Repository.java",
                "other/packageName/Service.java", "other/packageName/Compensation.java", "other/packageName/Status.java");
    }

    @Test
    void platformTaskIsDeliveryCoordinationWithoutExecutionLifecycleAuthority() {
        assertThat(platformTaskDeliveryCoordinationSurfaces())
                .as("PLATFORM_TASK_DELIVERY_COORDINATION_SURFACE_COUNT=4; structural scan uses "
                        + "PlatformTask field/parameter/return types, not filenames")
                .hasSize(4);
        assertThat(activePlatformTaskExecutionAuthorities())
                .as("LEGACY_PLATFORM_TASK_EXECUTION_AUTHORITY_COUNT=0; active annotated types "
                        + "contain no leasing/completion/failure/expiry mutation")
                .isEmpty();
    }

    @Test
    void realProviderHostAndRevisionSubmissionReplaceLegacyExamples() {
        assertThat(REPO_ROOT.resolve("applications/platform-app/src/main/java/com/example/platform/config/render/"
                + "RevisionRenderSubmissionService.java")).isRegularFile();
        assertThat(REPO_ROOT.resolve("providers/provider-plugin-runtime-module/src/main/java/com/example/platform/"
                + "providerplugin/ProviderPluginHost.java")).isRegularFile();
        assertThat(REPO_ROOT.resolve("modules/rendering/render-module/src/main/java/com/example/platform/render/app/"
                + "MultiProviderPipelineService.java")).doesNotExist();
        var extension = REPO_ROOT.resolve("extension-module/src/main/java/com/example/platform/extension");
        for (var removed : List.of("spi/PlatformPluginPoints", "examples/ThirdPartyRenderProviderExtension",
                "examples/DynamicSchedulerTriggerExtension", "examples/CustomPromptRenderExtension",
                "examples/QualityCheckWorkflowStepExtension", "infrastructure/PluginManagerConfiguration",
                "app/ExtensionCatalogService", "app/ExtensionRouter", "app/ExtensionResourceLimiter")) {
            assertThat(extension.resolve(removed + ".java")).doesNotExist();
            assertThat(REPO_ROOT.resolve("providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension")
                    .resolve(removed + ".java")).doesNotExist();
            assertThat(REPO_ROOT.resolve("foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension")
                    .resolve(removed + ".java")).doesNotExist();
        }
    }

    @Test
    void legacyRenderWorkerRuntimeAuthorityCountIsZero() {
        assertThat(activeRenderRuntimeAuthorities())
                .as("LEGACY_RENDER_WORKER_RUNTIME_AUTHORITY_COUNT=0")
                .isEmpty();
    }

    @Test
    void legacyDuplicateExecutionAttemptAuthorityCountIsZero() {
        assertThat(structuralAttemptAuthoritiesOutsideWorkerFabric())
                .as("LEGACY_DUPLICATE_EXECUTION_ATTEMPT_AUTHORITY_COUNT=0; record/field types="
                        + "ExecutionAttemptId+ExecutionOwnershipGeneration+ExecutionAttemptState")
                .isEmpty();
    }

    @Test
    void legacyDuplicateReservationAuthorityCountIsZero() {
        assertThat(structuralReservationAuthoritiesOutsideWorkerFabric())
                .as("LEGACY_DUPLICATE_RESERVATION_AUTHORITY_COUNT=0; record/field types="
                        + "PhysicalHostId+ReservedResources+ReservationState")
                .isEmpty();
    }

    @Test
    void legacyGenericRuntimeProviderGodInterfaceCountIsZero() {
        assertThat(genericRuntimeGodInterfaces())
                .as("LEGACY_GENERIC_RUNTIME_PROVIDER_GOD_INTERFACE_COUNT=0; structural interface "
                        + "scan counts types combining three or more runtime authority field types")
                .isEmpty();
    }

    private static List<Class<?>> remoteProviderRecords() {
        return List.of(
                RemoteProviderBackend.class,
                RemoteProviderExecutionHandle.class,
                RemoteProviderTrustBoundary.IngressContext.class);
    }

    private static Set<Class<?>> componentTypes(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents())
                .map(RecordComponent::getType)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static List<String> componentNames(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();
    }

    private static void assertRecordComponentsExclude(Class<?> recordType, Class<?>... excluded) {
        assertThat(componentTypes(recordType)).doesNotContain(excluded);
    }

    private static void assertStaticTypeHasNoRuntimeState(String relativePath) {
        String source = source(STATIC_MAIN.resolve(relativePath));
        assertThat(RUNTIME_STATE_TOKENS)
                .allSatisfy(token -> assertThat(source).doesNotContain(token));
    }

    private static List<String> typeDefinitionsMatching(Pattern namePattern) {
        return typeDefinitionsMatching(REPO_ROOT, namePattern);
    }

    private static List<String> typeDefinitionsMatching(
            Path repositoryRoot, Pattern namePattern) {
        Set<String> definitions = new TreeSet<>();
        allProductionJavaFiles(repositoryRoot).forEach(path -> {
            var matcher = TYPE_DEFINITION.matcher(stripComments(source(path)));
            while (matcher.find()) {
                if (namePattern.matcher(matcher.group(1)).matches()) {
                    definitions.add(relative(repositoryRoot, path) + "#" + matcher.group(1));
                }
            }
        });
        return List.copyOf(definitions);
    }

    private static Set<String> workerRuntimeHostCapacityAuthorityDefinitions() {
        Set<String> definitions = new TreeSet<>();
        allProductionJavaFiles().forEach(path -> {
            String executableSource = stripComments(source(path));
            if (WORKER_RUNTIME_CAPACITY_MAP.matcher(executableSource).find()) {
                definitions.add(relative(path) + "#worker-runtime-capacity-map");
            }
            if (WORKER_RUNTIME_SCOPED_CAPACITY_DECLARATION.matcher(executableSource).find()) {
                definitions.add(relative(path) + "#worker-runtime-scoped-capacity-field");
            }
        });
        return definitions;
    }

    private static Set<String> activeRenderRuntimeAuthorities() {
        Set<String> authorities = new TreeSet<>();
        Path renderMain = REPO_ROOT.resolve("modules/rendering/render-module/src/main/java");
        productionJavaFiles(renderMain).forEach(path -> {
            String executableSource = stripComments(source(path));
            if (ACTIVE_SPRING_AUTHORITY.matcher(executableSource).find()
                    && (RENDER_RUNTIME_ENDPOINT_STRUCTURE.matcher(executableSource).find()
                            || RENDER_RUNTIME_PERSISTENCE_STRUCTURE.matcher(executableSource)
                                    .find()
                            || RENDER_RUNTIME_DEPENDENCY_STRUCTURE.matcher(executableSource)
                                    .find())) {
                authorities.add(relative(path));
            }
        });
        return authorities;
    }

    private static Set<String> activeExecutionLifecycleAuthoritiesOutsideWorkerFabric() {
        Set<String> authorities = new TreeSet<>();
        allProductionJavaFiles().stream()
                .filter(path -> !path.startsWith(WORKER_MAIN))
                .forEach(path -> {
                    String executableSource = stripComments(source(path));
                    if (ACTIVE_SPRING_AUTHORITY.matcher(executableSource).find()
                            && EXECUTION_AUTHORITY_FIELD_TYPE.matcher(executableSource).find()
                            && EXECUTION_LIFECYCLE_MUTATION.matcher(executableSource).find()) {
                        authorities.add(relative(path));
                    }
                });
        return authorities;
    }

    private static Set<String> activePlatformTaskExecutionAuthorities() {
        Path coordination = REPO_ROOT.resolve(
                "modules/delivery/outbox-event-module/src/main/java/com/example/platform/outbox/coordination");
        return productionJavaFiles(coordination).stream()
                .filter(path -> {
                    String executableSource = stripComments(source(path));
                    return ACTIVE_SPRING_AUTHORITY.matcher(executableSource).find()
                            && EXECUTION_AUTHORITY_FIELD_TYPE.matcher(executableSource).find()
                            && EXECUTION_LIFECYCLE_MUTATION.matcher(executableSource).find();
                })
                .map(TaskGArchitectureGuardTest::relative)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> retiredRenderLeaseMechanics(Path sourceRoot) {
        Set<String> mechanics = new TreeSet<>();
        productionJavaFiles(sourceRoot).forEach(path -> {
            String executableSource = stripComments(source(path));
            boolean persistedLeaseRecord = executableSource.contains("long leaseVersion")
                    && executableSource.contains("String heartbeatTokenHash");
            boolean leaseRepositoryOrServiceDependency =
                    executableSource.matches("(?s).*\\bRenderJobLeaseRecord\\s+[A-Za-z_$].*")
                            && (executableSource.contains("DSLContext")
                                    || executableSource.matches(
                                            "(?s).*private final RenderJobLeaseRepository\\s+.*"));
            boolean compensationDependency = executableSource.matches(
                    "(?s).*private final RenderJobLeaseService\\s+.*expireStaleLeases\\s*\\(.*");
            boolean leaseStateAlgebra = executableSource.matches(
                    "(?s).*\\benum\\s+[A-Za-z_$][A-Za-z0-9_$]*\\s*\\{.*"
                            + "CLAIMED.*RENEWED.*RELEASED.*EXPIRED.*FAILED.*");
            if (persistedLeaseRecord
                    || leaseRepositoryOrServiceDependency
                    || compensationDependency
                    || leaseStateAlgebra) {
                mechanics.add(relative(sourceRoot, path));
            }
        });
        return mechanics;
    }

    private static Set<String> platformTaskDeliveryCoordinationSurfaces() {
        Path coordination = REPO_ROOT.resolve(
                "modules/delivery/outbox-event-module/src/main/java/com/example/platform/outbox/coordination");
        return productionJavaFiles(coordination).stream()
                .filter(path -> Pattern.compile(
                                "(?s)(?:\\brecord\\s+PlatformTask\\s*\\(|"
                                        + "\\bPlatformTask\\s+[A-Za-z_$][A-Za-z0-9_$]*\\b)")
                        .matcher(stripComments(source(path)))
                        .find())
                .map(TaskGArchitectureGuardTest::relative)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> structuralAttemptAuthoritiesOutsideWorkerFabric() {
        return structuralAuthoritiesOutsideWorkerFabric(
                List.of("ExecutionAttemptId", "ExecutionOwnershipGeneration", "ExecutionAttemptState"));
    }

    private static Set<String> structuralReservationAuthoritiesOutsideWorkerFabric() {
        return structuralAuthoritiesOutsideWorkerFabric(
                List.of("PhysicalHostId", "ReservedResources", "ReservationState"));
    }

    private static Set<String> structuralAuthoritiesOutsideWorkerFabric(List<String> fieldTypes) {
        return allProductionJavaFiles().stream()
                .filter(path -> !path.startsWith(WORKER_MAIN))
                .filter(path -> {
                    String executableSource = stripComments(source(path));
                    return executableSource.matches("(?s).*(?:record|class)\\s+.*")
                            && fieldTypes.stream().allMatch(type -> Pattern.compile(
                                            "\\b" + Pattern.quote(type)
                                                    + "\\s+[A-Za-z_$][A-Za-z0-9_$]*\\b")
                                    .matcher(executableSource)
                                    .find());
                })
                .map(TaskGArchitectureGuardTest::relative)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> genericRuntimeGodInterfaces() {
        List<String> authorityTypes = List.of(
                "ExecutionAssignment",
                "ExecutionAttempt",
                "TaskLease",
                "Reservation",
                "SchedulableCapacity",
                "WorkerRuntimeId");
        return allProductionJavaFiles().stream()
                .filter(path -> stripComments(source(path)).matches("(?s).*\\binterface\\s+.*"))
                .filter(path -> authorityTypes.stream()
                                .filter(type -> Pattern.compile("\\b" + type + "\\b")
                                        .matcher(stripComments(source(path)))
                                        .find())
                                .count()
                        >= 3)
                .map(TaskGArchitectureGuardTest::relative)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static int importCount(String source, String importedAuthorityPattern) {
        Pattern pattern = Pattern.compile("(?m)^import\\s+.*" + importedAuthorityPattern + ".*;");
        int count = 0;
        var matcher = pattern.matcher(source);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static String methodRegion(String source, String startMethod, String nextMethod) {
        int startName = source.indexOf(startMethod);
        int endName = source.indexOf(nextMethod, startName + startMethod.length());
        int start = source.lastIndexOf("\n    ", startName);
        int end = source.lastIndexOf("\n    ", endName);
        if (start < 0 || end <= start) {
            throw new IllegalStateException("method source boundary not found");
        }
        return source.substring(start, end);
    }

    private static String javaSourcesWithFileNamePrefix(Path root, String prefix) {
        return productionJavaFiles(root).stream()
                .filter(path -> path.getFileName().toString().startsWith(prefix))
                .map(TaskGArchitectureGuardTest::source)
                .collect(Collectors.joining("\n"));
    }

    private static String javaSources(Path root) {
        return productionJavaFiles(root).stream()
                .map(TaskGArchitectureGuardTest::source)
                .collect(Collectors.joining("\n"));
    }

    private static List<Path> allProductionJavaFiles() {
        return allProductionJavaFiles(REPO_ROOT);
    }

    private static List<Path> allProductionJavaFiles(Path repositoryRoot) {
        Path normalizedRepositoryRoot = repositoryRoot.toAbsolutePath().normalize();
        Path administrativeWorktreesRoot =
                normalizedRepositoryRoot.resolve(".worktrees").normalize();
        Path gitAdministrativeRoot = normalizedRepositoryRoot.resolve(".git").normalize();
        List<Path> productionJavaFiles = new ArrayList<>();
        try {
            Files.walkFileTree(normalizedRepositoryRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(
                        Path directory, BasicFileAttributes attributes) {
                    Path normalizedDirectory = directory.toAbsolutePath().normalize();
                    if (isAtOrBelow(normalizedDirectory, administrativeWorktreesRoot)
                            || isAtOrBelow(normalizedDirectory, gitAdministrativeRoot)
                            || isBuildOutput(normalizedRepositoryRoot, normalizedDirectory)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    Path normalizedFile = file.toAbsolutePath().normalize();
                    if (attributes.isRegularFile()
                            && normalizedFile.getFileName().toString().endsWith(".java")
                            && isProductionJavaSource(normalizedRepositoryRoot, normalizedFile)) {
                        productionJavaFiles.add(normalizedFile);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException exception) {
            throw new IllegalStateException("cannot enumerate production Java sources", exception);
        }
        productionJavaFiles.sort(Path::compareTo);
        return List.copyOf(productionJavaFiles);
    }

    private static boolean isProductionJavaSource(Path repositoryRoot, Path path) {
        Path relativePath = repositoryRoot.relativize(path);
        for (int index = 0; index + 3 < relativePath.getNameCount(); index++) {
            if (relativePath.getName(index).toString().equals("src")
                    && relativePath.getName(index + 1).toString().equals("main")
                    && relativePath.getName(index + 2).toString().equals("java")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAtOrBelow(Path path, Path root) {
        return path.equals(root) || path.startsWith(root);
    }

    private static boolean isBuildOutput(Path repositoryRoot, Path path) {
        for (Path segment : repositoryRoot.relativize(path)) {
            if (segment.toString().equals("build")) {
                return true;
            }
        }
        return false;
    }

    private static List<Path> productionJavaFiles(Path root) {
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .toList();
        } catch (IOException exception) {
            throw new IllegalStateException("cannot enumerate production Java sources: " + root, exception);
        }
    }

    private static String source(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException exception) {
            throw new IllegalStateException("cannot read architecture guard source: " + path, exception);
        }
    }

    private static String stripComments(String value) {
        return value.replaceAll("(?s)/\\*.*?\\*/", " ")
                .replaceAll("(?m)//.*$", " ");
    }

    private static String relative(Path path) {
        return relative(REPO_ROOT, path);
    }

    private static String relative(Path repositoryRoot, Path path) {
        return repositoryRoot.relativize(path).toString().replace('\\', '/');
    }

    private static Path writeJava(Path repositoryRoot, String relativePath, String source)
            throws IOException {
        Path path = repositoryRoot.resolve(relativePath);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, source);
    }

    private static Path testDomain() {
        return REPO_ROOT.resolve(
                "modules/execution/worker-fabric-module/src/test/java/com/example/platform/workerfabric/domain");
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("settings.gradle.kts"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("repository root not found");
        }
        return current;
    }

}
