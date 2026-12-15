package com.example.platform.migration;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** The application must acquire, cancel and fence real leases on the migrated connection. */
public final class GenerationLeaseAssertions {
    private GenerationLeaseAssertions() {}
    public static void verify(JdbcTemplate db, String tenant, String project, String digest, String profile, String domain) {
        var registry = com.example.platform.workflow.GenerationFixture.registry(db);
        var ids = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (UUID id : ids) {
            db.update("""
                    insert into workflow.workflow_run
                      (id,tenant_id,workspace_id,project_id,request_key,request_digest,actor_json,definition_id,
                       definition_version,workflow_plan_digest,plan_json,inputs_json,bindings_json,status)
                    values (?,?,'generation-workspace',?,?,?,'{}','fixture',1,?,'{}','{}','{}','ACCEPTED')
                    """,id.toString(),tenant,project,id.toString(),digest,digest);
            registry.admit(new com.example.platform.workflow.ShotGenerationExecutionRegistry.Admission(
                    tenant,project,id,id.toString(),digest,profile,domain,"d".repeat(64),5,256,
                    com.example.platform.workflow.Generation.Modality.IMAGE),"fixture/v1");
            registry.reserveDispatch(tenant,project,id,digest,profile,domain);
        }
        String proof = "1".repeat(64);
        String owner = "3138bb9bc78df27c473ecfd1410f7bd45ebac1f59cf3ff9cfe4db77aab7aedd3";
        var refusal = com.example.platform.workflow.ShotGenerationExecutionRegistry.Refusal.BUDGET;
        var conflict = org.springframework.web.server.ResponseStatusException.class;
        UUID a = ids.get(3), b = ids.get(4);
        var first = registry.reserveProviderContact(tenant,project,a,digest,profile,domain,owner);
        assertTrue(first.submitAllowed());
        assertFalse(registry.reserveProviderContact(tenant,project,a,digest,profile,domain,digest).submitAllowed());
        assertEquals("CONTACTING",registry.outcome(tenant,project,a,profile,domain,first.providerJobId(),"FAILED").state());
        assertEquals("OUTCOME_UNKNOWN",registry.outcome(tenant,project,a,profile,domain,first.providerJobId(),"OUTCOME_UNKNOWN").state());
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),digest,refusal));
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,domain,UUID.randomUUID(),proof,refusal));
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,owner,profile,domain,first.providerJobId(),proof,refusal));
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,digest,first.providerJobId(),proof,refusal));
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,owner,domain,first.providerJobId(),proof,refusal));
        assertEquals("RESOURCE_BUSY",registry.reserveProviderContact(tenant,project,b,digest,profile,domain,owner).state());
        var refused = registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),proof,refusal);
        assertEquals("FAILED",refused.state());
        assertFalse(refused.providerContactMayHaveStarted());
        assertFalse(registry.reservePublication(tenant,project,a,profile,domain,digest,1));
        var second = registry.reserveProviderContact(tenant,project,b,digest,profile,domain,owner);
        assertTrue(second.submitAllowed());
        assertEquals(refused,registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),proof,refusal));
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),proof,
                com.example.platform.workflow.ShotGenerationExecutionRegistry.Refusal.INPUT));
        assertTrue(registry.requestCancellation(tenant,project,b));
        assertEquals("CANCELLED",registry.refuseContact(tenant,project,b,digest,profile,domain,second.providerJobId(),proof,refusal).state());
        assertEquals(5,db.queryForObject("select reserved_attempts from workflow.shot_generation_budget where tenant_id=?",Integer.class,tenant));
        UUID early=ids.get(0), running=ids.get(1), other=ids.get(2);
        assertTrue(registry.requestCancellation(tenant,project,early));
        assertEquals("CANCELLED",registry.status(tenant,project,early,"fixture/v1").state());
        assertFalse(registry.reserveProviderContact(tenant,project,early,digest,profile,domain,owner).submitAllowed());
        var contact=registry.reserveProviderContact(tenant,project,running,digest,profile,domain,owner);
        assertTrue(contact.submitAllowed());
        assertFalse(registry.reserveProviderContact(tenant,project,running,digest,profile,domain,owner).submitAllowed());
        assertEquals("RESOURCE_BUSY",registry.reserveProviderContact(tenant,project,other,digest,profile,domain,owner).state());
        registry.accepted(tenant,project,running,profile,domain,contact.providerJobId());
        // Positive acceptance invalidates the old proof. A lost reply still owns the lease.
        assertEquals("OUTCOME_UNKNOWN",registry.outcome(tenant,project,running,profile,domain,
                contact.providerJobId(),"OUTCOME_UNKNOWN").state());
        assertFalse(registry.reserveDispatch(tenant,project,running,digest,profile,domain).submitAllowed());
        assertFalse(registry.reserveProviderContact(tenant,project,running,digest,profile,domain,owner).submitAllowed());
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,running,digest,profile,domain,
                contact.providerJobId(),proof,refusal));
        assertThrows(conflict, () -> registry.outcome(tenant,project,running,profile,domain,
                UUID.randomUUID(),"FAILED"));
        assertEquals("RESOURCE_BUSY",registry.reserveProviderContact(tenant,project,other,digest,profile,domain,owner).state());

        // A separately admitted attempt can use its own domain and budget. No provider is called.
        UUID separate = UUID.randomUUID();
        String separateDomain = "e".repeat(64), budget = "f".repeat(64);
        db.update("""
                insert into workflow.workflow_run
                  (id,tenant_id,workspace_id,project_id,request_key,request_digest,actor_json,definition_id,
                   definition_version,workflow_plan_digest,plan_json,inputs_json,bindings_json,status)
                values (?,?,'generation-workspace',?,?,?,'{}','fixture',1,?,'{}','{}','{}','ACCEPTED')
                """,separate.toString(),tenant,project,separate.toString(),digest,digest);
        registry.admit(new com.example.platform.workflow.ShotGenerationExecutionRegistry.Admission(
                tenant,project,separate,separate.toString(),digest,profile,separateDomain,budget,1,128,
                com.example.platform.workflow.Generation.Modality.IMAGE),"fixture/v1");
        assertTrue(registry.reserveDispatch(tenant,project,separate,digest,profile,separateDomain).submitAllowed());
        var independent = registry.reserveProviderContact(tenant,project,separate,digest,profile,separateDomain,owner);
        assertTrue(independent.submitAllowed());
        assertEquals(2, db.queryForObject("select count(*) from workflow.shot_generation_domain_lease where tenant_id=?",
                Integer.class,tenant));
        assertEquals(128L,db.queryForObject("select reserved_output_bytes from workflow.shot_generation_budget where tenant_id=? and budget_digest=?",
                Long.class,tenant,budget));
        registry.accepted(tenant,project,separate,profile,separateDomain,independent.providerJobId());
        assertEquals("FAILED",registry.outcome(tenant,project,separate,profile,separateDomain,
                independent.providerJobId(),"FAILED").state());
        assertEquals(running,db.queryForObject("select result_id from workflow.shot_generation_domain_lease where tenant_id=?",
                UUID.class,tenant));
        assertEquals("ACCEPTED",registry.accepted(tenant,project,running,profile,domain,contact.providerJobId()).state());
        registry.requestCancellation(tenant,project,running);
        assertThrows(conflict, () -> registry.refuseContact(tenant,project,running,digest,profile,domain,contact.providerJobId(),proof,refusal));
        assertEquals("CANCEL_REQUESTED",registry.outcome(tenant,project,running,profile,domain,
                contact.providerJobId(),"OUTCOME_UNKNOWN").state());
        assertEquals("CANCELLED",registry.outcome(tenant,project,running,profile,domain,
                contact.providerJobId(),"SUCCEEDED").state());
        assertFalse(registry.reservePublication(tenant,project,running,profile,domain,digest,1));
        assertTrue(registry.reserveProviderContact(tenant,project,other,digest,profile,domain,owner).submitAllowed());
        assertTrue(registry.forWorker(tenant,"other-project",running).isEmpty());
    }
}
