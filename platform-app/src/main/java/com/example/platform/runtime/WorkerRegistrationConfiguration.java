package com.example.platform.runtime;

import com.example.platform.workerfabric.domain.DefaultHostResourceProbe;
import com.example.platform.workerfabric.domain.LocalHostRegistrationLoop;
import com.example.platform.workerfabric.domain.PhysicalHostId;
import com.example.platform.workerfabric.domain.WorkerFabricRegistrationBoundary;
import com.example.platform.workerfabric.domain.WorkerReadinessProbe;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import com.example.platform.runtime.nodes.NativeWorkerInventory;
import com.example.platform.runtime.nodes.WorkerNodeStore;
import com.example.platform.runtime.mediatask.MediaTaskAdmissionEvidenceFactory;
import com.example.platform.providerplugin.ProviderPluginCatalog;
import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.workerfabric.domain.WorkerRuntimeId;
import com.example.platform.workerfabric.domain.WorkerRuntimeIncarnationId;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeRuntimeBinding;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.jooq.DSLContext;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * P2-5b-2a-1-2-R3b-R2: worker-scoped bounded local host/runtime registration.
 *
 * <p>Owner decisions applied: the configuration is worker-profile only, lives in the worker runtime
 * package ({@code com.example.platform.runtime}, added to the worker component scan with explicit
 * owner authorization), and does <b>not</b> assemble {@code HostResourceAgent} — the registration
 * loop is the sole publisher and the snapshot travels inside {@code HostRegistration}.
 *
 * <p>The loop runs on a worker-local timer (10 s fixed delay) and re-registers with a 30 s validity
 * window. A failed tick is logged and never swallowed silently: the previous registration then
 * expires on its own window and the next tick retries the observation.
 */
@Configuration
@ConditionalOnExpression("'${platform.runtime.role:}' == 'WORKER' or '${platform.runtime.role:}' == 'COMBINED'")
@EnableScheduling
public class WorkerRegistrationConfiguration {

    private static final Logger log = LoggerFactory.getLogger(WorkerRegistrationConfiguration.class);

    @Bean
    public PhysicalHostId localPhysicalHostId(WorkerNodeStore store, @Value("${platform.worker.process-queue}") String process) {
        return PhysicalHostId.of(store.ownEnrollment().map(e->e.host()).orElse(process));
    }

    @Bean
    static BeanFactoryPostProcessor nativeProcessQueue(ConfigurableEnvironment environment) {
        String queue="native-"+UUID.randomUUID();
        environment.getPropertySources().addFirst(new MapPropertySource("nativeProcess",Map.of("platform.worker.process-queue",queue)));
        return factory -> {};
    }

    @Bean
    NativeWorkerInventory nativeWorkerInventory(ProviderPluginCatalog catalog, Map<ProviderBindingPin,ProviderNativeRuntimeBinding<?>> bindings,
            MediaTaskAdmissionEvidenceFactory evidence, Clock clock, DefaultHostResourceProbe hostProbe,
            @Value("${platform.worker.approved-implementations:bmf.cpu.v1,ffmpeg.cpu.native-pull.v1}") String approval,
            @Value("${platform.worker.local-policy:}") String localPolicy,
            @Value("${platform.ffmpeg-worker.work-root:/tmp/media-platform-ffmpeg-worker}") String workRoot) {
        Set<String> approved=Arrays.stream(approval.split(",")).map(String::trim).filter(s->!s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        return new NativeWorkerInventory(catalog,bindings.keySet(),evidence,approved,localPolicy.isBlank()?null:Path.of(localPolicy),Path.of(workRoot),clock,hostProbe);
    }

    @Bean
    public DefaultHostResourceProbe defaultHostResourceProbe(
            @Value("${platform.ffmpeg-worker.work-root:/tmp/media-platform-ffmpeg-worker}")
            String workRoot) {
        return DefaultHostResourceProbe.forLocalHost(Path.of(workRoot));
    }

    @Bean
    public WorkerReadinessProbe workerReadinessProbe(
            @Value("${platform.ffmpeg-worker.work-root:/tmp/media-platform-ffmpeg-worker}")
            String workRoot,
            @Value("${platform.ffmpeg-worker.workspace-root:"
                    + "/tmp/media-platform-ffmpeg-worker/plugin-workspace}")
            String workspaceRoot,
            @Value("${platform.ffmpeg-worker.staging-root:/tmp/media-platform-ffmpeg-worker/staging}")
            String stagingRoot,
            @Value("${platform.ffmpeg-worker.sandbox.bwrap:/usr/bin/bwrap}") String bubblewrap) {
        // P1-1A.4 / WORKER_READINESS_EVIDENCE_V1: the bounded-V1 environment probe observes the real
        // execution roots and the sandbox signal reuses the production bubblewrap capability
        // detector. Neither signal is derived from the other.
        return FfmpegWorkerReadinessProbe.of(workRoot, workspaceRoot, stagingRoot, bubblewrap);
    }

    @Bean
    public LocalHostRegistrationLoop localHostRegistrationLoop(
            DefaultHostResourceProbe probe,
            WorkerReadinessProbe workerReadinessProbe,
            WorkerFabricRegistrationBoundary registrationBoundary,
            Clock clock,
            PhysicalHostId localPhysicalHostId, WorkerNodeStore store,
            @Value("${platform.worker.process-queue}") String process) {
        return new LocalHostRegistrationLoop(
                probe, workerReadinessProbe, registrationBoundary, clock, localPhysicalHostId,
                WorkerRuntimeId.of(store.ownEnrollment().map(e->e.id()).orElse(process)),WorkerRuntimeIncarnationId.of(process));
    }

    @Bean
    public com.example.platform.runtime.nodes.NativeWorkerDispatch nativeWorkerDispatch(DSLContext db, WorkerNodeStore store,
            NativeWorkerInventory inventory, LocalHostRegistrationLoop loop,
            FfmpegWorkerPluginConfiguration.RemoteTransport transport) {
        return new com.example.platform.runtime.nodes.NativeWorkerDispatch(db,store,inventory,loop,transport::permits);
    }

    @Bean
    public LocalHostRegistrationScheduler localHostRegistrationScheduler(
            LocalHostRegistrationLoop localHostRegistrationLoop, NativeWorkerInventory inventory, WorkerNodeStore store, DSLContext db,
            PlatformTransactionManager manager, FfmpegWorkerPluginConfiguration.RemoteTransport transport) {
        return new LocalHostRegistrationScheduler(localHostRegistrationLoop,inventory,store,db,new TransactionTemplate(manager),transport);
    }

    /** Worker-local timer; one registration tick every 10 s. */
    public static final class LocalHostRegistrationScheduler {

        private final LocalHostRegistrationLoop loop;

        private final NativeWorkerInventory inventory;
        private final WorkerNodeStore store;
        private final DSLContext db;
        private final TransactionTemplate transactions;
        private final FfmpegWorkerPluginConfiguration.RemoteTransport transport;

        LocalHostRegistrationScheduler(LocalHostRegistrationLoop loop, NativeWorkerInventory inventory, WorkerNodeStore store,
                DSLContext db, TransactionTemplate transactions, FfmpegWorkerPluginConfiguration.RemoteTransport transport) {
            this.transport = transport;
            this.loop=loop;this.inventory=inventory;this.store=store;this.db=db;this.transactions=transactions;
        }

        @Scheduled(fixedDelay = 10_000L)
        public void scheduledRegister() {
            try {
                var node=store.ownEnrollment().orElseThrow(()->new IllegalStateException("Worker login has no trusted enrollment"));
                if(!node.id().equals(loop.workerRuntimeId().value()) || !node.host().equals(loop.physicalHostId().value()))
                    throw new IllegalStateException("Enrollment changed; restart the Worker");
                if (transport.executor() != null) transport.executor().verifyPair();
                var observed=inventory.sample(node);
                transactions.executeWithoutResult(status->{
                    db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 19))",node.host());
                    loop.registerOnce();
                    store.observe(node,loop.workerRuntimeIncarnationId().value(),observed);
                });
            } catch (RuntimeException failure) {
                // Not swallowed: the previous registration expires on its own window and the next
                // tick retries the observation. Nothing is registered from failed evidence.
                log.error("bounded local host registration tick failed", failure);
            }
        }
    }
}
