package com.example.platform.runtime.nodes;

import com.example.platform.runtime.admin.WorkerNodePolicy;
import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.domain.provider.ProviderCanonicalCodec;
import com.example.platform.providerplugin.ProviderPluginCatalog;
import com.example.platform.runtime.mediatask.AdmissionEvidenceProducer;
import com.example.platform.runtime.admin.WorkerNodePolicy.*;
import com.example.platform.workerfabric.domain.*;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeRuntimeBinding;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.*;

/** Samples the launched process and its approved catalog. A device observation never advertises an operator. */
public final class NativeWorkerInventory {
    public record Local(String mode, Set<String> allow, Set<String> exclude, Set<String> disclose,
            Set<String> devices, Set<String> hosts, Integer slots, Long cpuMillicores, Long memoryBytes,
            Long scratchBytes, Boolean drain, Integer maxWidth, Integer maxHeight, Boolean allowCpuFallback) {
        public Local {
            mode=mode==null?"automatic":mode;
            if(!Set.of("automatic","allowlist").contains(mode))throw new IllegalArgumentException("Unknown Worker enablement mode");
            allow=allow==null?Set.of():Set.copyOf(allow);
            exclude=exclude==null?Set.of():Set.copyOf(exclude);
            if(slots!=null&&(slots<1||slots>4096))throw new IllegalArgumentException("Invalid local slot limit");
            if((cpuMillicores!=null&&cpuMillicores<1)||(memoryBytes!=null&&memoryBytes<1)||(scratchBytes!=null&&scratchBytes<1)
                    ||(maxWidth!=null&&maxWidth<1)||(maxHeight!=null&&maxHeight<1))throw new IllegalArgumentException("Invalid local resource limit");
        }
    }
    private final ProviderPluginCatalog catalog;
    private final Set<ProviderBindingPin> bindings;
    private final AdmissionEvidenceProducer evidence;
    private final Set<String> approved;
    private final Path settings, work;
    private final DefaultHostResourceProbe hostProbe;
    private final Clock clock;

    private static final ObjectMapper json=new ObjectMapper();

    public NativeWorkerInventory(ProviderPluginCatalog catalog,Set<ProviderBindingPin> bindings,AdmissionEvidenceProducer evidence,
            Set<String> approved,Path settings,Path work,Clock clock,DefaultHostResourceProbe hostProbe) {
        this.catalog=catalog; this.bindings=Set.copyOf(bindings);this.evidence=evidence;this.approved=Set.copyOf(approved);
        this.hostProbe=hostProbe;this.settings=settings;this.work=work;this.clock=clock;
    }
    public static boolean permitsFallback(Path settings) {
        return !Boolean.FALSE.equals(local(settings).allowCpuFallback());
    }

    static Local local(Path settings) {
        if(settings==null)return new Local(null,null,null,null,null,null,1,null,null,null,false,null,null,null);
        try{return json.readValue(Files.readAllBytes(settings),Local.class);}
        catch(IOException e){throw new IllegalStateException("Worker local policy unavailable");}
    }
    Set<String> usedStages(ProviderBindingPin pin,
            com.example.platform.execution.composition.ExecutableTaskMembership member) {
        var contribution = catalog.find(pin).orElseThrow(() -> new IllegalArgumentException("Unknown provider binding"));
        return contribution instanceof com.example.platform.providerplugin.NativeRuntimePolicy policy
                ? policy.usedStages(member) : Set.of();
    }

    public static String binding(ProviderBindingPin pin) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(ProviderCanonicalCodec.serialize(pin)));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static long cgroup(String name,long fallback) throws IOException {
        Path p=Path.of("/sys/fs/cgroup",name);
        if(!Files.exists(p))return fallback;
        String v=Files.readString(p).trim();
        return v.equals("max")?fallback:Long.parseLong(v);
    }
    private static long cpu() throws IOException {
        long jvm=Runtime.getRuntime().availableProcessors()*1000L;
        Path limit=Path.of("/sys/fs/cgroup/cpu.max");
        if(!Files.exists(limit))return jvm;
        String[] v=Files.readString(limit).trim().split("\\s+");
        return v[0].equals("max")?jvm:Math.min(jvm,1000L*Long.parseLong(v[0])/Long.parseLong(v[1]));
    }
    private static List<String> devices(Local policy) throws IOException {
        var visible=new TreeSet<String>();
        for(Path root:List.of(Path.of("/dev/dri"),Path.of("/dev"))) {
            if(!Files.isDirectory(root))continue;
            try(var entries=Files.list(root)) {
                entries.filter(p->p.getFileName().toString().matches("renderD[0-9]+|nvidia[0-9]+"))
                    .filter(Files::isReadable).filter(p->!Files.isRegularFile(p)).map(p->p.getFileName().toString()).forEach(visible::add);
            }
        }
        if(policy.devices()!=null)visible.retainAll(policy.devices());
        return List.copyOf(visible);
    }
    public Inventory sample(Enrollment node) {
        try {
            return measure(node);
        } catch (RuntimeException unavailable) {
            // Withdraw the complete offer, including previously disclosed facts, on an unreadable policy or probe.
            return new Inventory(List.of(),List.of(),1,true,0,0,0,0,0,"PROBE_FAILED","UNVERIFIED","unknown",null,null,null);
        }
    }
    private Inventory measure(Enrollment node) {
        Local local=local(settings);
        var offers=new ArrayList<Offer>();
        var runtime=WorkerRuntimeId.of(node.id());var host=PhysicalHostId.of(node.host());
        for(var plugin:catalog.contributions()) {
            var pin=plugin.providerBindingPin();var impl=pin.providerImplementationId();String digest=binding(pin);
            var observed=evidence.produce(runtime,host,impl);
            var at=clock.instant();
            var hw=plugin.providerHardwareRequirement();
            var descriptor=new WorkerRuntimeDescriptor(runtime,RuntimeLifecycleKind.EPHEMERAL_TASK,Optional.of(host));
            boolean installed=RuntimeSupportAdvertisementEvaluator.evaluate(descriptor,observed.runtimeSupportAdvertisement(),
                    Optional.of(plugin.workerRuntimeSupportRequirement())).acceptedAsCandidateEvidence();
            boolean verified=bindings.contains(pin)&&installed
                    &&hw.isPresent()&&ProviderHardwareConformanceEvaluator.evaluate(impl,runtime,host,Optional.empty(),
                    hw.get(),observed.providerHardwareObservation(),at).status()==ProviderHardwareConformanceStatus.CAN_RUN
                    &&RuntimeDependencyMatcher.match(impl,runtime,Optional.empty(),plugin.runtimeDependencyRequirements(),
                    observed.runtimeDependencyObservation(),at).status()==RuntimeDependencyMatchStatus.CAN_MATCH;
            var deps=observed.runtimeDependencyObservation().stream().flatMap(o->o.dependencies().stream())
                    .map(x->x.coordinate().value()+" "+x.version().value()).sorted().toList();
            var profile=plugin.resourceProfile();
            for(var support:plugin.providerCapabilityProfile().supportDeclarations()) {
                String cap=support.capabilityId().value();
                if(local.disclose()!=null&&!local.disclose().contains(cap))continue;
                var range=support.contractVersionRange();
                String version=range.min().major()+"."+range.min().minor()+"–"+range.max().major()+"."+range.max().minor();
                var restrictions = plugin instanceof com.example.platform.providerplugin.NativeRuntimePolicy policy
                        ? policy.stageRestrictions(!Boolean.FALSE.equals(local.allowCpuFallback()))
                        : Map.<String,String>of();
                String mandatory = plugin instanceof com.example.platform.providerplugin.NativeRuntimePolicy policy
                        ? policy.mandatoryRestriction(cap, restrictions) : null;
                boolean allowed=mandatory==null && approved.contains(impl.value())&&!local.exclude().contains(cap)
                        &&(local.hosts()==null||local.hosts().contains(node.host()))
                        &&(!local.mode().equals("allowlist")||local.allow().contains(cap));
                boolean ready=verified&&profile.isPresent();
                String reason=!ready?"RUNTIME_UNVERIFIED":mandatory!=null?mandatory:!allowed?"LOCALLY_PROHIBITED":"VERIFIED";
                offers.add(new Offer(cap+"@"+digest,cap,version,impl.value(),digest,ready,allowed,reason,
                        profile.map(p->p.cpuMillicores()).orElse(0L),profile.map(p->p.memoryBytes()).orElse(0L),
                        profile.map(p->p.temporaryStorageBytes()).orElse(0L),deps,restrictions));
            }
        }
        offers.sort(Comparator.comparing(Offer::key));
        try {
            var os=ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
            var fs=Files.getFileStore(work);
            long memory=Math.min(os.getTotalMemorySize(),cgroup("memory.max",Long.MAX_VALUE));
            long groupLimit=cgroup("memory.max",Long.MAX_VALUE);
            long free=Math.min(hostProbe.availableMemoryBytes(),Math.max(0L,groupLimit-cgroup("memory.current",0)));
            return new Inventory(offers,devices(local),Objects.requireNonNullElse(local.slots(),1),Boolean.TRUE.equals(local.drain()),
                    WorkerNodePolicy.cap(cpu(),local.cpuMillicores()),WorkerNodePolicy.cap(memory,local.memoryBytes()),
                    WorkerNodePolicy.cap(fs.getTotalSpace(),local.scratchBytes()),free,fs.getUsableSpace(),local.mode(),Boolean.FALSE.equals(local.allowCpuFallback())?"NO_CPU_FALLBACK":"FALLBACK_PERMITTED",os.getArch(),
                    local.maxWidth(),local.maxHeight(), new Reserved(cpu(),memory,fs.getTotalSpace()));
        }catch(IOException|ArithmeticException ex){throw new IllegalStateException("Worker resource observation failed");}
    }
}
