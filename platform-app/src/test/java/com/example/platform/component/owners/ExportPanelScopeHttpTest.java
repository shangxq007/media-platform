package com.example.platform.component.owners;

import com.example.platform.entitlement.api.EntitlementDecisionQuery;
import com.example.platform.entitlement.domain.AccessCheckRequest;
import com.example.platform.render.api.ExportOptionQuery;
import com.example.platform.shared.authorization.CanonicalActor;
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
            com.example.platform.prompt.app.PromptTemplateService prompts) {
        super(db, accounts, prompts);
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
 void grantRead(Actor a,String p){
  String id="r-"+UUID.randomUUID();db.update("insert into identity.role(id,role_key,name,scope,created_at) values (?,?,?,'WORKSPACE',now())",id,id,id);
  db.update("insert into identity.permission(id,permission_key,name,created_at) values (?,'READ','Read',now()) on conflict(permission_key) do nothing",id);
  String permission=db.queryForObject("select id from identity.permission where permission_key='READ'",String.class);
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
}
