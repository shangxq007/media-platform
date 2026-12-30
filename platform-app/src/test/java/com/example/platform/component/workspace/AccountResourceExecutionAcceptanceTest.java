package com.example.platform.component.workspace;
import com.example.platform.artifact.contract.ArtifactScope;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.domain.ArtifactCommitRequest;
import com.example.platform.artifact.domain.ArtifactCommitService;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.artifact.infrastructure.ArtifactSourceFactsStore;
import com.example.platform.identity.api.authorization.ProjectMembers;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.storage.api.IssuanceIdempotencyKey;
import com.example.platform.storage.api.StorageOwnershipScope;
import com.example.platform.storage.api.StorageSourceUploadPort;

import com.example.platform.identity.app.*;
import com.example.platform.identity.api.dto.*;
import com.example.platform.identity.domain.*;
import com.example.platform.identity.infrastructure.RoleRepository;
import com.example.platform.shared.authorization.*;
import com.example.platform.shared.commercial.*;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.entitlement.domain.*;
import com.example.platform.render.api.context.*;
import com.example.platform.render.app.RenderAcceptanceContextService;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;
import com.example.platform.shared.web.TenantContext;
import static org.junit.jupiter.api.Assertions.*;

/** Real auth/application/PostgreSQL path. No provider rendering or settlement is claimed. */
class AccountResourceExecutionAcceptanceTest extends WorkspaceAuthorityHttpTest {
    String tenantB,ownerB,membershipB,account,wsA,wsB,projectA,projectB;
    AccountMembershipService accounts;
    @org.junit.jupiter.api.io.TempDir static java.nio.file.Path storageRoot;

    @org.springframework.test.context.DynamicPropertySource
    static void storage(org.springframework.test.context.DynamicPropertyRegistry registry) {
        // API planning uses the real in-process declaration. No Worker or native bundle is started.
        registry.add("platform.bmf-provider.enabled", () -> "true");
        registry.add("app.storage.local-root", () -> storageRoot.toString());
    }

    private static final String SOURCE_DIGEST = "8f122a981d2dc5f25a6dacfda3f4a8676009c640db122a407a243e316008362f";
    private final String artifactB = "art_acct_probe_b_" + UUID.randomUUID();
    private final String artifactA = "art_acct_probe_a_" + UUID.randomUUID();
    private final Map<String, String> initialized = new HashMap<>();

    @BeforeEach void provisionScope(org.junit.jupiter.api.TestInfo info) throws Exception {
        // Inherited HTTP cases own their own workspace counts and fixtures.
        if (info.getTestMethod().orElseThrow().getDeclaringClass() == WorkspaceAuthorityHttpTest.class) return;
        accounts=context.getBean(AccountMembershipService.class);
        account=accounts.resolve("urn:media-platform:local-hmac",member,tenant).accountId();
        tenantB=ProjectMembers.tenant(context, "Tenant B");
        ownerB=user(tenantB);
        membershipB=accounts.createMembership(operator(),account,tenantB,"member-b-"+UUID.randomUUID(),UUID.randomUUID()+"@test.invalid","VIEWER").membershipId();
        wsA=create();wsB=readId(callScope(tenantB,ownerB,"POST","/api/workspaces",Map.of("name","B")),"id");
        assertEquals(200,add(wsA,member,"EDITOR",creator).statusCode());
        assertEquals(200,callScope(tenantB,ownerB,"POST","/api/workspaces/"+wsB+"/members",Map.of("userId",membershipB,"role","VIEWER")).statusCode());
        permissions(tenant,wsA,creator,creator,"READ","WRITE","CREATE");permissions(tenant,wsA,creator,member,"READ","WRITE");
        permissions(tenantB,wsB,ownerB,ownerB,"READ","WRITE","CREATE");permissions(tenantB,wsB,ownerB,membershipB,"READ");
        projectA=readId(callScope(tenant,creator,"POST","/api/identity/tenants/"+tenant+"/projects",Map.of("name","A Project","workspaceId",wsA)),"id");
        projectB=readId(callScope(tenantB,ownerB,"POST","/api/identity/tenants/"+tenantB+"/projects",Map.of("name","B Project","workspaceId",wsB)),"id");
    }

    // Use the one-second, 16x16 video fixture. The bytes and receipt are real. This test supplies
    // its known stream metadata and exercises admission, not probing or worker execution.
    private void commitSource(String scope, String author, String project, String workspace, String artifact) throws Exception {
        byte[] bytes;
        try (var input = getClass().getResourceAsStream("/render-output-fixture.mp4")) {
            bytes = Objects.requireNonNull(input).readAllBytes();
        }
        asScope(scope, author, () -> {
            var issued = context.getBean(StorageSourceUploadPort.class).writeSource(
                    new StorageOwnershipScope(scope, project), new IssuanceIdempotencyKey(artifact),
                    new java.io.ByteArrayInputStream(bytes), bytes.length, "video/mp4").issuance();
            var placement = issued.placement();
            var digest = placement.committedDigest();
            assertEquals(SOURCE_DIGEST, digest.canonicalValue());
            var id = new ArtifactId(artifact);
            var now = issued.receipt().issuedAt();
            var second = MediaTime.ofTicks(1, 1);
            var span = new ArtifactSourceFacts.PlaybackInterval(MediaTime.ZERO, second);
            var stream = new ArtifactSourceFacts.Stream(artifact + ":s0", ArtifactSourceFacts.Kind.VIDEO,
                    second, "1:1", false, span, new ArtifactSourceFacts.DecodedCoverage(List.of(span)),
                    null, new ArtifactSourceFacts.NativePictureRaster(16, 16, true));
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                context.getBean(ArtifactCommitService.class).commit(new ArtifactCommitRequest(
                        id, scope, digest, bytes.length, ArtifactMediaType.VIDEO, ArtifactKind.SOURCE_MEDIA, 1,
                        issued.objectId(), placement.replicaId(), placement.location().providerId(), ReplicaRole.PRIMARY,
                        placement.location().region(), artifact, List.of(), now, now, null, project, workspace));
                context.getBean(ArtifactSourceFactsStore.class).record(new ArtifactScope(scope, workspace, project),
                        id, digest, new ArtifactSourceFacts(second, List.of(stream), new ArtifactSourceFacts.StreamCounts(1, 0)));
            });
        });
    }
    CanonicalActor operator(){return CanonicalActor.system("system:identity-provisioning",null);}
    HttpResponse<String> callScope(String scope,String subject,String method,String path,Object body) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Authorization","Bearer "+token(subject,scope))
                .header("Content-Type","application/json").header("X-User-ID",creator);
        return http.send(req.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    String readId(HttpResponse<String> r,String field)throws Exception{assertEquals(200,r.statusCode(),r.body());return json.readTree(r.body()).get(field).asText();}
    void asScope(String scope,String subject,Runnable work){
        var req=new MockHttpServletRequest();req.setAttribute("auth.subject",subject);req.setAttribute("jwt.issuer","urn:media-platform:local-hmac");req.setAttribute("jwt.tenantId",scope);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));TenantContext.set(scope);
        try{work.run();}finally{RequestContextHolder.resetRequestAttributes();TenantContext.clear();}
    }
    void permissions(String scope,String ws,String ownerId,String target,String... keys){
        var roles=context.getBean(RoleRepository.class);var permissionService=context.getBean(PermissionService.class);
        var role=context.getBean(RoleService.class).createRole("scope-"+UUID.randomUUID(),"Explicit content role",null,Role.RoleScope.WORKSPACE);
        for(String key:keys){var permission=roles.findAllPermissions().stream().filter(p->key.equals(p.permissionKey())).findFirst()
                .orElseGet(()->permissionService.createPermission(key,key,null,"PROJECT"));roles.saveRolePermission(new RolePermission("rp-"+UUID.randomUUID(),role.id(),permission.id(),Instant.now()));}
        asScope(scope,ownerId,()->ProjectMembers.assign(owner, ws, memberId(ws,target), role.roleKey(), ownerId));
    }
    String entitlement(String scope){Instant issued = Instant.now();String id="grant-"+UUID.randomUUID();context.getBean(EntitlementService.class).execute(new EntitlementGrantCommand(
            EntitlementCommandType.GRANT,PrincipalRef.tenantScoped(scope,PrincipalType.ORGANIZATION,scope),id,"render.job.create",null,"ADMIN","scope-test",UUID.randomUUID().toString(),"system:acceptance","test","scope-test",issued,issued.plusSeconds(600),0));return id;}
    static final String SUBMIT = "/api/render-jobs";

    final Map<String,Object> submitBody(String project) throws Exception {
        String scope = project.equals(projectA) ? tenant : tenantB;
        String author = project.equals(projectA) ? creator : ownerB;
        if (!initialized.containsKey(project)) {
            var init = callScope(scope, author, "POST", "/api/tenants/" + scope + "/projects/" + project
                    + "/timeline-operations/initialize", Map.of("trackId", "track-1", "commandId", UUID.randomUUID().toString()));
            assertEquals(201, init.statusCode(), init.body());
            var created = json.readTree(init.body());
            var revision = created.required("newRevisionId").asText();
            assertFalse(revision.isBlank());
            String artifact = project.equals(projectA) ? artifactA : artifactB;
            commitSource(scope, author, project, project.equals(projectA) ? wsA : wsB, artifact);
            String clip = "/api/tenants/" + scope + "/projects/" + project + "/timeline-operations/add-media-clip";
            var draft = new HashMap<String,Object>();
            draft.put("baseRevisionId", revision);
            draft.put("baseContentHash", created.required("resultContentHash").asText());
            draft.put("trackId", "track-1");
            draft.put("clipId", "clip-0");
            draft.put("artifactId", artifact);
            draft.put("contentDigest", SOURCE_DIGEST);
            draft.put("mediaStreamId", artifact + ":s0");
            draft.put("sourceStart", "0");
            draft.put("sourceEnd", "1");
            draft.put("timelineStart", "0");
            draft.put("timelineEnd", "1");
            draft.put("rateNumerator", 1);
            draft.put("rateDenominator", 1);
            draft.put("direction", "FORWARD");
            var preview = callScope(scope, author, "POST", clip + "/preview", draft);
            assertEquals(200, preview.statusCode(), preview.body());
            var applied = callScope(scope, author, "POST", clip + "/apply", Map.of(
                    "request", draft, "expectedPlanDigest", json.readTree(preview.body()).required("planDigest").asText(),
                    "applyCommandId", UUID.randomUUID().toString()));
            assertEquals(201, applied.statusCode(), applied.body());
            initialized.put(project, json.readTree(applied.body()).required("newRevisionId").asText());
        }
        return Map.of("revisionId", initialized.get(project), "profile", "default", "outputFormat", "MP4",
                "extent", Map.of("startMillis", 0, "endMillis", 1000, "frameRateNumerator", 1, "frameRateDenominator", 1));
    }

    final String createdRender(HttpResponse<String> response) throws Exception {
        assertEquals(201, response.statusCode(), response.body());
        String id = json.readTree(response.body()).path("renderJobId").asText();
        assertFalse(id.isBlank());
        return id;
    }

    @Test void oneAccountTwoMembershipsAndImmutableAcceptedTaskContext() throws Exception {
        var a=json.readTree(callScope(tenant,member,"GET","/api/identity/session",null).body());
        var b=json.readTree(callScope(tenantB,member,"GET","/api/identity/session",null).body());
        assertEquals(account,a.get("accountId").asText());assertEquals(account,b.get("accountId").asText());
        assertEquals(member,a.get("actorId").asText());assertEquals(membershipB,b.get("actorId").asText());assertNotEquals(member,membershipB);
        assertEquals("MEMBER",a.get("roles").get(0).asText());assertEquals("VIEWER",b.get("roles").get(0).asText());
        assertEquals(200,callScope(tenant,member,"GET","/api/tenants/"+tenant+"/projects/"+projectA+"/articles/sources",null).statusCode());
        assertEquals(200,callScope(tenantB,member,"GET","/api/tenants/"+tenantB+"/projects/"+projectB+"/articles/sources",null).statusCode());
        assertEquals(1,json.readTree(callScope(tenant,member,"GET","/api/identity/tenants/"+tenant+"/projects",null).body()).size());
        assertEquals(1,json.readTree(callScope(tenantB,member,"GET","/api/identity/tenants/"+tenantB+"/projects",null).body()).size());
        long jobs=count("select count(*) from render.render_job where tenant_id in (?,?)",tenant,tenantB);
        // Resource rights without feature entitlement cannot create a task.
        assertEquals(403,callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)).statusCode());
        assertEquals(jobs,count("select count(*) from render.render_job where tenant_id in (?,?)",tenant,tenantB));
        String grant=entitlement(tenant);entitlement(tenantB);
        // Tenant B entitlement cannot turn VIEWER's READ into WRITE or charge tenant A.
        assertEquals(403,callScope(tenantB,member,"POST",SUBMIT,submitBody(projectB)).statusCode());
        var response=callScope(tenant,member,"POST",SUBMIT,submitBody(projectA));String job=createdRender(response);
        var contexts=context.getBean(ExecutionContextQueries.class);var fixed=contexts.get(tenant,projectA,job);
        assertEquals(account,fixed.accountId());assertEquals(member,fixed.tenantMembershipId());assertEquals(wsA,fixed.workspaceId());assertEquals(projectA,fixed.projectId());
        assertEquals(tenant,fixed.tenantId());assertEquals(tenant,fixed.consumptionPrincipalId());assertEquals("ORGANIZATION",fixed.consumptionPrincipalType());assertNull(fixed.allocationSourceId());
        assertTrue(fixed.commercialEvidence().stream().anyMatch(e->e.toString().contains(grant)));
        assertEquals(grant,fixed.entitlementGrantId());assertEquals(0,fixed.entitlementGrantVersion());
        // The next authenticated request selects B; accepted A facts are unchanged.
        assertEquals(200,callScope(tenantB,member,"GET","/api/identity/session",null).statusCode());assertEquals(fixed,contexts.get(tenant,projectA,job));
        assertEquals(403,callScope(tenantB,member,"GET","/api/tenants/"+tenant+"/projects/"+projectA+"/render-jobs/"+job+"/execution-context",null).statusCode());
        var reconstructed=new RenderAcceptanceContextService(context.getBean(com.example.platform.identity.api.project.ProjectScopeQueries.class),
                context.getBean(com.example.platform.identity.api.authorization.CanonicalActorResolver.class),context.getBean(com.example.platform.identity.api.authorization.AuthorizationDecisionPort.class),
                context.getBean(com.example.platform.entitlement.api.commercial.CommercialAdmissionPort.class),jdbc,context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class));
        try(var worker=Executors.newSingleThreadExecutor()){
            assertEquals(fixed,worker.submit(()->reconstructed.get(tenant,projectA,job)).get(10,TimeUnit.SECONDS));
            assertEquals(fixed,worker.submit(()->reconstructed.get(tenant,projectA,job)).get(10,TimeUnit.SECONDS));
        }
        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("update render.render_execution_context set tenant_id=? where job_id=?",tenantB,job));assertEquals(fixed,contexts.get(tenant,projectA,job));
        assertEquals(jobs+1,count("select count(*) from render.render_job where tenant_id in (?,?)",tenant,tenantB));
        context.getBean(EntitlementService.class).execute(new EntitlementGrantCommand(EntitlementCommandType.REVOKE,
                PrincipalRef.tenantScoped(tenant,PrincipalType.ORGANIZATION,tenant),grant,null,null,"ADMIN","scope-test",UUID.randomUUID().toString(),"system:acceptance","revocation","scope-test",Instant.now(),null,0));
        assertEquals(fixed,contexts.get(tenant,projectA,job));
        assertEquals(403,callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)).statusCode());
    }
    @Test void forgedScopesRevocationAndIndependentMembershipDisableFailClosed() throws Exception {
        entitlement(tenant);entitlement(tenantB);long before=count("select count(*) from render.render_job");long quota=count("select count(*) from entitlement.quota_usage");
        var stale=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+SUBMIT))
                .header("Authorization","Bearer "+token(member,tenant)).header("X-Tenant-ID",tenantB).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(submitBody(projectA)))).build();
        assertEquals(403,http.send(stale,HttpResponse.BodyHandlers.ofString()).statusCode());
        // Workspace hints and allocation mode are internal acceptance arguments, never HTTP authorities.
        asScope(tenant,member,() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var acceptance = context.getBean(com.example.platform.render.app.RenderAcceptanceContextService.class);
            var actor = context.getBean(com.example.platform.identity.api.authorization.CanonicalActorResolver.class)
                    .resolveCurrentActor().orElseThrow();
            var initiator = com.example.platform.render.api.request.RenderInitiator.from(actor);
            assertEquals(com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION,
                    assertThrows(com.example.platform.shared.web.PlatformException.class,
                            () -> acceptance.prepare(tenant,projectA,initiator,wsB,"TENANT_ORGANIZATION")).getErrorCode());
            assertEquals(com.example.platform.shared.web.CommonErrorCode.INVALID_REQUEST,
                    assertThrows(com.example.platform.shared.web.PlatformException.class,
                            () -> acceptance.prepare(tenant,projectA,initiator,wsA,"WORKSPACE_POOL")).getErrorCode());
            tx.setRollbackOnly();
        }));
        assertEquals(403,callScope(tenant,member,"POST",SUBMIT,submitBody(projectB)).statusCode());
        assertEquals(403,callScope(tenant,member,"GET","/api/tenants/"+tenant+"/projects/"+projectB+"/articles/sources",null).statusCode());
        var unsupported=new HashMap<>(submitBody(projectA));unsupported.put("allocationMode","WORKSPACE_POOL");
        assertEquals(400,callScope(tenant,member,"POST",SUBMIT,unsupported).statusCode());
        accounts.setMembershipActive(operator(),account,tenant,false);
        assertEquals(403,callScope(tenant,member,"GET","/api/identity/session",null).statusCode());
        assertEquals(200,callScope(tenantB,member,"GET","/api/identity/session",null).statusCode());
        assertEquals(1,count("select count(*) from identity.account where id=? and status='ACTIVE'",account));
        assertEquals(1,count("select count(*) from artifacts.artifact where tenant_id=? and project_id=? and id=? "
                + "and workspace_id=? and content_digest=? and state='AVAILABLE'",tenant,projectA,artifactA,wsA,SOURCE_DIGEST));
        accounts.setMembershipActive(operator(),account,tenant,true);assertEquals(204,call("DELETE",path(wsA)+"/members/"+member,null,creator).statusCode());
        assertEquals(403,callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)).statusCode());
        assertEquals(before,count("select count(*) from render.render_job"));assertEquals(quota,count("select count(*) from entitlement.quota_usage"));
    }
    @Test void accountLinkConcurrencyAndTransactionRollbackPreserveIdentity() throws Exception {
        var start=new CountDownLatch(1);
        try(var workers=Executors.newFixedThreadPool(2)){
            Callable<String> create=()->{start.await();return accounts.provisionVerifiedAccount(operator(),"issuer-test","subject-test");};
            var a=workers.submit(create);var b=workers.submit(create);start.countDown();assertEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }
        assertEquals(1,count("select count(*) from identity.account where issuer='issuer-test' and subject='subject-test'"));
        assertEquals(membershipB,accounts.linkMembership(operator(),account,tenantB,membershipB).membershipId());
        assertThrows(RuntimeException.class,()->accounts.linkMembership(operator(),account,tenantB,ownerB));
        long before=count("select count(*) from identity.account");
        assertThrows(IllegalStateException.class,()->new TransactionTemplate(transactions).execute(t->{accounts.provisionVerifiedAccount(operator(),"issuer-test","rolled-back");throw new IllegalStateException("after account insert");}));
        assertEquals(before,count("select count(*) from identity.account"));assertEquals(member,accounts.resolve("urn:media-platform:local-hmac",member,tenant).membershipId());
        String ownerAccount=accounts.resolve("urn:media-platform:local-hmac",creator,tenant).accountId();
        assertThrows(RuntimeException.class,()->accounts.setMembershipActive(operator(),ownerAccount,tenant,false));
        assertEquals(200,call("GET",path(wsA),null,creator).statusCode());
    }

    @Test void duplicateMembershipCreationAndVerifiedIssuerKeysDoNotMergeByEmail() throws Exception {
        String c=ProjectMembers.tenant(context, "C");
        var start=new CountDownLatch(1);
        try(var threads=Executors.newFixedThreadPool(2)){
            Callable<String> create=()->{start.await();return accounts.createMembership(operator(),account,c,"same","same@test.invalid","VIEWER").membershipId();};
            var a=threads.submit(create);var b=threads.submit(create);start.countDown();assertEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }
        assertEquals(1,count("select count(*) from identity.\"user\" where account_id=? and tenant_id=?",account,c));
        assertThrows(RuntimeException.class,()->accounts.createMembership(operator(),account,c,"same","same@test.invalid","ADMIN"));
        String one=accounts.provisionVerifiedAccount(operator(),"issuer-one","same-subject"),two=accounts.provisionVerifiedAccount(operator(),"issuer-two","same-subject");
        assertNotEquals(one,two);
        var first=accounts.createMembership(operator(),one,c,"first","same@test.invalid","MEMBER");
        var second=accounts.createMembership(operator(),two,c,"second","same@test.invalid","MEMBER");
        assertNotEquals(first.membershipId(),second.membershipId());
        assertEquals(one,accounts.resolve("issuer-one","same-subject",c).accountId());
        assertEquals(two,accounts.resolve("issuer-two","same-subject",c).accountId());
    }
    @Test void resourceAndTaskFailuresRollBackWithoutIdentityOrQuotaSideEffects() throws Exception {
        long usersBefore=count("select count(*) from identity.\"user\""),accountsBefore=count("select count(*) from identity.account");
        assertThrows(IllegalStateException.class,()->new TransactionTemplate(transactions).execute(t->{
            String a=accounts.provisionVerifiedAccount(operator(),"rollback-issuer",UUID.randomUUID().toString());
            accounts.createMembership(operator(),a,tenant,"rollback","same@test.invalid","MEMBER");throw new IllegalStateException("after identity writes");
        }));
        assertEquals(usersBefore,count("select count(*) from identity.\"user\""));assertEquals(accountsBefore,count("select count(*) from identity.account"));
        long projectsBefore=count("select count(*) from identity.project where tenant_id=?",tenant);
        asScope(tenant,creator,()->assertThrows(IllegalStateException.class,()->new TransactionTemplate(transactions).execute(t->{
            ProjectMembers.project(context, tenant, "rollback", wsA);throw new IllegalStateException("after project write");
        })));
        assertEquals(projectsBefore,count("select count(*) from identity.project where tenant_id=?",tenant));
        entitlement(tenant);long jobsBefore=count("select count(*) from render.render_job where tenant_id=?",tenant),quotaBefore=count("select count(*) from entitlement.quota_usage");
        String fault="scope_fault_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("create function "+fault+"() returns trigger language plpgsql as $$ begin raise exception 'controlled context persistence failure'; return new; end $$");
        try {
            jdbc.execute("create trigger "+fault+" before insert on render.render_execution_context for each row when (new.tenant_id='"+tenant+"') execute function "+fault+"()");
            assertEquals(500,callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)).statusCode());
            assertEquals(jobsBefore,count("select count(*) from render.render_job where tenant_id=?",tenant));
            assertEquals(0,count("select count(*) from render.render_execution_context where tenant_id=?",tenant));assertEquals(quotaBefore,count("select count(*) from entitlement.quota_usage"));
        } finally {jdbc.execute("drop trigger if exists "+fault+" on render.render_execution_context");jdbc.execute("drop function "+fault+"()");}
        String job=createdRender(callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)));
        assertEquals(tenant,context.getBean(ExecutionContextQueries.class).get(tenant,projectA,job).consumptionPrincipalId());
    }
    @Test void exhaustedQuotaDoesNotFallbackToAnotherTenant() throws Exception {
        entitlement(tenant);entitlement(tenantB);var now=Instant.now();var month=java.time.YearMonth.from(now.atZone(java.time.ZoneOffset.UTC));
        Instant start=month.atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(),end=month.plusMonths(1).atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        context.getBean(com.example.platform.entitlement.app.QuotaUsageAuthority.class).execute(new QuotaUsageCommand(
                PrincipalRef.tenantScoped(tenant,PrincipalType.ORGANIZATION,tenant),"render.job.create",start,end,10000,10000,
                "fill-"+UUID.randomUUID(),QuotaOperationKind.CONSUMPTION,"scope-test","acceptance capacity control",now));
        long jobsBefore=count("select count(*) from render.render_job"),operations=count("select count(*) from entitlement.quota_usage_operation");
        assertEquals(403,callScope(tenant,member,"POST",SUBMIT,submitBody(projectA)).statusCode());
        assertEquals(jobsBefore,count("select count(*) from render.render_job"));assertEquals(operations,count("select count(*) from entitlement.quota_usage_operation"));
        assertEquals(0,count("select count(*) from entitlement.quota_usage where tenant_id=?",tenantB));
    }
    @Test void migrationPreservesAmbiguousHistoryAndOnlyConvertsKnownScopeEncodings() {
        assertEquals(1,count("select count(*) from identity.\"user\" where id='member-old' and account_id is null"));
        assertEquals(1,count("select count(*) from identity.project where id='project-old' and workspace_id is null"));
        assertEquals(1,count("select count(*) from identity.user_role_assignment where id='role-old' "
                + "and project_id='project-old' and workspace_id is null and not scope_unresolved"));
        assertEquals(1,count("select count(*) from identity.user_role_assignment where id='tenant-role' "
                + "and project_id is null and workspace_id is null and not scope_unresolved"));
        assertEquals(2,count("select count(*) from identity.user_role_assignment where scope_unresolved and project_id is null "
                + "and ((id='ambiguous-project' and workspace_id='project-old') "
                + "or (id='ambiguous-tenant' and workspace_id='tenant-old'))"));
        var roles = context.getBean(RoleRepository.class);
        assertEquals(Set.of("role-old", "tenant-role"), roles.findUserRoleAssignmentsByUserId("member-old")
                .stream().map(UserRoleAssignment::id).collect(java.util.stream.Collectors.toSet()));
        assertTrue(roles.findUserRoleAssignmentsByWorkspaceId("project-old").isEmpty());
        assertTrue(roles.findUserRoleAssignmentsByWorkspaceId("tenant-old").isEmpty());
        assertUpgradeReplay();
    }

    final void assertUpgradeReplay() {
        var before = jdbc.queryForList("select id, share_epoch from identity.user_role_assignment order by id");
        var flyway = org.flywaydb.core.Flyway.configure().dataSource(jdbc.getDataSource())
                .defaultSchema("public").locations("classpath:db/migration").load();
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(before, jdbc.queryForList("select id, share_epoch from identity.user_role_assignment order by id"));
    }

    // Use the actual upgraded scope and isolation flag with this HTTP case's independent authenticated member.
    final String bindUpgradedScope(String key) {
        String id = "scope-" + UUID.randomUUID();
        jdbc.update("delete from identity.user_role_assignment where user_id=? and workspace_id=?", member, wsA);
        assertEquals(1, jdbc.update("""
                insert into identity.user_role_assignment
                    (id,tenant_id,workspace_id,project_id,user_id,role_id,assigned_by,created_at,scope_unresolved)
                select ?, case when tenant_id is not null then ? end,
                       case when workspace_id is not null then ? end, case when project_id is not null then ? end,
                       ?,role_id,assigned_by,created_at,scope_unresolved
                from identity.user_role_assignment where id=?
                """, id, tenant, wsA, projectA, member, key));
        return id;
    }

    @Test void subscriptionBeneficiaryIsTenantAndBillingManagementDoesNotGrantContent() throws Exception {
        var billing=context.getBean(com.example.platform.billing.app.SubscriptionBillingService.class);
        String plan="plan-"+UUID.randomUUID();billing.createPlan(plan,"Scoped",null,"MONTHLY",100,"USD",Map.of());
        var request=new HashMap<String,Object>();request.put("tenantId",tenant);request.put("userId",creator);request.put("contractId","sub-"+UUID.randomUUID());
        request.put("planKey",plan);request.put("periodDays",30);request.put("idempotencyKey",UUID.randomUUID().toString());request.put("actor",creator);request.put("reason","test");request.put("traceId","test");request.put("effectiveAt",Instant.now().toString());
        // The withdrawn purchase route cannot grant an entitlement to either role.
        assertEquals(404,callScope(tenant,creator,"POST","/api/billing/subscriptions",request).statusCode());
        String subject="billing-subject-"+UUID.randomUUID();String a=accounts.provisionVerifiedAccount(operator(),"urn:media-platform:local-hmac",subject);
        var admin=accounts.createMembership(operator(),a,tenant,"billing-admin","billing@test.invalid","ADMIN");
        assertEquals(403,callScope(tenant,subject,"GET","/api/identity/admin/tenants",null).statusCode());
        accounts.setPlatformAdministrator(operator(),a,true);
        assertEquals(200,callScope(tenant,subject,"GET","/api/identity/admin/tenants",null).statusCode());
        assertEquals(404,callScope(tenant,subject,"POST","/api/billing/subscriptions",request).statusCode());
        assertEquals(0,count("select count(*) from billing.subscription_contract where tenant_id=?", tenant));
        assertEquals(0,count("select count(*) from billing.subscription_command where tenant_id=?", tenant));
        // Simulate an existing historical obligation via the isolated fixture only.
        asScope(tenant,subject,() -> billing.execute(new com.example.platform.billing.domain.SubscriptionCommand(
                com.example.platform.billing.domain.SubscriptionCommandType.CREATE,
                com.example.platform.shared.commercial.PrincipalRef.tenantScoped(tenant,
                        com.example.platform.shared.commercial.PrincipalType.ORGANIZATION, tenant),
                request.get("contractId").toString(), plan, plan, 30,
                com.example.platform.billing.domain.SubscriptionContractRole.BASE, 0,
                request.get("idempotencyKey").toString(), admin.membershipId(), "test", "test", Instant.now())));
        var response=callScope(tenant,subject,"GET","/api/billing/subscriptions/current",null);
        assertEquals(200,response.statusCode(),response.body());
        assertEquals(tenant,json.readTree(response.body()).get("beneficiaryTenantId").asText());
        assertEquals(1,count("select count(*) from billing.subscription_contract where tenant_id=? and subject_type='ORGANIZATION' and subject_id=?",tenant,tenant));
        assertEquals(1,count("select count(*) from billing.subscription_command where tenant_id=? and actor=?",tenant,admin.membershipId()));
        assertEquals(403,callScope(tenant,subject,"GET","/api/tenants/"+tenant+"/projects/"+projectA+"/articles/sources",null).statusCode());
        assertEquals(200,callScope(tenant,member,"GET","/api/billing/subscriptions/current",null).statusCode());
    }
    @Test void projectRoleBindingsStayProjectScopedAndMembershipRevocationRemovesThem() throws Exception {
        commitSource(tenant, creator, projectA, wsA, artifactA);
        assertEquals(200,add(wsA,outsider,"VIEWER",creator).statusCode());
        String second=readId(callScope(tenant,creator,"POST","/api/identity/tenants/"+tenant+"/projects",Map.of("name","Second","workspaceId",wsA)),"id");
        var roles=context.getBean(RoleRepository.class);var role=context.getBean(RoleService.class).createRole("project-"+UUID.randomUUID(),"Project read",null,Role.RoleScope.WORKSPACE);
        var read=roles.findAllPermissions().stream().filter(p->"READ".equals(p.permissionKey())).findFirst().orElseThrow();
        roles.saveRolePermission(new RolePermission("rp-"+UUID.randomUUID(),role.id(),read.id(),Instant.now()));
        jdbc.update("insert into identity.user_role_assignment(id,tenant_id,project_id,user_id,role_id,created_at) values (?,?,?,?,?,now())","pr-"+UUID.randomUUID(),tenant,projectA,outsider,role.id());
        // An independent tenant READ binding must not expand into content access.
        jdbc.update("insert into identity.user_role_assignment(id,tenant_id,user_id,role_id,created_at) values (?,?,?,?,now())","tr-"+UUID.randomUUID(),tenant,outsider,role.id());
        assertEquals(200,callScope(tenant,outsider,"GET","/api/tenants/"+tenant+"/projects/"+projectA+"/articles/sources",null).statusCode());
        assertEquals(403,callScope(tenant,outsider,"GET","/api/tenants/"+tenant+"/projects/"+second+"/articles/sources",null).statusCode());
        assertEquals(204,call("DELETE",path(wsA)+"/members/"+outsider,null,creator).statusCode());
        assertEquals(0,count("select count(*) from identity.user_role_assignment where user_id=? and project_id=?",outsider,projectA));
        assertEquals(1,count("select count(*) from identity.user_role_assignment where user_id=? and workspace_id is null and project_id is null",outsider));
        assertEquals(200,add(wsA,outsider,"VIEWER",creator).statusCode());
        assertEquals(403,callScope(tenant,outsider,"GET","/api/tenants/"+tenant+"/projects/"+projectA+"/articles/sources",null).statusCode());
        assertEquals(1,count("select count(*) from artifacts.artifact where tenant_id=? and project_id=? and id=? "
                + "and workspace_id=? and content_digest=? and state='AVAILABLE'",tenant,projectA,artifactA,wsA,SOURCE_DIGEST));
    }

    @Test void unresolvedProjectRequiresExplicitIdempotentOwnerMapping() throws Exception {
        String old="old-project-"+UUID.randomUUID();
        jdbc.update("insert into identity.project(id,tenant_id,name,status,created_at) values (?,?,?,'ACTIVE',now())",old,tenant,"Unresolved history");
        long jobs=count("select count(*) from render.render_job");entitlement(tenant);
        // An unresolved project cannot own an initialized revision. Exercise the scope owner before planning.
        assertEquals(com.example.platform.shared.web.CommonErrorCode.CONFLICT,
                assertThrows(com.example.platform.shared.web.PlatformException.class,
                        () -> context.getBean(ProjectScopeService.class).resolveForAcceptance(tenant,old)).getErrorCode());
        assertEquals(jobs,count("select count(*) from render.render_job"));assertEquals(1,count("select count(*) from identity.project where id=? and workspace_id is null",old));
        var scopes=context.getBean(ProjectScopeService.class);
        assertThrows(RuntimeException.class,()->scopes.bindUnmappedProject(operator(),tenant,old,wsB));
        assertEquals(wsA,scopes.bindUnmappedProject(operator(),tenant,old,wsA).workspaceId());
        assertEquals(wsA,scopes.bindUnmappedProject(operator(),tenant,old,wsA).workspaceId());
        assertEquals(200,callScope(tenant,member,"GET","/api/identity/projects/"+old,null).statusCode());
        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("update identity.project set workspace_id=? where id=?",wsB,old));
        assertEquals(wsA,jdbc.queryForObject("select workspace_id from identity.project where id=?",String.class,old));
    }

    @Test void projectImportCreatesOnlyInExplicitAuthorizedWorkspace() throws Exception {
        Map<String,Object> payload=Map.of("schemaVersion","project-export-v1","exportMode","metadata_only","project",Map.of("projectId","historical-source","name","Imported"));
        var body=new HashMap<String,Object>();body.put("payload",payload);body.put("createNewProject",true);body.put("workspaceId",wsA);body.put("assetImportPolicy","metadata_only");
        var response=callScope(tenant,creator,"POST","/api/identity/tenants/"+tenant+"/project-imports",body);
        String project=readId(response,"projectId");assertEquals(wsA,jdbc.queryForObject("select workspace_id from identity.project where id=?",String.class,project));
        long before=count("select count(*) from identity.project where tenant_id=?",tenant);body.put("workspaceId",wsB);
        assertEquals(403,callScope(tenant,creator,"POST","/api/identity/tenants/"+tenant+"/project-imports",body).statusCode());
        assertEquals(before,count("select count(*) from identity.project where tenant_id=?",tenant));
    }

    @Test void archiveImportChecksCreationAndCommitsOnlyScrubbedMetadata() throws Exception {
        var response = uploadShell(creator, wsA, "archived-source");
        String id = readId(response, "targetProjectId");
        var preview = Map.of("exportPackage", Map.of("schemaVersion", "project-export-v1",
                "exportMode", "metadata_only", "project", Map.of("projectId", "source")));
        String suffix = "/project-imports/preview";
        assertEquals(403, call("POST", "/api/identity/tenants/" + tenantB + suffix, preview, creator).statusCode());
        assertEquals(0, count("select count(*) from policy.audit_records where event_tenant=? and action='PROJECT_IMPORT_PREVIEW'", tenant));
        assertEquals(200, call("POST", "/api/identity/tenants/" + tenant + suffix, preview, creator).statusCode());
        assertEquals(1, count("select count(*) from policy.audit_records where event_tenant=? and action='PROJECT_IMPORT_PREVIEW'", tenant));
        assertEquals(wsA, jdbc.queryForObject("select workspace_id from identity.project where tenant_id=? and id=?",
                String.class, tenant, id));
        var metadata = context.getBean(ProjectImportMetadataRepository.class)
                .findByProjectId(id, tenant).orElseThrow();
        assertEquals("archived-source", metadata.sourceProjectId());
        assertEquals(1920, json.readTree(metadata.spatialPlanJson()).path("width").asInt());
        assertEquals("video.blur", json.readTree(metadata.renderPlanJson()).at("/operations/0/effectKey").asText());
        assertFalse((metadata.spatialPlanJson() + metadata.renderPlanJson() + response.body()).contains("private-marker"));
        assertEquals(1, count("select count(*) from policy.audit_records where action='PROJECT_IMPORT_SHELL' "
                + "and event_tenant=? and resource_id=? and payload not like '%private-marker%'", tenant, id));

        long before = count("select count(*) from identity.project where tenant_id=?", tenant);
        assertEquals(400, uploadShell(creator, null, "missing").statusCode());
        assertEquals(403, uploadShell(creator, wsB, "foreign").statusCode());
        assertEquals(403, uploadShell(member, wsA, "no-create").statusCode());
        assertEquals(204, call("DELETE", path(wsA) + "/members/" + member, null, creator).statusCode());
        assertEquals(403, uploadShell(member, wsA, "revoked").statusCode());
        // V1 source_project_id is varchar(64). This fails after project insertion.
        var failure = uploadShell(creator, wsA, "x".repeat(65));
        assertEquals(500, failure.statusCode());
        assertFalse(failure.body().contains("private-marker"));
        assertEquals(before, count("select count(*) from identity.project where tenant_id=?", tenant));
        assertEquals(1, count("select count(*) from identity.project_import_metadata where tenant_id=?", tenant));
        assertEquals(1, count("select count(*) from policy.audit_records where action='PROJECT_IMPORT_SHELL' and event_tenant=?", tenant));
    }

    private HttpResponse<String> uploadShell(String actor, String workspace, String sourceId) throws Exception {
        String schema = "project-export-v1";
        var project = new ProjectExportProjectDto(sourceId, tenantB, "Archive", "", null, null, "ACTIVE");
        var render = new ProjectExportRenderDto(schema,
                Map.of("operations", List.of(Map.of("effectKey", "video.blur", "signed_url", "private-marker"))),
                Map.of("width", 1920, "storageUri", "private-marker"), null);
        var source = new ProjectExportResponse(schema, "export-probe", "metadata_only", Instant.now(), null,
                project, null, new ProjectExportTimelineDto(schema, List.of(), 0), render, null, null, null);
        byte[] archive = context.getBean(ProjectExportZipPackagingService.class).packageMetadataOnly(source);
        String boundary = "zip-" + UUID.randomUUID();
        var body = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString("--" + boundary
                        + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"export.zip\"\r\nContent-Type: application/zip\r\n\r\n"),
                HttpRequest.BodyPublishers.ofByteArray(archive),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/identity/tenants/"
                        + tenant + "/project-imports/archive" + (workspace == null ? "" : "?workspaceId=" + workspace)))
                .header("Authorization", "Bearer " + token(actor, tenant))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(body).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
