package com.example.platform.component.owners;

import com.example.platform.entitlement.api.EntitlementDecisionQuery;
import com.example.platform.entitlement.domain.AccessCheckRequest;
import com.example.platform.render.api.ExportOptionQuery;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.api.revision.TimelineMutationContext;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.artifact.app.ArtifactPinService;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.util.*;
import java.net.*;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real authentication, Identity authorization and Entitlement decisions; the surviving REST reads exercise their actual owners. */
class ExportPanelScopeHttpTest extends AuthenticatedOwnerReadsHttpTest {
    @org.springframework.beans.factory.annotation.Autowired
    ExportPanelScopeHttpTest(org.springframework.jdbc.core.JdbcTemplate db,
            com.example.platform.identity.app.AccountMembershipService accounts,
            com.example.platform.prompt.app.PromptTemplateService prompts,
            org.springframework.context.ApplicationContext context,
            com.example.platform.prompt.api.reads.PromptReadQuery reads) {
        super(db, accounts, prompts, context, reads);
    }
 @MockitoSpyBean EntitlementDecisionQuery decisions;
 @MockitoSpyBean ExportOptionQuery options;
 HttpResponse<String> http(Actor a,String method,String path,Object data,String workspace) throws Exception {
  var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json").header("X-User-Id","forged").header("X-Roles","ADMIN").header("X-Platform-Administrator","true");
  if(a!=null)req.header("Authorization","Bearer "+a.token());if(workspace!=null)req.header("X-Workspace-Id",workspace);
  return client.send(req.method(method,data==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(),HttpResponse.BodyHandlers.ofString());
 }
 String workspace(Actor a)throws Exception{var r=http(a,"POST","/api/product/workspace",Map.of("name","Correction regression"),null);assertEquals(200,r.statusCode(),r.body());return json.readTree(r.body()).get("workspaceId").asText();}
 List<AccessCheckRequest> requests(){return mockingDetails(decisions).getInvocations().stream().filter(i->i.getMethod().getName().equals("evaluate")).map(i->(AccessCheckRequest)i.getArgument(0)).toList();}
 Actor sameTenant(Actor a){String id=UUID.randomUUID().toString();db.update("insert into identity.\"user\"(id,tenant_id,username,email,role,status,created_at) values (?,?,?,?,'MEMBER','ACTIVE',now())",id,a.tenant(),id,id+"@test.invalid");var op=CanonicalActor.system("system:identity-provisioning",a.tenant());String account=accounts.provisionVerifiedAccount(op,"urn:media-platform:local-hmac",id);accounts.linkMembership(op,account,a.tenant(),id);String token=io.jsonwebtoken.Jwts.builder().subject(id).claim("tenantId",a.tenant()).claim("roles",List.of("ADMIN")).expiration(new Date(System.currentTimeMillis()+600000)).signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor("owner-scope-http-key-at-least-256-bits".getBytes(java.nio.charset.StandardCharsets.UTF_8))).compact();return new Actor(id,a.tenant(),token);}
 void grantRead(Actor a,String p){grant(a,p,"READ");}
 void grant(Actor a,String p,String action){
  String id="r-"+UUID.randomUUID();db.update("insert into identity.role(id,role_key,name,scope,created_at) values (?,?,?,'WORKSPACE',now())",id,id,id);
  db.update("insert into identity.permission(id,permission_key,name,created_at) values (?,?,?,now()) on conflict(permission_key) do nothing",id,action,action);
  String permission=db.queryForObject("select id from identity.permission where permission_key=?",String.class,action);
  db.update("insert into identity.role_permission(id,role_id,permission_id,created_at) values (?,?,?,now())",id,id,permission);
  db.update("insert into identity.user_role_assignment(id,tenant_id,project_id,user_id,role_id,created_at) values (?,?,?,?,?,now())",id,a.tenant(),p,a.id(),id);
 }

 String project(Actor a, String ws) {
  String id = "export-" + UUID.randomUUID();
  db.update("insert into identity.project(id,tenant_id,workspace_id,name,status,created_at) values (?,?,?,?,'ACTIVE',now())", id,a.tenant(),ws,"Export project");
  grantRead(a,id);
  return id;
 }
 void exactDecisionScope(Actor a, String ws) {
  assertFalse(requests().isEmpty(), "The real Entitlement decision must be invoked");
  for (var request : requests()) {
   assertEquals(a.tenant(), request.tenantId());
   assertEquals(a.id(), request.userId());
   assertEquals(a.id(), request.subjectId());
   assertEquals(ws, request.workspaceId());
  }
 }
 HttpResponse<String> preview(Actor actor,String ws)throws Exception {
  return http(actor,"POST","/api/workspaces/"+ws+"/entitlements/preview",
          Map.of("userId",actor.id(),"preset","free_720p_watermarked","outputFormat","mp4"),ws);
 }
 HttpResponse<String> renders(Actor actor,String project,String ws)throws Exception {
  return http(actor,"GET","/api/tenants/"+actor.tenant()+"/projects/"+project+"/render-jobs",null,ws);
 }
 Map<String,List<Map<String,Object>>> durableState() {
  var snapshot=new LinkedHashMap<String,List<Map<String,Object>>>();
  for(var table:List.of("render.render_job","identity.project","identity.workspace_member","infrastructure.outbox_events"))
   snapshot.put(table,db.queryForList("select * from "+table+" order by id"));
  return snapshot;
 }
 @Test void failedPinRollsBackRevisionThenFreshConnectionSeesSuccessfulRetry() throws Exception {
  var a=actor();
  String ws=workspace(a);
  var project=project(a,ws);
  grant(a,project,"WRITE");
  var owner=context.getBean(TimelineRevisionCommands.class);
  var pins=context.getBean(ArtifactPinService.class);
  var dsl=context.getBean(org.jooq.DSLContext.class);
  assertEquals(1,context.getBeansOfType(org.jooq.DSLContext.class).size());
  assertEquals(org.jooq.conf.RenderNameCase.AS_IS,dsl.configuration().settings().getRenderNameCase());
  var transaction=new org.springframework.transaction.support.TransactionTemplate(
          context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
  var actor=CanonicalActor.user(a.id(),a.tenant(),Set.of("MEMBER"),"verified-test");
  var mutation=new TimelineMutationContext(a.tenant(),project,actor);
  var document=new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
          List.of(new TimelineTrack("v1","Video",TrackType.VIDEO,List.of())),TimelineMetadata.empty());
  var attempted=new java.util.concurrent.atomic.AtomicBoolean();
  com.example.platform.shared.web.TenantContext.set(a.tenant());
  try {
   var failure=assertThrows(RuntimeException.class,()->transaction.executeWithoutResult(tx->{
    var revision=owner.saveRevision(mutation,null,document);
    assertEquals(1,db.queryForObject("select count(*) from timeline.timeline_revision where id=?",Integer.class,revision.revisionId()));
    attempted.set(true);
    pins.registerRevisionPinsTx(dsl,project,revision.revisionId(),a.tenant(),List.of(
        new ArtifactPinService.ArtifactPin(new ArtifactId("absent-"+UUID.randomUUID()),ContentDigest.sha256("a".repeat(64)))));
   }));
   if(!attempted.get())throw failure;
   Throwable root=failure;
   while(root.getCause()!=null)root=root.getCause();
   assertEquals("23503",assertInstanceOf(java.sql.SQLException.class,root).getSQLState());
   try(var connection=PROVIDER.openConnection()){
    for(String table:List.of("timeline.timeline_revision","timeline.timeline_revision_ref",
            "timeline.timeline_snapshot","artifacts.artifact_pin")){
     try(var query=connection.prepareStatement("select count(*) from "+table+" where tenant_id=? and project_id=?")){
      query.setString(1,a.tenant());query.setString(2,project);
      try(var rows=query.executeQuery()){assertTrue(rows.next());assertEquals(0,rows.getInt(1),table);}
     }
    }
   }
   // Use an isolated persisted source fixture. A successful retry must commit both owners.
   String source="retry-"+UUID.randomUUID();
   var digest=ContentDigest.sha256("b".repeat(64));
   db.update("insert into artifacts.artifact(id,tenant_id,project_id,workspace_id,content_digest,byte_length,"
           +"media_type,artifact_kind,state,created_at) values (?,?,?,?,?,1,'VIDEO','SOURCE_MEDIA','AVAILABLE',now())",
           source,a.tenant(),project,ws,digest.canonicalValue());
   var saved=transaction.execute(tx->{
    var revision=owner.saveRevision(mutation,null,document);
    pins.registerRevisionPinsTx(dsl,project,revision.revisionId(),a.tenant(),List.of(
            new ArtifactPinService.ArtifactPin(new ArtifactId(source),digest)));
    return revision;
   });
   try(var connection=PROVIDER.openConnection();var q=connection.prepareStatement(
           "select artifact_id,content_digest from artifacts.artifact_pin where tenant_id=? and project_id=? and revision_id=?")){
    q.setString(1,a.tenant());q.setString(2,project);q.setString(3,saved.revisionId());
    try(var rows=q.executeQuery()){
     assertTrue(rows.next());assertEquals(source,rows.getString(1));assertEquals(digest.canonicalValue(),rows.getString(2));
     assertFalse(rows.next());
    }
   }
   try(var connection=PROVIDER.openConnection();var q=connection.prepareStatement(
       "select count(*) from timeline.timeline_revision_ref where tenant_id=? and project_id=? and head_revision_id=?")){
    q.setString(1,a.tenant());q.setString(2,project);q.setString(3,saved.revisionId());
    try(var rows=q.executeQuery()){assertTrue(rows.next());assertEquals(1,rows.getInt(1));}
   }
  } finally {com.example.platform.shared.web.TenantContext.clear();}
 }

 @Test void retiredMarketWorkspaceCannotActOnAnAuthorizedProjectSource() throws Exception {
  var owner = actor();
  String ws = workspace(owner), project = project(owner,ws);
  String catalog = "/api/tenants/"+owner.tenant()+"/projects/"+project+"/source-media";
  var initial = http(owner,"GET",catalog,null,ws);
  assertEquals(200, initial.statusCode());
  assertEquals("[]", initial.body());
  String source = "source-"+UUID.randomUUID();
  db.update("insert into artifacts.artifact(id,tenant_id,project_id,workspace_id,content_digest,byte_length,"
          +"media_type,artifact_kind,state,created_at) values (?,?,?,?,?,1,'VIDEO','SOURCE_MEDIA','AVAILABLE',now())",
          source,owner.tenant(),project,ws,ContentDigest.sha256("c".repeat(64)).canonicalValue());
  var mappings = context.getBeansOfType(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
  var patterns = mappings.values().stream().flatMap(m -> m.getHandlerMethods().keySet().stream())
          .flatMap(m -> m.getPatternValues().stream()).toList();
  assertTrue(patterns.contains("/api/tenants/{tenantId}/projects/{projectId}/source-media"));
  assertFalse(patterns.stream().anyMatch(path -> path.contains("/marketplace")));
  String counts = """
          select (select count(*) from marketplace.marketplace_command) commands,
                 (select count(*) from marketplace.marketplace_listing) listings,
                 (select count(*) from infrastructure.outbox_events) events,
                 (select count(*) from artifacts.artifact) artifacts
          """;
  var before = db.queryForMap(counts);
  var rejected = http(owner,"GET","/api/assets/"+source+"/workspace/marketplace",null,ws);
  assertTrue(Set.of(403,404,405).contains(rejected.statusCode()),"old marketplace status "+rejected.statusCode());
  assertEquals(before,db.queryForMap(counts));
  assertEquals(200,renders(owner,project,ws).statusCode());
 }

 @Test void validatedWorkspaceReachesTheDecisionOwnerAndFreeDefaultsAreReadOnly() throws Exception {
  var a=actor();String ws=workspace(a),p=project(a,ws);
  var expected=durableState();
  assertEquals(200,renders(a,p,ws).statusCode());
  clearInvocations(decisions);
  var response=preview(a,ws);
  assertEquals(200,response.statusCode(),response.body());
  exactDecisionScope(a,ws);
  var policy=options.options("FREE");
  assertEquals(1,policy.size());
  assertEquals("free_720p_watermarked",policy.getFirst().name());
  assertTrue(policy.getFirst().allowed());
  assertNull(policy.getFirst().provider());
  assertEquals(expected,durableState());
 }
 @Test void projectExportChecksAccessBeforeModeAndNeverExposesPrivateLinks() throws Exception {
  var owner = actor();
  var peer = sameTenant(owner);
  var foreign = actor();
  String ws = workspace(owner), id = project(owner, ws);
  String path = "/api/identity/tenants/" + owner.tenant() + "/projects/" + id + "/exports";
  var metadata = Map.of("mode", "metadata_only");
  var linked = Map.of("mode", "linked_assets", "signedUrlTtlSeconds", 3600);
  var before = durableState();
  for (String target : List.of(path, path + "/archive")) {
   for (Actor rejected : List.of(peer, foreign)) {
    for (var body : List.of(metadata, linked)) {
     var denied = http(rejected, "POST", target, body, null);
     assertTrue(Set.of(403, 404).contains(denied.statusCode()), "project read denied " + denied.statusCode());
     assertFalse(denied.body().contains("Export project"));
     assertFalse(denied.body().contains("supportedModes"));
    }
   }
   var deniedMode = http(owner, "POST", target, linked, ws);
   assertEquals(501, deniedMode.statusCode(), deniedMode.body());
   var error = json.readTree(deniedMode.body());
   assertEquals("not_implemented", error.required("error").asText());
   assertEquals(json.readTree("[\"metadata_only\"]"), error.required("supportedModes"));
   assertFalse(error.has("exportId"));
   assertFalse(error.has("assets"));
   assertTrue(deniedMode.headers().firstValue("Content-Disposition").isEmpty());
  }
  assertEquals(before, durableState());
  var allowed = http(owner, "POST", path, null, ws);
  assertEquals(200, allowed.statusCode(), allowed.body());
  var result = json.readTree(allowed.body());
  assertEquals(id, result.required("project").required("projectId").asText());
  assertEquals("metadata_only", result.required("exportMode").asText());
  assertTrue(result.required("assets").required("assets").isEmpty());
  assertFalse(result.required("manifest").required("security").required("containsSignedUrls").asBoolean(true));
  var archive = http(owner, "POST", path + "/archive", metadata, ws);
  assertEquals(200, archive.statusCode());
  assertTrue(archive.headers().firstValue("Content-Type").orElseThrow().startsWith("application/zip"));
  assertTrue(archive.body().startsWith("PK"));
 }

 @Test void workspaceAndProjectDenialsAreIsolatedAcrossRequests() throws Exception {
  var owner=actor();var peer=sameTenant(owner);var foreign=actor();
  String ws=workspace(owner),p=project(owner,ws);
  String peerWs=workspace(peer),peerProject=project(peer,peerWs);
  var expected=durableState();
  for(var rejected:List.of(peer,foreign)){
   clearInvocations(decisions);
   assertTrue(Set.of(403,404).contains(preview(rejected,ws).statusCode()));
   assertTrue(Set.of(403,404).contains(renders(rejected,p,null).statusCode()));
   assertTrue(requests().isEmpty());
  }
  assertEquals(200,renders(peer,peerProject,peerWs).statusCode());
  for(var a:List.of(peer,owner)){
   String workspace=a==peer?peerWs:ws;
   clearInvocations(decisions);
   assertEquals(200,preview(a,workspace).statusCode());
   exactDecisionScope(a,workspace);
  }
  assertEquals(expected,durableState());
 }
 @Test void failedOptionReadCannotFabricateAPreset() {
  var expected=durableState();
  doThrow(new IllegalStateException("unavailable")).when(options).options("FREE");
  try { assertThrows(IllegalStateException.class,()->options.options("FREE")); }
  finally { doCallRealMethod().when(options).options("FREE"); }
  assertEquals("free_720p_watermarked", options.options("FREE").getFirst().name());
  assertEquals(expected,durableState());
 }
 @Test void failedRenderReadCannotReturnAnEmptySuccess() throws Exception {
  var a=actor();String ws=workspace(a),p=project(a,ws);var expected=durableState();
  assertEquals(200,renders(a,p,ws).statusCode());
  db.execute("alter table render.render_job rename to ep22_correction_hidden_render_job");
  try {
   clearInvocations(decisions);
   assertTrue(renders(a,p,ws).statusCode()>=500);
   assertTrue(requests().isEmpty());
  } finally { db.execute("alter table render.ep22_correction_hidden_render_job rename to render_job"); }
  assertEquals(200,renders(a,p,ws).statusCode());
  assertEquals(expected,durableState());
 }

 @Test void nestedOwnerFailureRollsBackToSavepointAndOuterCommitIsVisible() throws Exception {
  var dsl=context.getBean(org.jooq.DSLContext.class);
  var transaction=new org.springframework.transaction.support.TransactionTemplate(
          context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
  String id="savepoint-"+UUID.randomUUID();
  transaction.executeWithoutResult(tx->{
   dsl.execute("insert into identity.tenant(id,name,status,created_at) values (?,?,'ACTIVE',now())",id,"before");
   var failure=assertThrows(IllegalStateException.class,()->dsl.transaction(inner->{
    assertEquals(1,org.jooq.impl.DSL.using(inner).execute("update identity.tenant set name=? where id=?","inner",id));
    throw new IllegalStateException("inner interrupted");
   }));
   assertEquals("inner interrupted",failure.getMessage());
   assertEquals("before",dsl.fetchValue("select name from identity.tenant where id=?",id));
   assertEquals(1,dsl.execute("update identity.tenant set name=? where id=?","after",id));
  });
  try(var connection=PROVIDER.openConnection();var q=connection.prepareStatement("select name from identity.tenant where id=?")){
   q.setString(1,id);
   try(var rows=q.executeQuery()){
    assertTrue(rows.next());assertEquals("after",rows.getString(1));assertFalse(rows.next());
   }
  }
 }
}
