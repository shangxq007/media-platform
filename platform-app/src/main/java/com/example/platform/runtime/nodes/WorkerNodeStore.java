package com.example.platform.runtime.nodes;

import com.example.platform.runtime.nodes.WorkerNodePolicy.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Component;

/** Internal, workspace-scoped native enrollment. No externally supplied login or host decides trust. */
@Component
public class WorkerNodeStore {
    private final DSLContext db;
    private final ObjectMapper json = new ObjectMapper();
    public WorkerNodeStore(DSLContext db) { this.db=db; }
    private static final String SELECT = """
            select n.node_id,n.host_id,n.tenant_id,n.workspace_id,n.label,n.preset_version,
                   n.policy_version,n.desired::text,o.acknowledged,o.generation,o.incarnation,o.observed_at,
                   coalesce(o.valid_until>clock_timestamp() and r.active and r.valid_until>clock_timestamp(),false) as online,
                   o.inventory::text,h.concurrent_jobs,
                   usage.running,usage.host_cpu,usage.host_memory,usage.host_scratch,usage.reserved_cpu,usage.reserved_memory,usage.reserved_scratch,
                   (select count(*) from worker_fabric.wf_native_activity_slot s
                      join worker_fabric.wf_native_enrollment peer on peer.node_id=s.node_id
                     where peer.host_id=n.host_id and s.released_at is null) as host_running
              from worker_fabric.wf_native_enrollment n
              join identity.workspace w on w.id=n.workspace_id and w.tenant_id=n.tenant_id
              join worker_fabric.wf_native_host h on h.host_id=n.host_id
              cross join lateral (
                  select count(*) filter (where s.node_id=n.node_id) as running,coalesce(sum(s.cpu_millicores),0) as host_cpu,
                         coalesce(sum(s.cpu_millicores) filter (where s.node_id=n.node_id),0) as reserved_cpu,
                         coalesce(sum(s.memory_bytes),0) as host_memory,
                         coalesce(sum(s.memory_bytes) filter (where s.node_id=n.node_id),0) as reserved_memory,coalesce(sum(s.scratch_bytes),0) as host_scratch,
                         coalesce(sum(s.scratch_bytes) filter (where s.node_id=n.node_id),0) as reserved_scratch
                    from worker_fabric.wf_native_activity_slot s join worker_fabric.wf_native_enrollment peer on peer.node_id=s.node_id where peer.host_id=n.host_id and s.released_at is null
              ) usage
              left join worker_fabric.wf_native_observation o on o.node_id=n.node_id
              left join worker_fabric.wf_runtime_registration r
                on r.worker_runtime_id=n.node_id and r.worker_runtime_incarnation_id=o.incarnation
            """;
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("Invalid Worker data",ex); }
    }
    private <T> T read(Record row,String col,Class<T> type) {
        String data=row.get(col,String.class);
        try { return data==null?null:json.readValue(data,type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid persisted Worker data",ex); }
    }
    private Enrollment enrollment(Record r) {
        return new Enrollment(r.get("node_id",String.class),r.get("host_id",String.class),
                r.get("tenant_id",String.class),r.get("workspace_id",String.class),r.get("label",String.class),r.get("preset_version",String.class));
    }
    public Optional<Enrollment> ownEnrollment() {
        return db.fetchOptional("""
                select n.* from worker_fabric.wf_native_enrollment n
                  join identity.workspace w on w.id=n.workspace_id and w.tenant_id=n.tenant_id
                 where n.login_name=session_user
                """).map(this::enrollment);
    }
    private Node node(Record r) {
        OffsetDateTime at=r.get("observed_at",OffsetDateTime.class);
        return new Node(enrollment(r),r.get("policy_version",Long.class),read(r,"desired",WorkerNodePolicy.class),
                Objects.requireNonNullElse(r.get("acknowledged",Long.class),0L),Objects.requireNonNullElse(r.get("generation",Long.class),0L),
                r.get("incarnation",String.class),at==null?null:at.toInstant().toString(),r.get("online",Boolean.class),
                r.get("running",Integer.class),r.get("host_running",Integer.class),r.get("concurrent_jobs",Integer.class),
                new Reserved(r.get("reserved_cpu",Long.class),r.get("reserved_memory",Long.class),r.get("reserved_scratch",Long.class)),
                new Reserved(r.get("host_cpu",Long.class),r.get("host_memory",Long.class),r.get("host_scratch",Long.class)),
                read(r,"inventory",Inventory.class));
    }
    public List<Node> list(String tenant,String workspace) {
        return db.fetch(SELECT+" where n.tenant_id=? and n.workspace_id=? order by n.node_id",tenant,workspace).map(this::node);
    }
    public Optional<Node> find(String tenant,String workspace,String id) {
        return find(db,tenant,workspace,id);
    }
    Optional<Node> find(DSLContext tx,String tenant,String workspace,String id) {
        return tx.fetchOptional(SELECT+" where n.tenant_id=? and n.workspace_id=? and n.node_id=?",tenant,workspace,id).map(this::node);
    }
    public record ActiveWork(String workId,long policyVersion,String admittedAt,boolean currentProcess) {}

    public List<ActiveWork> activeWork(String tenant,String workspace,String id) {
        return db.fetch("""
                select s.work_id,s.policy_version,s.acquired_at,
                       coalesce(o.incarnation=s.incarnation and o.valid_until>clock_timestamp(),false) as current_process
                  from worker_fabric.wf_native_activity_slot s
                  join worker_fabric.wf_native_enrollment n using(node_id)
                  left join worker_fabric.wf_native_observation o using(node_id)
                 where s.released_at is null and n.tenant_id=? and n.workspace_id=? and s.node_id=?
                 order by s.acquired_at,s.work_id
                """,tenant,workspace,id).map(r -> new ActiveWork(r.get("work_id",String.class),
                        r.get("policy_version",Long.class),r.get("acquired_at",OffsetDateTime.class).toInstant().toString(),
                        r.get("current_process",Boolean.class)));
    }
    public long observe(Enrollment own,String incarnation,Inventory inventory) {
        return db.transactionResult(conf -> {
            DSLContext tx=DSL.using(conf);
            tx.fetch("select pg_advisory_xact_lock(hashtextextended(?,23))",own.id());
            Record auth=tx.fetchOne("""
                    select n.policy_version from worker_fabric.wf_native_enrollment n
                    join worker_fabric.wf_runtime_registration r on r.worker_runtime_id=n.node_id and r.active
                    where n.node_id=? and n.login_name=session_user and r.worker_runtime_incarnation_id=?
                      and r.valid_until>clock_timestamp() for share of r
                    """,own.id(),incarnation);
            if(auth==null)throw new IllegalStateException("Enrollment or process registration is no longer active");
            // Reclaim superseded graph slots only after native fencing has released every reservation.
            tx.execute("""
                    update worker_fabric.wf_native_activity_slot s set released_at=clock_timestamp()
                     where s.node_id=? and s.incarnation<>? and s.released_at is null
                       and not exists (select 1 from worker_fabric.wf_execution_assignment a
                         join worker_fabric.wf_reservation r using (assignment_id)
                        where a.worker_runtime_id=s.node_id and a.worker_runtime_incarnation_id=s.incarnation
                          and r.state <> 'RELEASED')
                    """,own.id(),incarnation);
            long version=auth.get(0,Long.class);
            tx.execute("""
                    insert into worker_fabric.wf_native_observation as o
                    (node_id,incarnation,generation,observed_at,valid_until,acknowledged,inventory)
                    values (?,?,1,clock_timestamp(),clock_timestamp()+interval '30 seconds',?,cast(? as jsonb))
                    on conflict(node_id) do update set incarnation=excluded.incarnation,generation=o.generation+1,
                       observed_at=excluded.observed_at,valid_until=excluded.valid_until,acknowledged=excluded.acknowledged,inventory=excluded.inventory
                    """,own.id(),incarnation,version,encode(inventory));
            return version;
        });
    }
    public record Write(long version,boolean replayed) {}
    public static class Conflict extends RuntimeException { public Conflict(String message) { super(message); } }
    public Write change(String tenant,String workspace,String id,String actor,long expected,UUID request,WorkerNodePolicy desired) {
        return db.transactionResult(conf -> {
            DSLContext tx=DSL.using(conf);
            tx.fetch("select pg_advisory_xact_lock(hashtextextended(?,23))",id);
            var raw=tx.fetchOne(SELECT+" where n.tenant_id=? and n.workspace_id=? and n.node_id=? for update of n",tenant,workspace,id);
            if(raw==null)throw new java.util.NoSuchElementException("Worker not found");
            Node current=node(raw);
            var prior=tx.fetchOne("""
                    select version,prior_version,actor_id,desired_policy::text from worker_fabric.wf_native_policy_audit
                     where node_id=? and request_id=?
                    """,id,request);
            if(prior!=null){
                if(expected!=prior.get("prior_version",Long.class)||!actor.equals(prior.get("actor_id",String.class))
                        || !desired.equals(read(prior,"desired_policy",WorkerNodePolicy.class)))throw new Conflict("Request already used");
                return new Write(prior.get("version",Long.class),true);
            }
            if(expected!=current.version())throw new Conflict("Policy changed. Reload before saving");
            var inv=current.inventory();
            for(String added:desired.enabled()) {
                if(current.desired().enabled().contains(added))continue;
                if(inv==null||inv.offers().stream().noneMatch(o->o.key().equals(added)&&o.verified()&&o.permitted()))
                    throw new IllegalArgumentException("Capability has no verified local offer");
            }
            validateDevices(current, desired);
            long next=Math.addExact(expected,1);
            tx.execute("update worker_fabric.wf_native_enrollment set policy_version=?,desired=cast(? as jsonb) where node_id=?",next,encode(desired),id);
            tx.execute("""
                    insert into worker_fabric.wf_native_policy_audit
                    (node_id,request_id,tenant_id,workspace_id,actor_id,prior_version,version,previous_policy,desired_policy)
                    values (?,?,?,?,?,?,?,cast(? as jsonb),cast(? as jsonb))
                    """,id,request,tenant,workspace,actor,expected,next,encode(current.desired()),encode(desired));
            return new Write(next,false);
        });
    }
    static void validateDevices(Node current, WorkerNodePolicy desired) {
        for (String device : desired.devices()) {
            if (current.desired().devices().contains(device)) continue;
            if (!current.online() || current.inventory()==null || !current.inventory().visibleDevices().contains(device)) {
                throw new IllegalArgumentException("Device outside the reported local inventory");
            }
        }
    }
}
