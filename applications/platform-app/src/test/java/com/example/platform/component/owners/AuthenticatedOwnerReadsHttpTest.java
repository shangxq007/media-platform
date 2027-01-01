package com.example.platform.component.owners;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.identity.app.AccountMembershipService;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.prompt.domain.*;
import java.util.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
 "spring.autoconfigure.exclude=io.temporal.spring.boot.autoconfigure.RootNamespaceAutoConfiguration,io.temporal.spring.boot.autoconfigure.NonRootNamespaceAutoConfiguration",
 "app.security.enabled=true","app.security.oauth2.enabled=false","app.identity.api-key-auth-enabled=false",
 "app.outbox.dispatcher-enabled=false","storage.s3.enabled=false","app.security.jwt.secret-key=owner-scope-http-key-at-least-256-bits"})
@ActiveProfiles({"test","preview"})
class AuthenticatedOwnerReadsHttpTest extends PostgresTestContainerSupport {
    @Autowired
    AuthenticatedOwnerReadsHttpTest(
            JdbcTemplate db,
            AccountMembershipService accounts,
            PromptTemplateService prompts,
            org.springframework.context.ApplicationContext context,
            com.example.platform.prompt.api.reads.PromptReadQuery reads) {
        this.db = db;
        this.accounts = accounts;
        this.prompts = prompts;
        this.context = context;
        this.reads = reads;
    }

 @LocalServerPort int port; protected final JdbcTemplate db; protected final AccountMembershipService accounts;
 private final PromptTemplateService prompts;
 protected final org.springframework.context.ApplicationContext context;
 private final com.example.platform.prompt.api.reads.PromptReadQuery reads;
 final HttpClient client=HttpClient.newHttpClient();final com.fasterxml.jackson.databind.ObjectMapper json=new com.fasterxml.jackson.databind.ObjectMapper();
 record Actor(String id,String tenant,String token){}
 Actor actor(){
  String tenant="t-"+UUID.randomUUID();
  db.update("insert into identity.tenant(id,name,status,created_at) values (?,?,'ACTIVE',now())",tenant,tenant);
  return member(tenant);
 }
 Actor member(String tenant){
  String id=UUID.randomUUID().toString();
  db.update("insert into identity.\"user\"(id,tenant_id,username,email,role,status,created_at) values (?,?,?,?,'MEMBER','ACTIVE',now())",id,tenant,id,id+"@test.invalid");
  var op=CanonicalActor.system("system:identity-provisioning",tenant);String account=accounts.provisionVerifiedAccount(op,"urn:media-platform:local-hmac",id);accounts.linkMembership(op,account,tenant,id);
  String token=io.jsonwebtoken.Jwts.builder().subject(id).claim("tenantId",tenant).claim("roles",List.of("ADMIN")).expiration(new Date(System.currentTimeMillis()+600000)).signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor("owner-scope-http-key-at-least-256-bits".getBytes(StandardCharsets.UTF_8))).compact();return new Actor(id,tenant,token);
 }

 HttpResponse<String> read(Actor actor, String path, boolean post) throws Exception {
  var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
          .header("Content-Type","application/json").header("X-User-Id","forged").header("X-Roles","ADMIN");
  if(actor!=null)req.header("Authorization","Bearer "+actor.token());
  if(post)req.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
          path.endsWith("/progress") ? Map.of("progress",100,"status","COMPLETED") : Map.of("query","{ __typename }"))));
  return client.send(req.build(),HttpResponse.BodyHandlers.ofString());
 }
 @Test void authenticatedSessionRejectsForgedRoleAndAnonymousAccess() throws Exception {
  var a=actor();
  var response=read(a,"/api/identity/session",false);
  assertEquals(200,response.statusCode());
  var body=json.readTree(response.body());
  assertEquals(a.id(),body.path("actorId").asText());
  assertEquals(a.tenant(),body.path("tenantId").asText());
  assertFalse(body.path("roles").toString().contains("ADMIN"));
  assertEquals(401,read(null,"/api/identity/session",false).statusCode());
 }
 @Test void retiredTransportHasNoLibraryOrHandlerEvenForAuthenticatedRequests() throws Exception {
  assertThrows(ClassNotFoundException.class,()->Class.forName("graphql.GraphQL"));
  assertThrows(ClassNotFoundException.class,()->Class.forName("org.springframework.graphql.ExecutionGraphQlService"));
  var routes=context.getBeansOfType(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
  assertFalse(routes.isEmpty());
  var patterns=routes.values().stream().flatMap(m->m.getHandlerMethods().keySet().stream())
          .flatMap(m->m.getPatternValues().stream()).toList();
  assertTrue(patterns.contains("/api/identity/session"));
  assertFalse(patterns.stream().anyMatch(x->x.contains("graphql")||x.contains("graphiql")||x.contains("/federation/")||x.contains("/render/client-exports")));
  for(String type:List.of("com.example.platform.render.api.ClientExportController",
          "com.example.platform.render.app.clientexport.ClientExportService")){
   assertThrows(ClassNotFoundException.class,()->Class.forName(type));
  }
  assertFalse(patterns.stream().anyMatch(x->x.startsWith("/api/cloud-resources")
          ||x.startsWith("/api/internal/scheduler/")||x.equals("/api/scheduler/overview")));
  assertFalse(patterns.stream().anyMatch(x -> x.equals("/api/storage") || x.startsWith("/api/storage/")));
  assertTrue(patterns.contains("/api/tenants/{tenantId}/projects/{projectId}/artifacts/{artifactId}/content"));
  for(String retired:List.of("com.example.platform.storage.api.StorageController",
          "com.example.platform.web.assets.StorageRuntimeController",
          "com.example.platform.scheduler.app.ScheduleRegistryService",
          "com.example.platform.cloudresource.CloudResourceConfiguration")){
   assertThrows(ClassNotFoundException.class,()->Class.forName(retired));
  }
  var member = actor();
  assertEquals(200, read(member,"/api/identity/session",false).statusCode());
  for(var user:new Actor[]{null,member}){
   var before = workCounts();
   for (String path : List.of("/api/storage/providers", "/api/storage/private-ref")) {
    var response = read(user, path, false);
    assertTrue(Set.of(401,403,404,405).contains(response.statusCode()), path + " " + response.statusCode());
    assertFalse(response.body().contains("providerType"));
    assertFalse(response.body().contains("storageReferenceId"));
    assertTrue(response.headers().firstValue("content-disposition").isEmpty());
   }
   var trigger=read(user,"/api/internal/scheduler/run/test",true);
   assertTrue(Set.of(401,403,404,405).contains(trigger.statusCode()));
   assertFalse(trigger.body().contains("TRIGGERED"));
   assertEquals(before, workCounts(), "retired scheduler trigger changed durable work");
   var scheduler = read(user,"/api/scheduler/overview",false);
   assertTrue(Set.of(401,403,404,405).contains(scheduler.statusCode()));
   record Route(String suffix, boolean post) {}
   for(var action:List.of(new Route("",false), new Route("",true), new Route("/missing",false),
           new Route("/missing/download",false), new Route("/missing/cancel",true),
           new Route("/missing/fail",true), new Route("/missing/progress",true), new Route("/missing/upload",true))){
    var retired=read(user,"/api/render/client-exports"+action.suffix(),action.post());
    assertTrue(Set.of(401,403,404,405).contains(retired.statusCode()),action+" "+retired.statusCode());
    assertFalse(retired.body().contains("COMPLETED"));
    assertTrue(retired.headers().firstValue("content-disposition").isEmpty());
    assertEquals(before, workCounts(), action.toString());
   }
   for(String path:List.of("/graphql","/graphiql","/api/federation/query/overview")){
    var response=read(user,path,path.equals("/graphql"));
    assertTrue(Set.of(401,403,404,405).contains(response.statusCode()),path+" "+response.statusCode());
    assertFalse(response.body().contains("__typename"));
   }
  }
 }
 private Map<String,Object> workCounts() {
  return db.queryForMap("""
          select (select count(*) from workflow.schedules) schedules,
                 (select count(*) from execution.platform_job) jobs,
                 (select count(*) from execution.platform_task) tasks,
                 (select count(*) from render.render_job) renders,
                 (select count(*) from render.client_export_session) exports,
                 (select count(*) from infrastructure.outbox_events) events
          """);
 }
 @Test void sameTemplateAcrossTenantsFiltersExecutionIdentityAndRecoversAfterMissing() throws Exception {
  var a=actor();var b=actor();
  String id=prompts.createTemplate("Shared catalog "+UUID.randomUUID(),"description","general",List.of(),a.id(),"1.0.0").templateId();
  prompts.createVersion(id, "shared", null, "initial", a.id(), prompts.snapshot(id).revision());
  var ids = new HashMap<String,String>();
  for (var user : List.of(a,b)) {
   var owner = CanonicalActor.user(user.id(), user.tenant(), Set.of("MEMBER"), "verified-test");
   var run = prompts.startExecution(owner, id, null, "test", "test", Map.of(), null, null);
   prompts.completeExecution(owner, run.executionId(), "complete");
   ids.put(user.id(), run.executionId());
  }
  assertNotEquals(ids.get(a.id()),ids.get(b.id()));
  for(var user:List.of(a,b)){
   var principal=CanonicalActor.user(user.id(),user.tenant(),Set.of("MEMBER"),"verified-test");
   com.example.platform.shared.web.TenantContext.set(user.tenant());
   try {
    assertEquals(List.of(ids.get(user.id())),reads.executions(principal,id).stream()
           .map(x->x.executionId()).toList());
    assertThrows(RuntimeException.class,()->reads.template(principal,"missing"));
    assertEquals(id,reads.template(principal,id).templateId());
   } finally { com.example.platform.shared.web.TenantContext.clear(); }
   assertNull(com.example.platform.shared.web.TenantContext.get());
  }
 }
 private HttpResponse<String> promptPost(Actor actor, String path, Map<String,?> body) throws Exception {
  var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
          .header("Authorization", "Bearer " + actor.token())
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
  return client.send(request, HttpResponse.BodyHandlers.ofString());
 }

 @Test void executionRoutesUseCurrentMembershipForEveryReadAndOutcome() throws Exception {
  var a = actor();
  var id = prompts.createTemplate("Execution " + UUID.randomUUID(), "description", "general",
          List.of(), a.id(), "1.0.0").templateId();
  prompts.createVersion(id, "body", null, "initial", a.id(), prompts.snapshot(id).revision());
  String path = "/api/prompts/executions";
  var other = actor();
  var peer = member(a.tenant());
  assertEquals(403, promptPost(a, path, Map.of("templateId",id,"tenantId",other.tenant())).statusCode());
  assertEquals(403, promptPost(a, path, Map.of("templateId",id,"userId",peer.id())).statusCode());
  var posted = promptPost(a, path, Map.of("templateId",id,"modelName","local"));
  assertEquals(200, posted.statusCode());
  var run = json.readTree(posted.body());
  assertEquals(a.id(), run.path("userId").asText());
  assertEquals(a.tenant(), run.path("tenantId").asText());
  var detail = path + "/" + run.path("executionId").asText();
  assertEquals(401, read(null, detail, false).statusCode());
  for (var list : List.of(path, path + "?templateId=" + id)) {
   var response = read(a, list, false);
   assertEquals(200, response.statusCode());
   assertEquals(1, json.readTree(response.body()).size());
   for (var stranger : List.of(peer, other)) {
    var hidden = read(stranger, list, false);
    assertEquals(200, hidden.statusCode());
    assertEquals("[]", json.readTree(hidden.body()).toString());
   }
  }
  var review = Map.of("acceptanceCriteriaMet", true, "documentationUpdated", true, "manifestUpdated", true,
          "testsPass", true, "hasHighRiskChanges", false, "hasHumanReviewItems", false,
          "hasScopeCreep", false, "hasFalseClaims", false);
  for (var stranger : List.of(peer, other)) {
   assertEquals(404, read(stranger, detail, false).statusCode());
   for (var action : List.of("complete", "fail", "evaluate", "mark-reviewed")) {
    assertEquals(404, promptPost(stranger, detail + "/" + action,
            action.equals("evaluate") ? review : Map.of()).statusCode(), action);
   }
  }
  assertEquals(400, promptPost(a, detail + "/evaluate", Map.of()).statusCode());
  var misattributed = new HashMap<String,Object>(review);
  misattributed.put("evaluatorUserId",peer.id());
  assertEquals(403, promptPost(a, detail + "/evaluate", misattributed).statusCode());
  assertEquals(403, promptPost(a, detail + "/mark-reviewed", Map.of("reviewerUserId",peer.id())).statusCode());
  assertEquals(403, promptPost(a, detail + "/mark-reviewed", Map.of()).statusCode());
  var evaluation = promptPost(a, detail + "/evaluate", review);
  assertEquals(200, evaluation.statusCode());
  assertEquals(a.id(), json.readTree(evaluation.body()).path("evaluatorUserId").asText());
  assertEquals(200, promptPost(a, detail + "/complete", Map.of("outputSummary","done")).statusCode());
  assertEquals(409, promptPost(a, detail + "/fail", Map.of("errorCode","late")).statusCode());
  var loaded = json.readTree(read(a, detail, false).body());
  assertEquals("SUCCEEDED", loaded.path("status").asText());
  assertEquals("done", loaded.path("outputSummary").asText());
 }

 @Test void sourceBoundaryHasNoPrivateOwnerImports() throws Exception {
  var root=java.nio.file.Path.of("").toAbsolutePath();while(!java.nio.file.Files.exists(root.resolve("AGENTS.md")))root=root.getParent();
  String health=java.nio.file.Files.readString(root.resolve("applications/platform-app/src/main/java/com/example/platform/health/HealthController.java"));
  for(String table:List.of("outbox_events","client_export_session","render_job"))assertFalse(health.contains(table),"Displaced health table access: "+table);
  assertFalse(java.nio.file.Files.exists(root.resolve("federation-query-module/src/main/java/com/example/platform/federation/graphql/GraphQLModuleConfiguration.java")));
 }
}
