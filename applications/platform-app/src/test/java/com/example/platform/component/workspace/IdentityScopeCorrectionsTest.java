package com.example.platform.component.workspace;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.entitlement.domain.*;
import com.example.platform.shared.commercial.*;
import com.example.platform.render.api.context.*;

/** Normal regressions promoted from the saved independent PostgreSQL/HTTP probes. */
class IdentityScopeCorrectionsTest extends AccountResourceExecutionAcceptanceTest {
    private Map<String,Object> requestFor(boolean incremental) throws Exception {
        var body = new HashMap<String,Object>(submitBody(projectA));
        if (incremental) {
            // Same completion precondition as IncrementalReferencePostgresTest. This is
            // an admission fixture, not evidence that a worker rendered an output.
            String revision = (String) body.remove("revisionId");
            String previous = "ref-" + UUID.randomUUID();
            assertEquals(1, jdbc.update("""
                    insert into render.render_job(id,project_id,tenant_id,timeline_snapshot_id,profile,status,
                        initiator_type,initiator_id,initiator_tenant_id,created_at,timeline_revision_id)
                    values (?,?,?,?,'default','COMPLETED','USER',?,?,now(),?)
                    """, previous, projectA, tenant, revision, member, tenant, revision));
            body.put("targetRevisionId", revision);
            body.put("referenceRevisionId", revision);
            body.put("referenceRenderJobId", previous);
        }
        return body;
    }

    private String assertSubmission(java.net.http.HttpResponse<String> result, Map<String,Object> body) throws Exception {
        String job = createdRender(result);
        assertEquals(body.get("referenceRenderJobId"), jdbc.queryForObject(
                "select incremental_reference_job_id from render.render_job where id=? and tenant_id=? and project_id=?",
                String.class, job, tenant, projectA));
        return job;
    }

    private static String route(boolean incremental) {
        return incremental ? "/api/incremental-render/plans" : SUBMIT;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void correctionGrantRace(boolean revoke,boolean incremental) throws Exception { grantRace(revoke,incremental); }
    void grantRace(boolean revoke,boolean incremental) throws Exception {
        String grant="grant-"+UUID.randomUUID(); Instant issued=Instant.now();
        context.getBean(EntitlementService.class).execute(new EntitlementGrantCommand(EntitlementCommandType.GRANT,
            PrincipalRef.tenantScoped(tenant,PrincipalType.ORGANIZATION,tenant),grant,"render.job.create",null,"ADMIN","scope-test",UUID.randomUUID().toString(),"system:acceptance","test","ir",issued,issued.plusSeconds(600),0));
        var body = requestFor(incremental);
        long jobs=count("select count(*) from render.render_job where tenant_id=?",tenant);
        long usage=count("select count(*) from entitlement.quota_usage_operation");
        long lock=ThreadLocalRandom.current().nextLong(1000000,9999999);
        String hook="ir_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("create function "+hook+"() returns trigger language plpgsql as $$ begin perform pg_advisory_xact_lock("+lock+"); return new; end $$");
        jdbc.execute("create trigger "+hook+" before insert on render.render_job for each row when (new.tenant_id='"+tenant+"') execute function "+hook+"()");
        try(var blocker=jdbc.getDataSource().getConnection();var pool=Executors.newSingleThreadExecutor()) {
            blocker.createStatement().execute("select pg_advisory_lock("+lock+")");
            var pending=pool.submit(()->callScope(tenant,member,"POST",route(incremental),body));
            try {
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                while(count("select count(*) from pg_locks where locktype='advisory' and objid=? and not granted",lock)==0 && System.nanoTime()<deadline) Thread.sleep(20);
                assertEquals(1,count("select count(*) from pg_locks where locktype='advisory' and objid=? and not granted",lock),"HTTP task must reach insert AFTER admission");
                Instant changedAt=Instant.now();
                context.getBean(EntitlementService.class).execute(new EntitlementGrantCommand(
                    revoke?EntitlementCommandType.REVOKE:EntitlementCommandType.EXTEND,
                    PrincipalRef.tenantScoped(tenant,PrincipalType.ORGANIZATION,tenant),grant,null,null,"ADMIN","scope-test",UUID.randomUUID().toString(),"system:acceptance","independent concurrent change","ir",changedAt,revoke?null:changedAt.plusSeconds(7200),0));
                assertEquals(1,count("select count(*) from entitlement.entitlement_grant where id=? and version=1",grant));
                blocker.createStatement().execute("select pg_advisory_unlock("+lock+")");
                var result=pending.get(20,TimeUnit.SECONDS);
                if(revoke) {
                    assertEquals(403,result.statusCode(),result.body());
                    assertEquals(jobs,count("select count(*) from render.render_job where tenant_id=?",tenant));
                    assertEquals(0,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));
                } else {
                    assertEquals(201,result.statusCode(),result.body());
                    String job=assertSubmission(result, body);var fixed=context.getBean(ExecutionContextQueries.class).get(tenant,projectA,job);
                    assertEquals(1,fixed.entitlementGrantVersion(),"Final owner admission uses extended version");
                    assertTrue(fixed.acceptedAt().isAfter(changedAt),"Repeated admission time must follow the extension");
                    assertEquals(grant,fixed.entitlementGrantId());
                    assertTrue(fixed.commercialEvidence().stream().anyMatch(e -> "Entitlement".equals(e.authority()) && "GRANT".equals(e.evidenceType()) && grant.equals(e.evidenceId())));
                    assertEquals(jobs+1,count("select count(*) from render.render_job where tenant_id=?",tenant));
                    assertEquals(1,count("select count(*) from render.render_execution_context where job_id=?",job));
                    System.out.println("IR_GRANT_RACE persisted version="+fixed.entitlementGrantVersion()+" accepted="+fixed.acceptedAt()+" mutation="+changedAt);
                }
                assertEquals(usage,count("select count(*) from entitlement.quota_usage_operation"));
            } finally { blocker.createStatement().execute("select pg_advisory_unlock("+lock+")"); }
        } finally {jdbc.execute("drop trigger "+hook+" on render.render_job");jdbc.execute("drop function "+hook+"()");}
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "false,foreignRevision", "true,foreignRevision", "false,ownWorkspace", "true,ownWorkspace",
        "false,valid", "true,valid", "false,mode", "true,mode", "false,workspace", "true,workspace",
        "false,both", "true,both", "false,canonical", "true,canonical", "false,omitted", "true,omitted",
        "false,malformedMode", "true,malformedMode", "false,malformedWorkspace", "true,malformedWorkspace",
        "false,blankMode", "true,blankMode", "false,blankWorkspace", "true,blankWorkspace"})
    void correctionHttpContract(boolean incremental,String scenario) throws Exception {
        String grant=entitlement(tenant);
        var body=requestFor(incremental);
        if (scenario.equals("foreignRevision")) {
            body.put(incremental ? "targetRevisionId" : "revisionId", submitBody(projectB).get("revisionId"));
        }
        if (scenario.equals("ownWorkspace")) body.put("workspaceId", wsA);
        if (scenario.equals("valid")) body.remove("workspaceId");
        if(scenario.equals("omitted")){body.remove("workspaceId");body.remove("allocationMode");}
        if(scenario.equals("mode")||scenario.equals("both"))body.put("allocationMode","WORKSPACE_POOL");
        if(scenario.equals("workspace")||scenario.equals("both"))body.put("workspaceId",wsB);
        if(scenario.equals("malformedMode"))body.put("allocationMode",Map.of("value","TENANT_ORGANIZATION"));
        if(scenario.equals("malformedWorkspace"))body.put("workspaceId",List.of(wsA));
        if(scenario.equals("blankMode"))body.put("allocationMode","");
        if(scenario.equals("blankWorkspace"))body.put("workspaceId","");
        long jobs=count("select count(*) from render.render_job where tenant_id=?",tenant);
        long contexts=count("select count(*) from render.render_execution_context where tenant_id=?",tenant);
        long usage=count("select count(*) from entitlement.quota_usage_operation"),quota=count("select count(*) from entitlement.quota_usage");
        long commands=count("select count(*) from entitlement.entitlement_command_audit");
        var result=callScope(tenant,member,"POST",route(incremental),body);
        boolean valid=Set.of("valid","canonical","omitted").contains(scenario);
        if(valid) {
            assertEquals(201,result.statusCode(),result.body());
            String job=assertSubmission(result, body);
            var fixed=context.getBean(ExecutionContextQueries.class).get(tenant,projectA,job);
            assertEquals(wsA,fixed.workspaceId());assertEquals("TENANT_ORGANIZATION",fixed.allocationMode());
            assertEquals(grant,fixed.entitlementGrantId());assertEquals(0,fixed.entitlementGrantVersion());
            assertEquals(jobs+1,count("select count(*) from render.render_job where tenant_id=?",tenant));
            assertEquals(contexts+1,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));
        } else {
            // Unknown fields are rejected during decoding. A well-formed foreign
            // revision must independently fail authenticated authorization.
            assertEquals(scenario.equals("foreignRevision") ? 403 : 400, result.statusCode(), result.body());
            assertEquals(jobs,count("select count(*) from render.render_job where tenant_id=?",tenant));
            assertEquals(contexts,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));
        }
        assertEquals(usage,count("select count(*) from entitlement.quota_usage_operation"));
        assertEquals(quota,count("select count(*) from entitlement.quota_usage"));
        assertEquals(commands,count("select count(*) from entitlement.entitlement_command_audit"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"collision,false", "collision,true", "workspace,false", "workspace,true", "project,false", "project,true", "conflict,false", "conflict,true"})
    void correctionHistoricalMigration(String kind,boolean missingTenant) throws Exception {
        String key = kind + "-" + missingTenant;
        var history = jdbc.queryForMap("""
                select tenant_id,workspace_id,project_id,scope_unresolved,assigned_by,created_at,share_epoch
                from identity.user_role_assignment where id=?
                """, key);
        boolean unresolved = missingTenant || Set.of("collision", "conflict").contains(kind);
        assertEquals(unresolved, history.get("scope_unresolved"));
        assertEquals(missingTenant ? null : "t-" + key, history.get("tenant_id"));
        assertEquals(kind.equals("project") ? "p-" + key : null, history.get("project_id"));
        assertEquals(kind.equals("project") ? null : "w-" + key, history.get("workspace_id"));
        var permissions = context.getBean(com.example.platform.identity.app.PermissionService.class);
        assertEquals(!unresolved && kind.equals("project"),
                permissions.hasProjectPermission("u-" + key, "t-" + key, "p-" + key, "READ"));
        assertEquals(!unresolved && kind.equals("workspace"),
                permissions.hasPermission("u-" + key, "t-" + key, "w-" + key, "READ"));
        assertFalse(permissions.hasPermission("u-" + key, "tenant-old", "w-" + key, "READ"));
        String assignment = bindUpgradedScope(key);
        assertEquals(unresolved ? 403 : 200, callScope(tenant, member,"GET","/api/identity/projects/" + projectA, null).statusCode());
        String other = readId(callScope(tenant,creator,"POST","/api/identity/tenants/"+tenant+"/projects",
                Map.of("name","Other","workspaceId",wsA)), "id");
        assertEquals(!unresolved && kind.equals("workspace") ? 200 : 403,
                callScope(tenant,member,"GET","/api/identity/projects/" + other, null).statusCode());
        assertEquals(403, callScope(tenant, member,"GET","/api/identity/projects/" + projectB, null).statusCode());
        context.getBean(com.example.platform.identity.infrastructure.RoleRepository.class).deleteMemberAssignments(wsA,member);
        assertEquals(unresolved ? 1 : 0, count("select count(*) from identity.user_role_assignment where id=?", assignment));
        assertEquals(403, callScope(tenant,member,"GET","/api/identity/projects/"+projectA,null).statusCode());
        assertUpgradeReplay();
        assertEquals(history, jdbc.queryForMap("""
                select tenant_id,workspace_id,project_id,scope_unresolved,assigned_by,created_at,share_epoch
                from identity.user_role_assignment where id=?
                """, key));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void correctionContextFailureRollsBackBothPaths(boolean incremental) throws Exception {
        entitlement(tenant);
        var body = requestFor(incremental);
        long jobs=count("select count(*) from render.render_job where tenant_id=?",tenant);
        long quota=count("select count(*) from entitlement.quota_usage_operation");
        String hook="correction_fail_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("create function "+hook+"() returns trigger language plpgsql as $$ begin raise exception 'controlled context failure'; end $$");
        jdbc.execute("create trigger "+hook+" before insert on render.render_execution_context for each row when (new.tenant_id='"+tenant+"') execute function "+hook+"()");
        String path=route(incremental);
        try {
            assertEquals(500,callScope(tenant,member,"POST",path,body).statusCode());
            assertEquals(jobs,count("select count(*) from render.render_job where tenant_id=?",tenant));
            assertEquals(0,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));
            assertEquals(quota,count("select count(*) from entitlement.quota_usage_operation"));
        } finally {jdbc.execute("drop trigger "+hook+" on render.render_execution_context");jdbc.execute("drop function "+hook+"()");}
        assertSubmission(callScope(tenant,member,"POST",path,body), body);
        assertEquals(jobs+1,count("select count(*) from render.render_job where tenant_id=?",tenant));
        assertEquals(1,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));
    }

    @Test void correctionFinalAdmissionLocksSerializeLaterRevoke() throws Exception {
        String grant=entitlement(tenant);
        long lock=ThreadLocalRandom.current().nextLong(1000000,9999999);
        String hook="correction_lock_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("create function "+hook+"() returns trigger language plpgsql as $$ begin perform pg_advisory_xact_lock("+lock+"); return new; end $$");
        jdbc.execute("create trigger "+hook+" before insert on render.render_execution_context for each row when (new.tenant_id='"+tenant+"') execute function "+hook+"()");
        try(var blocker=jdbc.getDataSource().getConnection();var pool=Executors.newFixedThreadPool(2)) {
            blocker.createStatement().execute("select pg_advisory_lock("+lock+")");
            var pending=pool.submit(()->callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)));
            try {
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                while(count("select count(*) from pg_locks where locktype='advisory' and objid=? and not granted",lock)==0 && System.nanoTime()<deadline) Thread.sleep(20);
                assertEquals(1,count("select count(*) from pg_locks where locktype='advisory' and objid=? and not granted",lock),"Context insert is after final admission");
                var mutation=pool.submit(()->context.getBean(EntitlementService.class).execute(new EntitlementGrantCommand(
                    EntitlementCommandType.REVOKE,PrincipalRef.tenantScoped(tenant,PrincipalType.ORGANIZATION,tenant),grant,
                    null,null,"ADMIN","scope-test",UUID.randomUUID().toString(),"system:acceptance","later revoke","correction",Instant.now(),null,0)));
                deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                String waiting="select count(*) from pg_stat_activity where wait_event_type='Lock' and query like 'UPDATE entitlement.entitlement_grant%'";
                while(count(waiting)==0 && System.nanoTime()<deadline) Thread.sleep(20);
                assertEquals(1,count(waiting),"Real grant UPDATE must wait for acceptance commit");
                blocker.createStatement().execute("select pg_advisory_unlock("+lock+")");
                String job=createdRender(pending.get(20,TimeUnit.SECONDS));
                mutation.get(20,TimeUnit.SECONDS);
                var fixed=context.getBean(ExecutionContextQueries.class).get(tenant,projectA,job);
                assertEquals(0,fixed.entitlementGrantVersion());
                assertEquals(1,count("select count(*) from entitlement.entitlement_grant where id=? and version=1 and grant_status='REVOKED'",grant));
                assertEquals(403,callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)).statusCode());
                assertEquals(fixed,context.getBean(ExecutionContextQueries.class).get(tenant,projectA,job));
                assertEquals(1,count("select count(*) from render.render_job where tenant_id=?",tenant));
                assertEquals(1,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));
            } finally {blocker.createStatement().execute("select pg_advisory_unlock("+lock+")");}
        } finally {jdbc.execute("drop trigger "+hook+" on render.render_execution_context");jdbc.execute("drop function "+hook+"()");}
    }
}
