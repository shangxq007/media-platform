package com.example.platform.web.render;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.shared.authorization.*;
import com.example.platform.identity.api.authorization.*;
import com.example.platform.timeline.api.review.*;
import com.example.platform.timeline.app.review.*;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.canonical.*;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.outbox.app.*;
import com.example.platform.web.render.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.jooq.*;
import org.jooq.impl.DSL;
import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static com.example.platform.timeline.api.review.ReviewRecords.FrameCommentStatus.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class TimelineReviewOwnerIntegrationTest extends PostgresTestContainerSupport {
 static DataSource ds;static AnnotationConfigApplicationContext context;
 static JdbcTemplate jdbc;static OutboxEventService outbox;static boolean denied;
 static final ThreadLocal<String> actor=ThreadLocal.withInitial(()->"server-actor");
 @EnableTransactionManagement(proxyTargetClass=true) static class Transactions {}
 @BeforeAll static void setup(){
  var provider=TestDatabaseConnectionProvider.fromControlledLaunch();
  if(!provider.isIsolatedLocalResource() || !"pgsuite".equals(provider.runId())){
   throw new IllegalStateException("Review fixtures require a class-owned PG18 database");
  }
  ds=createDataSource();
  jdbc=new JdbcTemplate(ds);
  assertEquals(Boolean.TRUE,jdbc.queryForObject("""
      select exists (select 1 from public.flyway_schema_history
                   where version='1' and checksum=-1975529748 and success)
          and exists (select 1 from public.flyway_schema_history
                   where version='2' and script='V2__domain_schemas.sql' and success)
          and not exists (select 1 from public.flyway_schema_history where not success)
          and to_regclass('timeline.timeline_revision') is not null
      """,Boolean.class));
  context=new AnnotationConfigApplicationContext();context.register(Transactions.class);
  context.registerBean(JdbcTemplate.class,()->jdbc);
  context.registerBean("transactionManager",DataSourceTransactionManager.class,()->new DataSourceTransactionManager(ds));
  context.registerBean(DSLContext.class,()->DSL.using(new TransactionAwareDataSourceProxy(ds),SQLDialect.POSTGRES,new org.jooq.conf.Settings()));
  context.registerBean(CanonicalActorResolver.class,()->()->Optional.of(CanonicalActor.user(actor.get(),"tenant",Set.of("EDITOR"),"fixture")));
  context.registerBean(AuthorizationDecisionPort.class,()->request->{
   if(denied)throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"denied by owner");
   assertEquals("tenant",request.resource().tenantId());return AuthorizationDecision.allow("fixture");});
  ReviewTimelineFixture.install(context);
  context.registerBean(PostgresNotificationService.class);
  context.registerBean(OutboxEventService.class,()->{outbox=spy(new OutboxEventService(context.getBean(DSLContext.class),3,context.getBean(PostgresNotificationService.class),context.getBean(OutboxEventRouter.class)));return outbox;});
  context.registerBean(TimelineProjectAuthorizationService.class);context.registerBean(TimelineReviewController.class);context.registerBean(ReviewWorkspaceController.class);
  context.registerBean(com.example.platform.audit.app.AuditService.class,()->new com.example.platform.audit.app.AuditService(context.getBean(DSLContext.class),null));
  context.registerBean(com.example.platform.audit.app.AuditEventHandler.class);
  com.example.platform.notification.ReviewNotificationFixture.install(context);
  context.registerBean(OutboxEventDispatcher.class,()->new OutboxEventDispatcher(context.getBean(OutboxEventService.class),context,context.getBean(OutboxEventRouter.class),3,new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
  context.refresh();
  jdbc.update("insert into identity.tenant(id,name,created_at) values ('tenant','test',now())");
  for(String project:List.of("project","other")){
   jdbc.update("insert into identity.project(id,tenant_id,name,created_at) values (?,'tenant','test',now())",project);
   seedRevision(project,project,1,"frame-clip",8);
  }
 }
 private static void seedRevision(String project,String key,int number,String clipId,long seconds){
  var end=MediaTime.ofTicks(seconds,1);
  var clip=new TimelineClip(clipId,"stream","artifact","a".repeat(64),MediaTime.ZERO,end,
      MediaTime.ZERO,end,"MEDIA_STREAM");
  var doc=new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
      List.of(new TimelineTrack("video","Video",TrackType.VIDEO,List.of(clip))),TimelineMetadata.empty());
  jdbc.update("insert into timeline.timeline_snapshot(id,project_id,tenant_id,payload_json,schema_version) values (?,?,'tenant',?,?)",
      key+"-snapshot",project,TimelineDocumentJsonSerializer.serialize(doc),doc.getSchemaVersion());
  jdbc.update("insert into timeline.timeline_revision(id,project_id,tenant_id,revision_number,snapshot_id,content_hash,schema_version,source,created_at)"
      +" values (?,?,'tenant',?,?,?,?,'TEST',now())",key+"-revision",project,number,key+"-snapshot",
      new TimelineContentDigester().digest(doc),doc.getSchemaVersion());
 }
 @AfterAll static void close(){
  try{if(context!=null)context.close();}finally{if(ds!=null)closeDataSource(ds);}
 }
 @BeforeEach void before(){actor.remove();TenantContext.set("tenant");denied=false;reset(outbox);}
 @AfterEach void after(){TenantContext.clear();actor.remove();}
 long count(String table){return jdbc.queryForObject("select count(*) from "+table,Long.class);}
 String create(){return context.getBean(TimelineReviewController.class).createReview("project",new TimelineReviewController.CreateReviewRequest("project-revision","review","description")).getBody().reviewId();}
 @Test void externalEntryUsesAuthenticatedOwnerAndDurableDispatch(){
  String id=create();assertEquals("server-actor",jdbc.queryForObject("select author_user_id from timeline.timeline_review where id=?",String.class,id));
  String event=jdbc.queryForObject("select id from infrastructure.outbox_events where aggregate_id=?",String.class,id);
  assertTrue(context.getBean(OutboxEventDispatcher.class).processOnce(event));assertFalse(context.getBean(OutboxEventDispatcher.class).processOnce(event));
  assertEquals(0L,jdbc.queryForObject("select count(*) from policy.audit_records where resource_id=?",Long.class,id));
  context.getBean(TimelineReviews.class).approve(id,"server-actor");
  String approved=jdbc.queryForObject("select id from infrastructure.outbox_events where aggregate_id=? and event_type='timeline.review.approved'",String.class,id);
  assertTrue(context.getBean(OutboxEventDispatcher.class).processOnce(approved));
  var row=jdbc.queryForMap("select * from infrastructure.outbox_events where id=?",approved);
  var decoded=context.getBean(OutboxEventRouter.class).decode((String)row.get("event_type"),((Number)row.get("event_version")).intValue(),(String)row.get("aggregate_type"),(String)row.get("aggregate_id"),(String)row.get("payload"));
  context.publishEvent(decoded.payload());context.publishEvent(decoded.payload());
  assertEquals(1L,jdbc.queryForObject("select count(*) from notification.notification_event where subject_id=?",Long.class,id));
  assertEquals(1L,jdbc.queryForObject("select count(*) from policy.audit_records where resource_id=?",Long.class,id));
 }
 @Test void deniedWrongRevisionAndForgedAuthorCannotWrite(){
  long before=count("timeline.timeline_review");denied=true;assertThrows(RuntimeException.class,this::create);denied=false;
  var reviews=context.getBean(TimelineReviews.class);
  assertThrows(IllegalArgumentException.class,()->reviews.createReview("project","other-revision","server-actor","x","x"));
  assertThrows(IllegalArgumentException.class,()->reviews.createReview("project","project-revision","forged","x","x"));
  TenantContext.set("foreign");assertThrows(RuntimeException.class,this::create);assertEquals(before,count("timeline.timeline_review"));
 }
 @Test void appendFailureRollsBackReviewAndDecision(){
  long before=count("timeline.timeline_review");ReviewTimelineFixture.rejectAppend(outbox);assertThrows(IllegalStateException.class,this::create);assertEquals(before,count("timeline.timeline_review"));reset(outbox);
  String id=create();long decisions=count("timeline.review_decision");ReviewTimelineFixture.rejectAppend(outbox);
  assertThrows(IllegalStateException.class,()->context.getBean(TimelineReviews.class).approve(id,"server-actor"));assertEquals("OPEN",jdbc.queryForObject("select status from timeline.timeline_review where id=?",String.class,id));assertEquals(decisions,count("timeline.review_decision"));
 }
 @Test void scopeThreadsAndClosedTransitionsAreCheckedByOwner(){
  String id=create();var reviews=context.getBean(TimelineReviews.class);assertTrue(reviews.getReview("other","tenant",id).isEmpty());
  var comments=context.getBean(TimelineComments.class);long before=count("timeline.timeline_comment");
  assertThrows(IllegalArgumentException.class,()->comments.addComment(id,"other-revision",null,null,"server-actor","bad"));
  assertThrows(IllegalArgumentException.class,()->comments.addComment(id,"project-revision","foreign-thread",null,"server-actor","bad"));assertEquals(before,count("timeline.timeline_comment"));
  reviews.reject(id);assertThrows(ReviewConflictException.class,()->reviews.approve(id,"server-actor"));
 }
 @Test void httpContractPreservesDtoAuthorizationAndConflictStatus()throws Exception {
  var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(context.getBean(TimelineReviewController.class))
    .setControllerAdvice(new com.example.platform.web.GlobalExceptionHandler(Optional.empty())).build();
  String base="/api/render/projects/project/timeline/reviews";
  var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base).contentType("application/json")
    .content("{\"revisionId\":\"project-revision\",\"title\":\"HTTP review\",\"description\":\"test\"}"))
    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()).andReturn();
  String id=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("reviewId").asText();
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/"+id)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
  denied=true;mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base+"/"+id+"/approve")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());denied=false;
  context.getBean(TimelineReviews.class).reject(id);
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base+"/"+id+"/approve")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
 }

 @Test void frameCommentsStoreExactPositionDeduplicateAndLeaveTimelineAlone() {
  var comments=context.getBean(TimelineComments.class);
  var anchor=new ReviewFrameAnchor(ReviewFrameAnchor.Side.B,"alternate","73/24");
  var id=UUID.randomUUID();
  long reviews=count("timeline.timeline_review"), notes=count("timeline.timeline_comment"),
      revisions=count("timeline.timeline_revision"), commands=count("timeline.apply_command");
  var before=comments.listProjectComments("project");
  assertEquals(reviews,count("timeline.timeline_review"));
  assertThrows(IllegalArgumentException.class,()->new ReviewFrameAnchor(ReviewFrameAnchor.Side.A,"main","-1/1"));
  assertThrows(IllegalArgumentException.class,()->comments.addFrameComment("project",null,"project-revision","server-actor",
      "boundary",new ReviewFrameAnchor(ReviewFrameAnchor.Side.A,"main","8/1"),UUID.randomUUID()));
  assertThrows(IllegalArgumentException.class,()->comments.addFrameComment("other",null,"project-revision","server-actor",
      "cross project",anchor,UUID.randomUUID()));
  denied=true;
  assertThrows(org.springframework.web.server.ResponseStatusException.class,()->comments.addFrameComment(
      "project",null,"project-revision","server-actor","denied",anchor,UUID.randomUUID()));
  denied=false;
  assertEquals(reviews,count("timeline.timeline_review"));
  assertEquals(notes,count("timeline.timeline_comment"));

  var first=comments.addFrameComment("project",null,"project-revision","server-actor","frame review note",anchor,id);
  var replay=comments.addFrameComment("project",null,"project-revision","server-actor","frame review note",anchor,id);
  assertEquals(first,replay);
  assertEquals(anchor,first.frameAnchor());
  assertNull(first.entityRef());
  assertNull(first.threadId());
  assertThrows(ReviewConflictException.class,()->comments.addFrameComment("project",null,"project-revision","server-actor",
      "different",anchor,id));
  assertEquals(reviews+1,count("timeline.timeline_review"));
  assertEquals(notes+1,count("timeline.timeline_comment"));
  assertEquals(revisions,count("timeline.timeline_revision"));
  assertEquals(commands,count("timeline.apply_command"));
  assertEquals(before.size()+1,comments.listProjectComments("project").size());
  assertEquals(List.of(first),comments.listComments(first.reviewId()));
  assertEquals(1L,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?",Long.class,first.id()));
  assertFalse(comments.listProjectComments("other").contains(first));
 }

 @Test void frameCommentExtentOrdersLargeRationalsExactly() {
  String revision="long-review-revision";
  seedRevision("project","long-review",2,"long-review-clip",300);
  var comments=context.getBean(TimelineComments.class);
  String clock="3602879701896397/36028797018963968";
  String inside="5404319552844595199/18014398509481984"; // 300 − 1/2^54
  String outside="5404319552844595201/18014398509481984"; // 300 + 1/2^54
  long reviews=count("timeline.timeline_review"), notes=count("timeline.timeline_comment"),
      revisions=count("timeline.timeline_revision"), commands=count("timeline.apply_command");
  var anchor=new ReviewFrameAnchor(ReviewFrameAnchor.Side.A,"main",clock);
  var request=UUID.randomUUID();
  var saved=comments.addFrameComment("project",null,revision,"server-actor","clock",anchor,request);
  assertEquals(clock,saved.frameAnchor().position());
  assertEquals(saved,comments.addFrameComment("project",null,revision,"server-actor","clock",anchor,request));
  assertEquals(notes+1,count("timeline.timeline_comment"));
  for(String position:List.of("300/1","7201/24",outside)) {
   assertThrows(IllegalArgumentException.class,()->comments.addFrameComment("project",null,revision,"server-actor",
       "boundary",new ReviewFrameAnchor(ReviewFrameAnchor.Side.A,"main",position),UUID.randomUUID()));
  }
  assertEquals(notes+1,count("timeline.timeline_comment"));
  for(String position:List.of("7199/24",inside)) {
   var near=comments.addFrameComment("project",null,revision,"server-actor",
       "near end",new ReviewFrameAnchor(ReviewFrameAnchor.Side.A,"main",position),UUID.randomUUID());
   assertEquals(position,near.frameAnchor().position());
  }
  assertEquals(reviews+1,count("timeline.timeline_review"));
  assertEquals(notes+3,count("timeline.timeline_comment"));
  assertEquals(revisions,count("timeline.timeline_revision"));
  assertEquals(commands,count("timeline.apply_command"));
 }

 @Test void concurrentFirstFrameActionsUseOneThreadAndOneResolutionFact() throws Exception {
  var review=create();
  var first="legacy-"+UUID.randomUUID();
  var second="legacy-"+UUID.randomUUID();
  for(var id:List.of(first,second)) {
   jdbc.update("insert into timeline.timeline_comment(id,review_id,revision_id,entity_ref,author_user_id,content,created_at)"
       +" values (?,?,'project-revision','FRAME.v1|B|alternate|73/24','server-actor',?,now())",id,review,id);
  }
  var comments=context.getBean(TimelineComments.class);
  long threads=count("timeline.review_thread"), revisions=count("timeline.timeline_revision"),
      commands=count("timeline.apply_command"), notes=count("timeline.timeline_comment");
  assertTrue(comments.listComments(review).stream().allMatch(row->row.frameStatus()==OPEN && row.threadId()==null));
  assertEquals(threads,count("timeline.review_thread"));
  assertEquals(Optional.empty(),comments.transitionFrameComment("other",first,RESOLVED,"0"));
  denied=true;
  assertThrows(org.springframework.web.server.ResponseStatusException.class,
      ()->comments.transitionFrameComment("project",first,RESOLVED,"0"));
  denied=false;
  assertEquals(threads,count("timeline.review_thread"));

  var ready=new CountDownLatch(2);
  var go=new CountDownLatch(1);
  Callable<ReviewRecords.FrameCommentTransition> action=()->{
   TenantContext.set("tenant");
   try {
    ready.countDown();
    if(!go.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Action gate did not open");
    return comments.transitionFrameComment("project",first,RESOLVED,"0").orElseThrow();
   } finally {TenantContext.clear();actor.remove();}
  };
  ReviewRecords.CommentRow resolved;
  try(var pool=Executors.newFixedThreadPool(2)) {
   var one=pool.submit(action);
   var two=pool.submit(action);
   assertTrue(ready.await(10,TimeUnit.SECONDS));
   go.countDown();
   var oneResult=one.get(20,TimeUnit.SECONDS);
   var twoResult=two.get(20,TimeUnit.SECONDS);
   assertNotEquals(oneResult.stale(),twoResult.stale());
   resolved=oneResult.current();
   assertEquals(resolved,twoResult.current());
  }
  assertEquals(RESOLVED,resolved.frameStatus());
  assertEquals("73/24",resolved.frameAnchor().position());
  assertEquals("project-revision",resolved.revisionId());
  assertNotNull(resolved.threadId());
  assertEquals(new ReviewRecords.FrameCommentTransition(resolved,true),
      comments.transitionFrameComment("project",first,RESOLVED,"0").orElseThrow());
  var independent=comments.listComments(review).stream().filter(row->row.id().equals(second)).findFirst().orElseThrow();
  assertEquals(OPEN,independent.frameStatus());
  assertNull(independent.threadId());

  var reopened=comments.transitionFrameComment("project",first,OPEN,"1").orElseThrow().current();
  assertEquals(OPEN,reopened.frameStatus());
  assertEquals(resolved.threadId(),reopened.threadId());
  assertEquals(new ReviewRecords.FrameCommentTransition(reopened,true),
      comments.transitionFrameComment("project",first,OPEN,"1").orElseThrow());
  assertEquals(1L,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?"
      +" and event_type='timeline.review.thread.resolved'",Long.class,resolved.threadId()));
  assertEquals(threads+1,count("timeline.review_thread"));
  assertEquals(notes,count("timeline.timeline_comment"));
  assertEquals(revisions,count("timeline.timeline_revision"));
  assertEquals(commands,count("timeline.apply_command"));
 }

 @Test void staleResolveAndReopenCannotUndoAnotherReviewersDecision() {
  var review=create();
  var id="status-"+UUID.randomUUID();
  jdbc.update("insert into timeline.timeline_comment(id,review_id,revision_id,entity_ref,author_user_id,content,created_at)"
      +" values (?,?,'project-revision','FRAME.v1|B|alternate|73/24','server-actor','note',now())",id,review);
  var comments=context.getBean(TimelineComments.class);
  long threads=count("timeline.review_thread"), revisions=count("timeline.timeline_revision"),
      commands=count("timeline.apply_command");
  var aResolve=comments.transitionFrameComment("project",id,RESOLVED,"0").orElseThrow();
  assertFalse(aResolve.stale());
  assertEquals("1",aResolve.current().frameStatusVersion());
  // The unversioned legacy mutation must not bypass the conditional frame API.
  assertFalse(comments.reopenThread(review,id));

  actor.set("second-reviewer");
  var bReopen=comments.transitionFrameComment("project",id,OPEN,"1").orElseThrow();
  actor.remove();
  assertEquals(new ReviewRecords.FrameCommentTransition(bReopen.current(),true),
      comments.transitionFrameComment("project",id,RESOLVED,"0").orElseThrow());
  assertEquals(OPEN,bReopen.current().frameStatus());
  assertEquals(1L,resolutionFacts(id));
  var aNewResolve=comments.transitionFrameComment("project",id,RESOLVED,"2").orElseThrow();
  assertFalse(aNewResolve.stale());
  assertEquals("3",aNewResolve.current().frameStatusVersion());
  assertEquals(2L,resolutionFacts(id));

  var aReopen=comments.transitionFrameComment("project",id,OPEN,"3").orElseThrow();
  assertEquals("4",aReopen.current().frameStatusVersion());
  actor.set("second-reviewer");
  var bResolve=comments.transitionFrameComment("project",id,RESOLVED,"4").orElseThrow();
  actor.remove();
  assertEquals(new ReviewRecords.FrameCommentTransition(bResolve.current(),true),
      comments.transitionFrameComment("project",id,OPEN,"3").orElseThrow());
  assertEquals(RESOLVED,bResolve.current().frameStatus());
  assertEquals("5",bResolve.current().frameStatusVersion());
  assertEquals(3L,resolutionFacts(id));
  assertEquals(threads+1,count("timeline.review_thread"));
  assertEquals(revisions,count("timeline.timeline_revision"));
  assertEquals(commands,count("timeline.apply_command"));
 }

 private long resolutionFacts(String thread) {
  return jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?"
      +" and event_type='timeline.review.thread.resolved'",Long.class,thread);
 }

 @Test void linkedFrameReadUsesCurrentStatusAndDoesNotModifyReviewOrTimelineData() {
  var review=create();
  var id="link-"+UUID.randomUUID();
  var comments=context.getBean(TimelineComments.class);
  jdbc.update("insert into timeline.timeline_comment(id,review_id,revision_id,entity_ref,author_user_id,content,created_at)"
      +" values (?,?,'project-revision','FRAME.v1|B|alternate|73/24','server-actor','linked note',now())",id,review);
  var legacy=comments.addComment(review,"project-revision",null,null,"server-actor","legacy note");
  assertTrue(comments.findFrameComment("project",legacy.commentId()).isEmpty());
  assertEquals(OPEN,comments.findFrameComment("project",id).orElseThrow().frameStatus());
  var resolved=comments.transitionFrameComment("project",id,RESOLVED,"0").orElseThrow().current();
  var tables=List.of("timeline.timeline_review","timeline.timeline_comment","timeline.review_thread",
      "infrastructure.outbox_events","timeline.timeline_revision","timeline.apply_command");
  var before=tables.stream().map(this::count).toList();
  actor.set("another-reviewer");
  var read=comments.findFrameComment("project",id).orElseThrow();
  assertEquals(resolved,read);
  assertEquals("73/24",read.frameAnchor().position());
  assertTrue(comments.findFrameComment("other",id).isEmpty());
  denied=true;
  assertThrows(org.springframework.web.server.ResponseStatusException.class,()->comments.findFrameComment("project",id));
  denied=false;
  assertEquals(before,tables.stream().map(this::count).toList());
 }

 @Test void retiredAndMalformedDurableTimelineInputsAreExplicitlyDeadLettered()throws Exception {
  String review=create();context.getBean(TimelineReviews.class).approve(review,"server-actor");
  long audits=count("policy.audit_records"),notifications=count("notification.notification_event");int n=0;
  List<String> old=new ArrayList<>(List.of("review.created","review.approved","review.rejected","review.changes_requested","review.comment.added","review.thread.resolved","timeline.merged","timeline.restored","timeline.revision.created"));
  for(String name:ReviewTimelineFixture.retiredEvents())old.add("com.example.platform.shared.events."+name);
  for(String type:old){
   String id="retired-timeline-"+n++;
   jdbc.update("insert into infrastructure.outbox_events(id,aggregate_type,aggregate_id,event_type,event_version,payload,status,retry_count,max_retries,created_at) values (?,'old','old',?,1,'{}','PENDING',0,3,now())",id,type);
   assertFalse(context.getBean(OutboxEventDispatcher.class).processOnce(id));
   assertEquals("DEAD_LETTER",jdbc.queryForObject("select status from infrastructure.outbox_events where id=?",String.class,id));
   assertEquals("UNSUPPORTED_EVENT_VERSION",jdbc.queryForObject("select last_error_code from infrastructure.outbox_events where id=?",String.class,id));
  }
  String payload=jdbc.queryForObject("select payload from infrastructure.outbox_events where aggregate_id=? and event_type='timeline.review.approved'",String.class,review);
  var tree=new com.fasterxml.jackson.databind.ObjectMapper().readTree(payload);
  ((com.fasterxml.jackson.databind.node.ObjectNode)tree.get("payload")).put("targetType","ASSET");
  jdbc.update("insert into infrastructure.outbox_events(id,aggregate_type,aggregate_id,event_type,event_version,payload,status,retry_count,max_retries,created_at) values ('malformed-timeline','timeline_review',?,'timeline.review.approved',1,?,'PENDING',0,3,now())",review,tree.toString());
  assertFalse(context.getBean(OutboxEventDispatcher.class).processOnce("malformed-timeline"));
  assertEquals("MALFORMED_EVENT_PAYLOAD",jdbc.queryForObject("select last_error_code from infrastructure.outbox_events where id='malformed-timeline'",String.class));
  assertEquals(audits,count("policy.audit_records"));assertEquals(notifications,count("notification.notification_event"));
 }

 @Test void commentAndResolutionFactsPreserveRollbackAndDistinctAcceptedTransitions() {
  String review=create();var comments=context.getBean(TimelineComments.class);
  var anchor=new com.example.platform.timeline.diff.merge.EntityRef(com.example.platform.timeline.diff.merge.EntityKind.CLIP,"review-anchor");
  long beforeComments=count("timeline.timeline_comment"),beforeThreads=count("timeline.review_thread");
  ReviewTimelineFixture.rejectComment(outbox);
  assertThrows(IllegalStateException.class,()->comments.addComment(review,"project-revision",null,anchor,"server-actor","text"));
  assertEquals(beforeComments,count("timeline.timeline_comment"));assertEquals(beforeThreads,count("timeline.review_thread"));reset(outbox);
  var comment=comments.addComment(review,"project-revision",null,anchor,"server-actor","text");
  dispatchSubject(comment.commentId());
  assertEquals(1L,jdbc.queryForObject("select count(*) from policy.audit_records where resource_id=?",Long.class,comment.commentId()));
  assertTrue(comments.resolveThread(review,comment.threadId()));assertTrue(comments.resolveThread(review,comment.threadId()));
  assertEquals(1L,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?",Long.class,comment.threadId()));
  assertTrue(comments.reopenThread(review,comment.threadId()));assertTrue(comments.resolveThread(review,comment.threadId()));
  assertEquals(2L,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?",Long.class,comment.threadId()));
  dispatchSubject(comment.threadId());
  assertEquals(2L,jdbc.queryForObject("select count(*) from policy.audit_records where resource_id=?",Long.class,comment.threadId()));
  assertEquals(2L,jdbc.queryForObject("select count(*) from notification.notification_event where subject_id=?",Long.class,comment.threadId()));
 }
 @Test void allDecisionFactsAreBoundToPersistedDecisionAndTenant() {
  String review=create();var reviews=context.getBean(TimelineReviews.class);
  reviews.approve(review,"server-actor");reviews.requestChanges(review,"server-actor");reviews.reject(review);
  for(var row:jdbc.queryForList("select * from infrastructure.outbox_events where aggregate_id=? and event_type<>'timeline.review.created'",review)) {
   var event=context.getBean(OutboxEventRouter.class).decode((String)row.get("event_type"),1,"timeline_review",review,(String)row.get("payload"));
   assertEquals("tenant",event.tenantId());
   String decision=ReviewTimelineFixture.decisionId(event.payload());
   assertEquals(review,jdbc.queryForObject("select review_id from timeline.review_decision where id=?",String.class,decision));
  }
  dispatchSubject(review);
  assertEquals(3L,jdbc.queryForObject("select count(*) from policy.audit_records where resource_id=?",Long.class,review));
  assertEquals(3L,jdbc.queryForObject("select count(*) from notification.notification_event where subject_id=?",Long.class,review));
 }
 private void dispatchSubject(String subject) {
  for(var row:jdbc.queryForList("select * from infrastructure.outbox_events where aggregate_id=? order by created_at",subject)) {
   var event=context.getBean(OutboxEventRouter.class).decode((String)row.get("event_type"),((Number)row.get("event_version")).intValue(),(String)row.get("aggregate_type"),subject,(String)row.get("payload"));
   assertTrue(context.getBean(OutboxEventDispatcher.class).processOnce((String)row.get("id")));
   context.publishEvent(event.payload());context.publishEvent(event.payload());
  }
 }

 @Test void distinctReviewersApproveThroughControllerAndKeepBothDecisions() {
  String id=create();var controller=context.getBean(TimelineReviewController.class);
  actor.set("reviewer-A");assertEquals(200,controller.approve("project",id).getStatusCode().value());
  actor.set("reviewer-B");assertEquals(200,controller.approve("project",id).getStatusCode().value());
  assertEquals(Set.of("reviewer-A","reviewer-B"),new HashSet<>(jdbc.queryForList("select reviewer_user_id from timeline.review_decision where review_id=?",String.class,id)));
  assertEquals(2,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=? and event_type='timeline.review.approved'",Integer.class,id));
 }
 @Test void distinctReviewersRequestChangesKeepBothDecisions() {
  String id=create();var controller=context.getBean(TimelineReviewController.class);
  actor.set("reviewer-A");assertEquals(200,controller.requestChanges("project",id).getStatusCode().value());
  actor.set("reviewer-B");assertEquals(200,controller.requestChanges("project",id).getStatusCode().value());
  assertEquals(2,jdbc.queryForObject("select count(*) from timeline.review_decision where review_id=? and decision='REQUEST_CHANGES'",Integer.class,id));
  assertEquals(2,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=? and event_type='timeline.review.changes_requested'",Integer.class,id));
 }
 @Test void currentActorDecisionRetriesAreNoopsButReaffirmationAndChangedDecisionsPersist() {
  String id=create();var reviews=context.getBean(TimelineReviews.class);
  actor.set("A");reviews.approve(id,"A");reviews.approve(id,"A");
  actor.set("B");reviews.approve(id,"B");
  actor.set("A");reviews.approve(id,"A");assertEquals(2,decisionCount(id));
  actor.set("B");reviews.requestChanges(id,"B");
  actor.set("A");reviews.approve(id,"A");assertEquals(4,decisionCount(id));
  reviews.requestChanges(id,"A");actor.set("B");reviews.approve(id,"B");
  actor.set("A");reviews.approve(id,"A");assertEquals(7,decisionCount(id));
  assertEquals(7,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=? and event_type<>'timeline.review.created'",Integer.class,id));
 }
 int decisionCount(String id){return jdbc.queryForObject("select count(*) from timeline.review_decision where review_id=?",Integer.class,id);}
 @Test void secondReviewerChangesNoAggregateTimestampAndConsumersDeduplicateEachDecision() {
  String id=create();var controller=context.getBean(TimelineReviewController.class);
  actor.set("A");controller.approve("project",id);var updated=jdbc.queryForObject("select updated_at from timeline.timeline_review where id=?",java.sql.Timestamp.class,id);
  actor.set("B");controller.approve("project",id);
  assertEquals(updated,jdbc.queryForObject("select updated_at from timeline.timeline_review where id=?",java.sql.Timestamp.class,id));
  var workspace=context.getBean(ReviewWorkspaceController.class).workspace("project",id).getBody();assertEquals(2,workspace.approvals());
  dispatchSubject(id);
  for(String event:jdbc.queryForList("select id from infrastructure.outbox_events where aggregate_id=?",String.class,id))
   assertFalse(context.getBean(OutboxEventDispatcher.class).processOnce(event));
  assertEquals(2L,jdbc.queryForObject("select count(*) from policy.audit_records where resource_id=?",Long.class,id));
  assertEquals(2L,jdbc.queryForObject("select count(*) from notification.notification_event where subject_id=?",Long.class,id));
 }
 @Test void decisionRollbackAfterActualOutboxInsertLeavesNoPartialResultAndCanRetry() {
  String id=create();var reviews=context.getBean(TimelineReviews.class);var written=new java.util.concurrent.atomic.AtomicReference<String>();
  actor.set("A");ReviewTimelineFixture.interruptAfterInsert(outbox,jdbc,written);
  assertThrows(IllegalStateException.class,()->reviews.approve(id,"A"));assertEquals(0,decisionCount(id));
  assertEquals("OPEN",jdbc.queryForObject("select status from timeline.timeline_review where id=?",String.class,id));
  assertEquals(0,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where id=?",Integer.class,written.get()));
  reset(outbox);reviews.approve(id,"A");assertEquals(1,decisionCount(id));
 }
 @Test void terminalReviewsAndSpoofedOrForeignActionsNeverAddDecisions() {
  String id=create();var reviews=context.getBean(TimelineReviews.class);actor.set("A");
  assertThrows(IllegalArgumentException.class,()->reviews.approve(id,"B"));
  assertThrows(org.springframework.web.server.ResponseStatusException.class,()->context.getBean(TimelineReviewController.class).approve("other",id));
  TenantContext.set("foreign");assertThrows(RuntimeException.class,()->reviews.approve(id,"A"));TenantContext.set("tenant");
  assertEquals(0,decisionCount(id));reviews.reject(id);assertEquals(1,decisionCount(id));
  assertThrows(ReviewConflictException.class,()->reviews.reject(id));assertThrows(ReviewConflictException.class,()->reviews.approve(id,"A"));
  jdbc.update("update timeline.timeline_review set status='MERGED' where id=?",id);
  assertThrows(ReviewConflictException.class,()->reviews.requestChanges(id,"A"));assertEquals(1,decisionCount(id));
 }
 @Test void concurrentReviewersAndConcurrentSameActorRetriesAreSerializedByOwner() throws Exception {
  for(boolean same:List.of(false,true)) {
   actor.remove();String id=create();var start=new java.util.concurrent.CountDownLatch(1);var ready=new java.util.concurrent.CountDownLatch(2);
   try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
    var futures=new ArrayList<java.util.concurrent.Future<?>>();
    for(String who:List.of("A",same?"A":"B"))futures.add(pool.submit(()->{TenantContext.set("tenant");actor.set(who);
     try{ready.countDown();if(!start.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("start timeout");context.getBean(TimelineReviews.class).approve(id,who);}
     catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}finally{TenantContext.clear();actor.remove();}}));
    assertTrue(ready.await(5,java.util.concurrent.TimeUnit.SECONDS));start.countDown();
    for(var future:futures)future.get(10,java.util.concurrent.TimeUnit.SECONDS);
   } finally{start.countDown();}
   assertEquals(same?1:2,decisionCount(id));
  }
 }
 @Test void summaryCountsAllOwnedReviewsAndOnlyUnresolvedComments() {
  String project = "summary", revision = "summary-revision";
  jdbc.update("insert into identity.project(id,tenant_id,name,created_at) values (?,'tenant','test',now())",project);
  seedRevision(project,project,1,"frame-clip",8);
  var reviews = context.getBean(TimelineReviews.class);
  var comments = context.getBean(TimelineComments.class);
  assertEquals(new ReviewRecords.ProjectReviewSummary(0,0,0,0,0,0),reviews.summarizeProject(project,"tenant"));
  var controller = context.getBean(TimelineReviewController.class);
  var ids = new ArrayList<String>();
  for (int i=0; i<24; i++) {
   ids.add(controller.createReview(project, new TimelineReviewController.CreateReviewRequest(
           revision,"summary "+i,"text")).getBody().reviewId());
  }
  reviews.approve(ids.get(1),"server-actor");
  reviews.requestChanges(ids.get(2),"server-actor");
  reviews.reject(ids.get(3));
  jdbc.update("update timeline.timeline_review set status='MERGED' where id=?",ids.get(4));
  jdbc.update("insert into timeline.timeline_review(id,project_id,tenant_id,revision_id,target_type,author_user_id,title,status,created_at,updated_at) "
      +"values ('summary-asset',?,'tenant','media-id','ASSET','server-actor','legacy','OPEN',now(),now())",project);
  create(); // a different project
  var anchor = new com.example.platform.timeline.diff.merge.EntityRef(com.example.platform.timeline.diff.merge.EntityKind.CLIP,"clip");
  String review = ids.getFirst();
  var first = comments.addComment(review,revision,null,anchor,"server-actor","thread");
  comments.addComment(review,revision,first.threadId(),null,"server-actor","reply");
  comments.addComment(review,revision,null,null,"server-actor","standalone");
  var frame = comments.addFrameComment(project,review,revision,"server-actor","frame",
      new ReviewFrameAnchor(ReviewFrameAnchor.Side.A,"main","1/1"), UUID.randomUUID());
  assertEquals(new ReviewRecords.ProjectReviewSummary(20,1,1,1,24,4),reviews.summarizeProject(project,"tenant"));
  assertTrue(comments.resolveThread(review,first.threadId()));
  assertEquals(2,reviews.summarizeProject(project,"tenant").openComments());
  assertFalse(comments.transitionFrameComment(project,frame.id(),RESOLVED,"0").orElseThrow().stale());
  assertEquals(1,reviews.summarizeProject(project,"tenant").openComments());
  assertTrue(comments.reopenThread(review,first.threadId()));
  assertEquals(3,reviews.summarizeProject(project,"tenant").openComments());
  assertFalse(comments.transitionFrameComment(project,frame.id(),OPEN,"1").orElseThrow().stale());
  assertEquals(4,reviews.summarizeProject(project,"tenant").openComments());
  var threads = context.getBean(ReviewWorkspaceController.class).threads(project,review);
  assertEquals(2,threads.size());
  assertEquals(3,threads.stream().mapToInt(ReviewWorkspaceController.ReviewThreadDto::commentCount).sum());
  assertThrows(IllegalArgumentException.class,()->reviews.checkMergeGuard("absent-review"));
  assertThrows(com.example.platform.shared.web.PlatformException.class,()->reviews.summarizeProject(project,"other"));
  denied = true;
  assertThrows(org.springframework.web.server.ResponseStatusException.class,()->reviews.summarizeProject(project,"tenant"));
 }
 @Test void historicalAssetReviewsRemainEvidenceButAreNotTimelineAuthority() {
  String id="legacy-asset-review";
  jdbc.update("insert into timeline.timeline_review(id,project_id,tenant_id,revision_id,target_type,author_user_id,title,status,created_at,updated_at) values (?,'project','tenant','media-id','ASSET','server-actor','legacy','OPEN',now(),now())",id);
  assertTrue(context.getBean(TimelineReviews.class).getReview("project","tenant",id).isEmpty());
  assertThrows(RuntimeException.class,()->context.getBean(TimelineReviews.class).approve(id,"server-actor"));
  assertEquals(0,decisionCount(id));
  assertEquals(0,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where aggregate_id=?",Integer.class,id));
  assertEquals("OPEN",jdbc.queryForObject("select status from timeline.timeline_review where id=?",String.class,id));
 }
}
