package com.example.platform.runtime.nodes;

import com.example.platform.execution.taskgraph.ProviderBoundExecutableTaskGraph;
import com.example.platform.runtime.admin.WorkerNodePolicy.*;
import com.example.platform.workerfabric.domain.LocalHostRegistrationLoop;
import com.example.platform.workflow.temporal.mediatask.NativeWorkerRoute;
import io.temporal.activity.Activity;
import io.temporal.failure.ApplicationFailure;
import java.util.*;
import java.util.function.Supplier;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Resolves and admits an existing bound graph. Temporal owns waiting, retries and activity delivery. */
public class NativeWorkerDispatch {
    private final DSLContext db;
    private final WorkerNodeStore store;
    private final NativeWorkerInventory local;
    private final LocalHostRegistrationLoop process;
    public NativeWorkerDispatch(DSLContext db,WorkerNodeStore store,NativeWorkerInventory local,LocalHostRegistrationLoop process) {
        this.db=db;this.store=store;this.local=local;this.process=process;
    }
    public record Demand(String tenant,String project,String work,Set<String> keys,Map<String,Set<String>> stages,int width,int height) {}

    public Demand demand(String tenant,String project,String work,ProviderBoundExecutableTaskGraph graph,int width,int height) {
        var keys=new TreeSet<String>();
        var stages=new HashMap<String,Set<String>>();
        for (var task : graph.tasks()) for (var member : task.memberships()) {
            var unit=member.physicalPlanUnit();
            for (var ref : unit.capabilityRequirementRefs()) {
                String key=ref.declaration().capabilityId().value()+"@"+NativeWorkerInventory.binding(task.providerBindingPin());
                keys.add(key);
                stages.computeIfAbsent(key, ignored -> new TreeSet<>()).addAll(
                        local.usedStages(task.providerBindingPin(),member));
            }
        }
        if(keys.isEmpty())throw new IllegalArgumentException("Bound graph has no capability requirements");
        return new Demand(tenant,project,work,Set.copyOf(keys),Map.copyOf(stages),width,height);
    }

    private String workspace(Demand demand) {
        var id=db.fetchOptional("select workspace_id from identity.project where id=? and tenant_id=?",demand.project(),demand.tenant()).map(r->r.get(0,String.class)).orElse(null);
        if(id==null)throw new IllegalArgumentException("Bound project scope unavailable");
        return id;
    }
    private static String reason(Node node,Demand demand) {
        if(node.inventory()!=null && ((node.inventory().maxWidth()!=null && demand.width()>node.inventory().maxWidth())
                ||(node.inventory().maxHeight()!=null && demand.height()>node.inventory().maxHeight())))return "INPUT_LIMIT";
        if (node.online() && node.inventory()!=null) for (Offer offer : node.inventory().offers()) {
            for (String stage : demand.stages().getOrDefault(offer.key(),Set.of())) {
                String restriction=offer.stageRestrictions().get(stage);
                if (restriction!=null) return restriction;
            }
        }
        return node.unavailable(demand.keys());
    }
    public NativeWorkerRoute select(Demand demand) {
        var nodes=store.list(demand.tenant(),workspace(demand)).stream()
                .sorted(Comparator.comparingInt(Node::running).thenComparing(n->n.enrollment().id())).toList();
        var reasons=new TreeSet<String>();
        for(Node node:nodes) {
            String reason=reason(node,demand);
            if(reason==null)return new NativeWorkerRoute(node.incarnation(),"READY");
            reasons.add(reason);
        }
        return new NativeWorkerRoute(null,reasons.contains("BUSY")?"BUSY":reasons.isEmpty()?"NO_ENROLLED_NODE":String.join(",",reasons));
    }
    static void requireSelectedProcess(String taskQueue, String selected, String actual) {
        if (!com.example.platform.workflow.temporal.RenderTaskQueue.NAME.equals(taskQueue))
            throw closed("WRONG_ACTIVITY_QUEUE");
        if (selected == null) throw closed("MISSING_SELECTION");
        if (selected.isBlank() || !selected.equals(actual))
            throw closed("SUPERSEDED_PROCESS");
    }

    public <T> T admit(String selected, Supplier<Demand> boundGraph, Supplier<T> run) {
        var info = Activity.getExecutionContext().getInfo();
        String incarnation = process.workerRuntimeIncarnationId().value();
        requireSelectedProcess(info.getActivityTaskQueue(), selected, incarnation);
        Demand demand=boundGraph.get();
        var own=store.ownEnrollment().orElseThrow(()->closed("UNENROLLED"));
        String scope=workspace(demand);
        if(!own.tenant().equals(demand.tenant())||!own.workspace().equals(scope))throw closed("SCOPE_UNAVAILABLE");
        String attempt=info.getRunId()+"/"+info.getActivityId()+"/"+info.getAttempt();
        db.transaction(conf->{
            var tx=DSL.using(conf);
            tx.fetch("select pg_advisory_xact_lock(hashtextextended(?,19))",own.host());
            tx.fetch("select pg_advisory_xact_lock(hashtextextended(?,23))",own.id());
            var current=store.find(tx,demand.tenant(),scope,own.id()).orElseThrow(()->closed("UNKNOWN_NODE"));
            if(!incarnation.equals(current.incarnation()))throw closed("SUPERSEDED_PROCESS");
            var inventory=local.sample(own);
            var effective=new Node(own,current.version(),current.desired(),current.acknowledged(),current.generation(),incarnation,
                    current.observedAt(),current.online(),current.running(),current.hostRunning(),current.hostSlots(),current.reserved(),current.hostReserved(),inventory);
            String why=reason(effective,demand);if(why!=null)throw closed(why);
            var required=inventory.offers().stream().filter(o->demand.keys().contains(o.key())).toList();
            long cpu=required.stream().mapToLong(Offer::cpu).max().orElseThrow();
            long memory=required.stream().mapToLong(Offer::memory).max().orElseThrow();
            long scratch=required.stream().mapToLong(Offer::scratch).max().orElseThrow();
            int inserted=tx.execute("""
                    insert into worker_fabric.wf_native_activity_slot
                    (tenant_id,work_id,node_id,incarnation,policy_version,activity_run,cpu_millicores,memory_bytes,scratch_bytes)
                    values (?,?,?,?,?,?,?,?,?) on conflict do nothing
                    """,demand.tenant(),demand.work(),own.id(),incarnation,current.version(),attempt,cpu,memory,scratch);
            if(inserted!=1)throw closed("BUSY");
        });
        try{return run.get();}
        finally{db.execute("""
                update worker_fabric.wf_native_activity_slot set released_at=clock_timestamp()
                 where tenant_id=? and work_id=? and incarnation=? and activity_run=? and released_at is null
                """,demand.tenant(),demand.work(),incarnation,attempt);}
    }
    private static ApplicationFailure closed(String reason) {
        return ApplicationFailure.newNonRetryableFailure(reason,"NATIVE_ROUTE_CHANGED");
    }
}
