package com.example.platform.web.artifact;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/** Shared, project-scoped identity for external generation and its single publication. */
@Service
public class ShotGenerationExecutionRegistry {
    public record Admission(String tenant, String project, UUID resultId, String runId,
                            String requestDigest, String profileDigest, String dispatchDomainDigest,
                            String budgetDigest, int maximumAttempts, long maxOutputBytes,
                            com.example.platform.workflow.Generation.Modality modality) {
        public Admission {
            requireDigest(requestDigest, "request");
            requireDigest(profileDigest, "profile");
            requireDigest(dispatchDomainDigest, "execution domain");
            requireDigest(budgetDigest, "budget");
            if (tenant == null || project == null || resultId == null || runId == null || maximumAttempts < 1
                    || maxOutputBytes < 1 || maxOutputBytes>1_073_741_824L/maximumAttempts || modality == null)
                throw new IllegalArgumentException("Complete generation admission required");
        }
    }
    public record PublicStatus(UUID resultId, String runId, String requestDigest, String capabilityVersion,
                               String state, boolean cancellationRequested, String deliveryDigest) {}
    public record WorkerStatus(UUID resultId, String runId, String requestDigest, String profileDigest,
                               String dispatchDomainDigest, UUID providerJobId, String modality,
                               String state, boolean cancellationRequested,boolean providerContactMayHaveStarted) {}
    public record Dispatch(UUID providerJobId, String state, boolean submitAllowed, boolean cancellationWon,
                          boolean providerContactMayHaveStarted) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record PublishedDelivery(String artifactId,String contentDigest,String mediaStreamId,long deliveryBytes) {}

    private final JdbcTemplate jdbc;
    public ShotGenerationExecutionRegistry(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Called in the same PostgreSQL transaction as the durable WorkflowRun admission. */
    @Transactional
    public PublicStatus admit(Admission a, String capabilityVersion) {
        var existing = find(a.tenant(), a.project(), a.resultId(), true);
        if (existing.isPresent()) {
            var row = existing.get();
            if (!row.runId().equals(a.runId()) || !row.requestDigest().equals(a.requestDigest())
                    || !row.profileDigest().equals(a.profileDigest())
                    || !row.dispatchDomainDigest().equals(a.dispatchDomainDigest())
                    || !row.modality().equals(a.modality().name()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Result identity is already bound to another reviewed production");
            return publicStatus(a.resultId(), row, capabilityVersion);
        }

        jdbc.update("""
                insert into workflow.shot_generation_budget
                    (tenant_id,project_id,budget_digest,modality,maximum_attempts,reserved_attempts,
                     maximum_output_bytes,reserved_output_bytes)
                values (?,?,?,?,?,0,?,0) on conflict do nothing
                """, a.tenant(), a.project(), a.budgetDigest(), a.modality().name(), a.maximumAttempts(),
                Math.multiplyExact(a.maxOutputBytes(), (long)a.maximumAttempts()));
        var limits = jdbc.query("""
                select maximum_attempts,maximum_output_bytes from workflow.shot_generation_budget
                 where tenant_id=? and project_id=? and budget_digest=? and modality=? for update
                """,(r,i)->new BudgetLimit(r.getInt(1),r.getLong(2)),
                a.tenant(), a.project(), a.budgetDigest(), a.modality().name()).stream().findFirst();
        long expectedTotalBytes=Math.multiplyExact(a.maxOutputBytes(), (long)a.maximumAttempts());
        if (limits.isEmpty() || limits.get().attempts()!=a.maximumAttempts() || limits.get().outputBytes()!=expectedTotalBytes)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Generation resource policy changed");
        int reserved = jdbc.update("""
                update workflow.shot_generation_budget set reserved_attempts=reserved_attempts+1,
                       reserved_output_bytes=reserved_output_bytes+?
                 where tenant_id=? and project_id=? and budget_digest=? and modality=?
                   and reserved_attempts < maximum_attempts
                   and reserved_output_bytes+? <= maximum_output_bytes
                """, a.maxOutputBytes(),a.tenant(), a.project(), a.budgetDigest(), a.modality().name(),a.maxOutputBytes());
        if (reserved != 1)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Authorized generation attempt budget exhausted");

        UUID providerJob = UUID.randomUUID();
        int inserted=jdbc.update("""
                insert into workflow.shot_generation_attempt
                    (tenant_id,project_id,result_id,run_id,request_digest,profile_digest,
                     dispatch_domain_digest,provider_job_id,modality,state,maximum_output_bytes)
                values (?,?,?,?,?,?,?,?,?,'ADMITTED',?)
                on conflict (tenant_id,project_id,result_id) do nothing
                """, a.tenant(), a.project(), a.resultId(), a.runId(), a.requestDigest(),
                a.profileDigest(), a.dispatchDomainDigest(), providerJob, a.modality().name(),a.maxOutputBytes());
        if(inserted==0) {
            int released=jdbc.update("""
                    update workflow.shot_generation_budget set reserved_attempts=reserved_attempts-1,
                           reserved_output_bytes=reserved_output_bytes-?
                     where tenant_id=? and project_id=? and budget_digest=? and modality=?
                       and reserved_attempts>0 and reserved_output_bytes>=?
                    """,a.maxOutputBytes(),a.tenant(),a.project(),a.budgetDigest(),a.modality().name(),a.maxOutputBytes());
            if(released!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Concurrent generation reservation could not be reconciled");
            var raced=find(a.tenant(),a.project(),a.resultId(),true)
                    .orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Concurrent generation admission was not retained"));
            if(!raced.runId().equals(a.runId())||!raced.requestDigest().equals(a.requestDigest())
                    ||!raced.profileDigest().equals(a.profileDigest())
                    ||!raced.dispatchDomainDigest().equals(a.dispatchDomainDigest())
                    ||!raced.modality().equals(a.modality().name()))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Result identity is already bound to another reviewed production");
            return publicStatus(a.resultId(),raced,capabilityVersion);
        }
        return new PublicStatus(a.resultId(), a.runId(), a.requestDigest(), capabilityVersion,
                "ADMITTED", false, null);
    }

    /** Only the scoped generation Worker receives the provider's internal reconciliation ID. */
    @Transactional(readOnly = true)
    public Optional<WorkerStatus> forWorker(String tenant, String project, UUID resultId) {
        return find(tenant, project, resultId, false).map(this::workerStatus);
    }

    /** Database row locking makes dispatch reservation single-winner across API/Worker instances. */
    @Transactional
    public Dispatch reserveDispatch(String tenant, String project, UUID resultId,
                                    String requestDigest, String profileDigest, String domainDigest) {
        var row = find(tenant, project, resultId, true)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generation result not found"));
        bind(row, requestDigest, profileDigest, domainDigest);
        if (row.cancellationRequested() || row.state().equals("CANCEL_REQUESTED") || row.state().equals("CANCELLED"))
            return new Dispatch(row.providerJobId(), row.state(), false, true, row.providerContactMayHaveStarted());
        if (row.state().equals("ADMITTED")) {
            jdbc.update("""
                    update workflow.shot_generation_attempt set state='DISPATCHING',updated_at=now()
                     where tenant_id=? and project_id=? and result_id=? and state='ADMITTED'
                    """, tenant, project, resultId);
            return new Dispatch(row.providerJobId(), "DISPATCHING", true, false, row.providerContactMayHaveStarted());
        }
        return new Dispatch(row.providerJobId(), row.state(), false, false, row.providerContactMayHaveStarted());
    }

    @Transactional
    public WorkerStatus accepted(String tenant, String project, UUID resultId, String profileDigest,
                                 String domainDigest, UUID providerJobId) {
        var row = requiredRow(tenant, project, resultId);
        bindWorker(row, profileDigest, domainDigest, providerJobId);
        // Positive provider evidence invalidates pre-send proof even if cancellation won.
        jdbc.update("""
                update workflow.shot_generation_attempt
                   set state=case when cancellation_requested then state else 'ACCEPTED' end,
                       contact_owner_digest=null,updated_at=now()
                 where tenant_id=? and project_id=? and result_id=?
                   and state in ('CONTACTING','OUTCOME_UNKNOWN','CANCEL_REQUESTED')
                """, tenant, project, resultId);
        return workerStatus(requiredRow(tenant, project, resultId));
    }

    @Transactional
    public Dispatch reserveProviderContact(String tenant, String project, UUID resultId,
                                           String requestDigest, String profileDigest, String domainDigest,
                                           String ownerDigest) {
        requireDigest(ownerDigest, "contact owner");
        var row = find(tenant, project, resultId, true)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generation result not found"));
        bind(row, requestDigest, profileDigest, domainDigest);
        if (row.cancellationRequested() || row.state().equals("CANCEL_REQUESTED") || row.state().equals("CANCELLED"))
            return new Dispatch(row.providerJobId(), row.state(), false, true, row.providerContactMayHaveStarted());
        if (row.state().equals("DISPATCHING")) {
            jdbc.update("""
                    insert into workflow.shot_generation_domain_lease
                        (dispatch_domain_digest,tenant_id,project_id,result_id)
                    values (?,?,?,?) on conflict do nothing
                    """, row.dispatchDomainDigest(),tenant,project,resultId);
            var lease=jdbc.query("""
                    select tenant_id,project_id,result_id from workflow.shot_generation_domain_lease
                     where dispatch_domain_digest=? for update
                    """,(r,i)->new Lease(r.getString(1),r.getString(2),r.getObject(3,UUID.class)),
                    row.dispatchDomainDigest()).stream().findFirst();
            if (lease.isEmpty() || !lease.get().tenant().equals(tenant) || !lease.get().project().equals(project)
                    || !lease.get().resultId().equals(resultId))
                return new Dispatch(row.providerJobId(), "RESOURCE_BUSY", false, false, row.providerContactMayHaveStarted());
            jdbc.update("""
                    update workflow.shot_generation_attempt set state='CONTACTING',
                           contact_reserved_at=now(),contact_owner_digest=?,updated_at=now()
                     where tenant_id=? and project_id=? and result_id=? and state='DISPATCHING'
                    """, ownerDigest, tenant, project, resultId);
            return new Dispatch(row.providerJobId(), "CONTACTING", true, false, true);
        }
        return new Dispatch(row.providerJobId(), row.state(), false, false, row.providerContactMayHaveStarted());
    }

    public enum Refusal { BUDGET, AUTHORIZATION, INPUT, CANCELLED }

    private static String ownerDigest(String proof) {
        requireDigest(proof, "reservation proof");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(proof.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** The preimage lives only at the contact winner. A polling Worker may have
     * reported UNKNOWN first. That is not evidence of provider acceptance. */
    @Transactional
    public WorkerStatus refuseContact(String tenant, String project, UUID resultId, String requestDigest,
            String profileDigest, String domainDigest, UUID providerJobId, String proof, Refusal reason) {
        var row = requiredRow(tenant, project, resultId);
        bind(row, requestDigest, profileDigest, domainDigest);
        bindWorker(row, profileDigest, domainDigest, providerJobId);
        if (reason == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing refusal reason");
        String owner = ownerDigest(proof);
        var previous = jdbc.query("""
                select coalesce(non_start_reason, '') from workflow.shot_generation_attempt
                 where tenant_id=? and project_id=? and result_id=? and contact_owner_digest=?
                """, (rs, i) -> rs.getString(1), tenant, project, resultId, owner)
                .stream().findFirst().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.CONFLICT, "No matching contact reservation"));
        if (previous.equals(reason.name())) return workerStatus(row);
        boolean cancelled = row.cancellationRequested() || reason == Refusal.CANCELLED;
        int settled = jdbc.update("""
                update workflow.shot_generation_attempt
                   set state=?, cancellation_requested=?, non_start_reason=?, updated_at=now()
                 where tenant_id=? and project_id=? and result_id=? and contact_owner_digest=?
                   and state in ('CONTACTING','CANCEL_REQUESTED','OUTCOME_UNKNOWN') and non_start_reason is null
                """, cancelled ? "CANCELLED" : "FAILED", cancelled, reason.name(), tenant, project, resultId, owner);
        if (settled != 1 || releaseDomain(row) != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Contact reservation no longer active");
        // Project admission charges and local host attempts have independent lifetimes.
        return workerStatus(requiredRow(tenant, project, resultId));
    }

    @Transactional
    public WorkerStatus outcome(String tenant, String project, UUID resultId, String profileDigest,
                                String domainDigest, UUID providerJobId, String next) {
        if (!java.util.Set.of("SUCCEEDED", "FAILED", "CANCELLED", "OUTCOME_UNKNOWN").contains(next))
            throw new IllegalArgumentException("Unsupported generation outcome");
        var row = requiredRow(tenant, project, resultId);
        bindWorker(row, profileDigest, domainDigest, providerJobId);
        if (next.equals("OUTCOME_UNKNOWN")) {
            jdbc.update("""
                    update workflow.shot_generation_attempt set state='OUTCOME_UNKNOWN',updated_at=now()
                     where tenant_id=? and project_id=? and result_id=? and state in ('CONTACTING','ACCEPTED')
                    """, tenant, project, resultId);
        } else if (row.state().equals("CANCEL_REQUESTED")) {
            // Any confirmed terminal provider outcome settles a cancellation. Never publish its bytes.
            jdbc.update("""
                    update workflow.shot_generation_attempt set state='CANCELLED',updated_at=now()
                     where tenant_id=? and project_id=? and result_id=? and state='CANCEL_REQUESTED'
                    """, tenant, project, resultId);
            releaseDomain(row);
        } else if ((row.state().equals("ACCEPTED") || row.state().equals("OUTCOME_UNKNOWN"))
                && !row.cancellationRequested()) {
            jdbc.update("""
                    update workflow.shot_generation_attempt set state=?,updated_at=now()
                     where tenant_id=? and project_id=? and result_id=? and state in ('ACCEPTED','OUTCOME_UNKNOWN')
                    """, next, tenant, project, resultId);
            releaseDomain(row);
        }
        return workerStatus(requiredRow(tenant, project, resultId));
    }

    /** Cancellation and publication compete on this row; only one transition wins. */
    @Transactional
    public boolean requestCancellation(String tenant, String project, UUID resultId) {
        var row = find(tenant, project, resultId, true)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generation result not found"));
        if (java.util.Set.of("PUBLISHING","PUBLISHED","FAILED","CANCELLED").contains(row.state()))
            return false;
        // No Worker acknowledgement can arrive if the workflow is stopped before provider contact.
        // A completed provider result awaiting publication is also safe to cancel immediately.
        String state = !row.providerContactMayHaveStarted() || row.state().equals("SUCCEEDED")
                ? "CANCELLED" : "CANCEL_REQUESTED";
        jdbc.update("""
                update workflow.shot_generation_attempt set state=?,
                    cancellation_requested=true,updated_at=now()
                 where tenant_id=? and project_id=? and result_id=?
                """, state, tenant, project, resultId);
        return true;
    }

    @Transactional
    public boolean reservePublication(String tenant, String project, UUID resultId,
                                      String profileDigest, String domainDigest, String deliveryDigest,long deliveryBytes) {
        requireDigest(deliveryDigest, "delivery");
        var row = requiredRow(tenant, project, resultId);
        if(deliveryBytes<1||deliveryBytes>row.maxOutputBytes())
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Generated delivery exceeds its reviewed output reservation");
        if (!row.profileDigest().equals(profileDigest) || !row.dispatchDomainDigest().equals(domainDigest))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Generation profile or execution domain changed");
        if (row.state().equals("PUBLISHING") || row.state().equals("PUBLISHED")) {
            if (!deliveryDigest.equals(row.deliveryDigest())||row.deliveryBytes()==null||deliveryBytes!=row.deliveryBytes())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Replayed generation bytes differ from the reserved delivery");
            return true;
        }
        return jdbc.update("""
                update workflow.shot_generation_attempt set state='PUBLISHING',delivery_digest=?,delivery_bytes=?,updated_at=now()
                 where tenant_id=? and project_id=? and result_id=? and state='SUCCEEDED'
                   and cancellation_requested=false
                """, deliveryDigest,deliveryBytes,tenant, project, resultId) == 1;
    }

    @Transactional
    public WorkerStatus published(String tenant, String project, UUID resultId, String profileDigest,
                                  String domainDigest, String deliveryDigest,long deliveryBytes,String artifactId,String mediaStreamId) {
        requireDigest(deliveryDigest, "delivery");
        requireIdentifier(artifactId,"artifact");requireIdentifier(mediaStreamId,"media stream");
        var row = requiredRow(tenant, project, resultId);
        if(deliveryBytes<1||deliveryBytes>row.maxOutputBytes())
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Generated delivery exceeds its reviewed output reservation");
        if (!row.profileDigest().equals(profileDigest) || !row.dispatchDomainDigest().equals(domainDigest))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Generation profile or execution domain changed");
        if (row.state().equals("PUBLISHED")) {
            if (!deliveryDigest.equals(row.deliveryDigest())||row.deliveryBytes()==null||deliveryBytes!=row.deliveryBytes()
                    ||!artifactId.equals(row.deliveryArtifactId())
                    ||!mediaStreamId.equals(row.deliveryStreamId()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Result already has a different registered delivery");
            return workerStatus(row);
        }
        int changed = jdbc.update("""
                update workflow.shot_generation_attempt set state='PUBLISHED',delivery_artifact_id=?,delivery_stream_id=?,updated_at=now()
                 where tenant_id=? and project_id=? and result_id=? and state='PUBLISHING'
                   and delivery_digest=? and delivery_bytes=?
                """, artifactId,mediaStreamId,tenant, project, resultId,deliveryDigest,deliveryBytes);
        if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "Publication reservation is unavailable");
        return workerStatus(requiredRow(tenant, project, resultId));
    }

    @Transactional(readOnly=true)
    public PublishedDelivery publishedDelivery(String tenant,String project,UUID resultId) {
        var row=find(tenant,project,resultId,false)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation result not found"));
        if(!row.state().equals("PUBLISHED")||row.deliveryArtifactId()==null||row.deliveryStreamId()==null
                ||row.deliveryDigest()==null||row.deliveryBytes()==null)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Generation delivery is not registered");
        return new PublishedDelivery(row.deliveryArtifactId(),row.deliveryDigest(),row.deliveryStreamId(),row.deliveryBytes());
    }

    @Transactional(readOnly = true)
    public PublicStatus status(String tenant, String project, UUID resultId, String capabilityVersion) {
        var row = find(tenant, project, resultId, false)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generation result not found"));
        return publicStatus(resultId, row, capabilityVersion);
    }

    public Optional<String> runId(String tenant, String project, UUID resultId) {
        return find(tenant, project, resultId, false).map(Row::runId);
    }

    private PublicStatus publicStatus(UUID id, Row r, String capabilityVersion) {
        return new PublicStatus(id, r.runId(), r.requestDigest(), capabilityVersion,
                r.state(), r.cancellationRequested(), r.deliveryDigest());
    }

    private Row requiredRow(String tenant, String project, UUID resultId) {
        return find(tenant, project, resultId, true)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generation result not found"));
    }

    private WorkerStatus workerStatus(Row r) {
        return new WorkerStatus(r.resultId(), r.runId(), r.requestDigest(), r.profileDigest(),
                r.dispatchDomainDigest(), r.providerJobId(), r.modality(), r.state(), r.cancellationRequested(),r.providerContactMayHaveStarted());
    }

    private void bindWorker(Row row, String profileDigest, String domainDigest, UUID providerJobId) {
        if (!row.profileDigest().equals(profileDigest) || !row.dispatchDomainDigest().equals(domainDigest)
                || !row.providerJobId().equals(providerJobId))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Worker does not match the admitted execution identity");
    }

    private int releaseDomain(Row row) {
        return jdbc.update("""
                delete from workflow.shot_generation_domain_lease
                 where dispatch_domain_digest=? and tenant_id=? and project_id=? and result_id=?
        """, row.dispatchDomainDigest(), row.tenantId(), row.projectId(), row.resultId());
    }

    private void bind(Row row, String requestDigest, String profileDigest, String domainDigest) {
        if (!row.requestDigest().equals(requestDigest) || !row.profileDigest().equals(profileDigest)
                || !row.dispatchDomainDigest().equals(domainDigest))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Generation admission identity changed");
    }

    private Optional<Row> find(String tenant, String project, UUID resultId, boolean lock) {
        String sql = """
                select tenant_id,project_id,result_id,run_id,request_digest,profile_digest,dispatch_domain_digest,provider_job_id,
                       modality,state,cancellation_requested,contact_reserved_at is not null and non_start_reason is null,maximum_output_bytes,
                       delivery_digest,delivery_bytes,delivery_artifact_id,delivery_stream_id
                  from workflow.shot_generation_attempt where tenant_id=? and project_id=? and result_id=?
                """ + (lock ? " for update" : "");
        return jdbc.query(sql, (r, i) -> new Row(r.getString(1),r.getString(2),r.getObject(3, UUID.class),r.getString(4),
                        r.getString(5).trim(), r.getString(6).trim(), r.getString(7).trim(),
                        r.getObject(8, UUID.class), r.getString(9), r.getString(10),
                        r.getBoolean(11),r.getBoolean(12),r.getLong(13),
                        r.getString(14) == null ? null : r.getString(14).trim(),r.getObject(15,Long.class),
                        r.getString(16),r.getString(17)),
                tenant, project, resultId).stream().findFirst();
    }

    private record Row(String tenantId,String projectId,UUID resultId, String runId, String requestDigest, String profileDigest,
                       String dispatchDomainDigest, UUID providerJobId, String modality, String state,
                       boolean cancellationRequested,boolean providerContactMayHaveStarted,long maxOutputBytes,
                       String deliveryDigest,Long deliveryBytes,
                       String deliveryArtifactId,String deliveryStreamId) {}
    private record Lease(String tenant,String project,UUID resultId) {}
    private record BudgetLimit(int attempts,long outputBytes) {}

    private static void requireDigest(String value, String name) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid " + name + " digest");
    }
    private static void requireIdentifier(String value,String name) {
        if(value==null||!value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,255}"))
            throw new IllegalArgumentException("Invalid registered "+name+" identity");
    }
}
