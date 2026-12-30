package com.example.platform.social;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.social.app.*;
import com.example.platform.social.domain.*;
import com.example.platform.social.infrastructure.persistence.SocialPostRepository;
import com.example.platform.social.infrastructure.platform.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real application, Identity authorization, migrations, PostgreSQL and transaction proxies. Only IO/timing is controlled. */
@org.springframework.context.annotation.Import(PlatformAdapterAssembly.class)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"app.security.enabled=true", "app.security.jwt.secret-key=ep34-correction-http-test-key-at-least-256-bits", "app.social-publish.enabled=true", "app.social-publish.scheduler.enabled=true", "render.providers.natron.enabled=false"})
@ActiveProfiles({"dev","test","preview"})
class SocialPublicationOwnershipPostgresTest extends PostgresTestContainerSupport {
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired SocialPublishService service;
    @Autowired PlatformAuthService platforms;
    @Autowired PublishAnalyticsService metrics;
    @Autowired SocialPostRepository posts;
    @Autowired PostSchedulerService scheduler;
    @Autowired PlatformTransactionManager manager;
    @Autowired PlatformAdapter provider;
    @MockitoBean(name="taskScheduler") TaskScheduler clock;
    // The controlled selector owns a separate database. Flyway and the HTTP application use that same database.
    String tenant, actor, project, account, id, workspace;

    @BeforeEach void fixture() {
        jdbc.update("DELETE FROM publication.social_post");
        String key=UUID.randomUUID().toString().substring(0,24);
        tenant="t"+key; actor="u"+key; project="p"+key; account="a"+key; id="s"+key; workspace="w"+key;
        TenantContext.set(tenant);
        jdbc.update("INSERT INTO identity.tenant(id,name,status,created_at) VALUES (?,?,'ACTIVE',now())",tenant,tenant);
        jdbc.update("INSERT INTO identity.account(id,issuer,subject,status,created_at) VALUES (?,'urn:media-platform:local-hmac',?,'ACTIVE',now())",actor,actor);
        jdbc.update("INSERT INTO identity.\"user\"(id,tenant_id,username,email,status,account_id,created_at) VALUES (?,?,?,?,'ACTIVE',?,now())",actor,tenant,actor,actor,actor);
        jdbc.update("INSERT INTO identity.workspace(id,tenant_id,name,created_at,updated_at) VALUES (?,?,?,now(),now())",workspace,tenant,workspace);
        jdbc.update("INSERT INTO identity.workspace_member(id,workspace_id,user_id,role,joined_at,updated_at) VALUES (?,?,?,'OWNER',now(),now())",actor,workspace,actor);
        jdbc.update("INSERT INTO identity.project(id,tenant_id,workspace_id,name,status,created_at) VALUES (?,?,?,?,'ACTIVE',now())",project,tenant,workspace,project);
        jdbc.update("INSERT INTO identity.role(id,role_key,name,scope,created_at) VALUES (?,?,?,'WORKSPACE',now())",actor,actor,actor);
        jdbc.update("INSERT INTO identity.permission(id,permission_key,name,created_at) VALUES ('social-correction-publish','social.publish','publish',now()) ON CONFLICT(permission_key) DO NOTHING");
        String permission=jdbc.queryForObject("SELECT id FROM identity.permission WHERE permission_key='social.publish'",String.class);
        jdbc.update("INSERT INTO identity.role_permission(id,role_id,permission_id,created_at) VALUES (?,?,?,now())",actor,actor,permission);
        jdbc.update("INSERT INTO identity.user_role_assignment(id,tenant_id,workspace_id,user_id,role_id,created_at) VALUES (?,?,?,?,?,now())",actor,tenant,workspace,actor,actor);
        // Decoy precedes the bound account, reproducing the reviewer's first-match routing counterexample.
        jdbc.update("INSERT INTO publication.social_connected_platform(id,tenant_id,user_id,platform_type,status) VALUES (?,?,?,'TWITTER','ACTIVE')","x"+account,tenant,actor);
        jdbc.update("INSERT INTO publication.social_connected_platform(id,tenant_id,user_id,platform_type,status,binding_version) VALUES (?,?,?,'TWITTER','ACTIVE',2)",account,tenant,actor);
        jdbc.update("INSERT INTO publication.social_post(id,tenant_id,user_id,project_id,connected_platform_id,connected_platform_binding_version,platform_type,status,scheduled_at) VALUES (?,?,?,?,?,2,'TWITTER','SCHEDULED',?)",id,tenant,actor,project,account,LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        org.mockito.Mockito.reset(provider);
        when(provider.platform()).thenReturn(PlatformType.TWITTER);
        doReturn(true).when(provider).validateCredentials(any());
        doAnswer(inv -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(state().get("dispatch_started_at")).isNotNull();
            return success();
        }).when(provider).publish(any(),any());
    }
    @AfterEach void clear() { TenantContext.clear(); }
    PublishResult success() { return new PublishResult(true,"external","https://example.test/post",null,null); }
    Map<String,Object> state() {return jdbc.queryForMap("SELECT * FROM publication.social_post WHERE id=?",id);}
    void publish() { service.publishNow(tenant,actor,id); }
    void scheduled() { TenantContext.set(tenant); try { service.publishScheduled(tenant,actor,id); } finally {TenantContext.clear();} }
    void await(CountDownLatch latch) throws InterruptedException { assertThat(latch.await(10,TimeUnit.SECONDS)).isTrue(); }
    SocialPostRepository.Attempt attempt() {return new SocialPostRepository.Attempt(posts.findById(id).orElseThrow(), (String)state().get("publication_attempt_id"));}

    @Test void httpPublicationUsesAuthenticatedActorAndRejectsForgedHeaderBeforeClaim() throws Exception {
        String token=io.jsonwebtoken.Jwts.builder().subject(actor).claim("tenantId",tenant).claim("roles",List.of("MEMBER"))
                .expiration(new java.util.Date(System.currentTimeMillis()+60000)).signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        "ep34-correction-http-test-key-at-least-256-bits".getBytes(java.nio.charset.StandardCharsets.UTF_8))).compact();
        var client=java.net.http.HttpClient.newHttpClient();
        var uri=java.net.URI.create("http://127.0.0.1:"+port+"/api/social/posts/"+id+"/publish");
        var before=state();
        for (String route : List.of("POST /platforms/TWITTER/connect", "DELETE /platforms/TWITTER", "GET /drafts",
                "GET /analytics/overview", "GET /analytics/posts/"+id)) {
            String[] parts = route.split(" ");
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                    "http://127.0.0.1:" + port + "/api/social" + parts[1]))
                    .header("Authorization", "Bearer " + token).header("X-User-ID", "forged")
                    .method(parts[0], java.net.http.HttpRequest.BodyPublishers.noBody()).build();
            assertThat(client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode())
                    .as(route).isEqualTo(403);
        }
        verify(provider, never()).fetchAnalytics(any(), any());
        assertThat(state()).isEqualTo(before);
        var forged=client.send(java.net.http.HttpRequest.newBuilder(uri).header("Authorization","Bearer "+token)
                .header("X-User-ID","forged").POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(forged.statusCode()).isEqualTo(403);assertThat(state()).isEqualTo(before);verify(provider,never()).publish(any(),any());
        var valid=client.send(java.net.http.HttpRequest.newBuilder(uri).header("Authorization","Bearer "+token)
                .header("X-User-ID",actor).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(valid.statusCode()).as(valid.body()).isEqualTo(200);assertThat(state()).containsEntry("status","PUBLISHED");verify(provider).publish(any(),any());
    }
    @Test void ambiguousDisconnectAndBoundAccountRemovalLeaveTheRightRowsInPlace() {
        var before = state();
        assertThatThrownBy(() -> platforms.disconnectPlatform(tenant, actor, "twitter"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("409");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication.social_connected_platform WHERE tenant_id=?",
                Integer.class, tenant)).isEqualTo(2);
        jdbc.update("UPDATE publication.social_connected_platform SET platform_type='YOUTUBE' WHERE id=?", "x"+account);
        assertThatThrownBy(() -> platforms.disconnectPlatform(tenant, actor, "TWITTER"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("409");
        platforms.disconnectPlatform(tenant, actor, "youtube");
        assertThat(jdbc.queryForList("SELECT id FROM publication.social_connected_platform WHERE tenant_id=?",
                String.class, tenant)).containsExactly(account);
        assertThat(state()).isEqualTo(before);
        verify(provider,never()).publish(any(),any());
    }

    @Test void boundContentNeverAppearsInPersonalDraftsOrMutationReceipts() {
        jdbc.update("UPDATE publication.social_post SET status='DRAFT',content_text='protected' WHERE id=?", id);
        assertThat(service.getDrafts(tenant, actor)).isEmpty();
        var draft = service.createPost(tenant, actor,
                new com.example.platform.social.api.dto.CreatePostRequest("personal", List.of(), "TWITTER"));
        assertThat(service.getDrafts(tenant, actor)).extracting(p -> p.id()).containsExactly(draft.id());
        var receipt = service.schedulePost(tenant, actor, id,
                new com.example.platform.social.api.dto.SchedulePostRequest(Instant.now().minusSeconds(1).toString()));
        assertThat(receipt.contentText()).isNull();
        assertThat(receipt.mediaUrls()).isEmpty();
        assertThat(state()).containsEntry("content_text","protected");
        var before = state();
        jdbc.update("UPDATE identity.workspace_member SET status='REMOVED' WHERE id=?", actor);
        assertThatThrownBy(() -> service.deletePost(tenant, actor, id)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> service.cancelScheduled(tenant, actor, id)).isInstanceOf(RuntimeException.class);
        assertThat(state()).isEqualTo(before);
        verify(provider,never()).publish(any(),any());
    }

    @Test void metricsRejectWrongOwnerAndMissingIdentityBeforeProviderRead() {
        assertThatThrownBy(() -> metrics.getPostAnalytics(tenant, "foreign", id)).hasMessageContaining("404");
        assertThatThrownBy(() -> metrics.getPostAnalytics(tenant, actor, id)).hasMessageContaining("401");
        assertThatThrownBy(() -> metrics.getOverviewAnalytics(tenant, actor)).hasMessageContaining("401");
        verify(provider, never()).fetchAnalytics(any(), any());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication.social_post_analytics WHERE post_id=?",
                Integer.class, id)).isZero();
    }

    @Test void credentialRotationExpiryAndRevocationBeforeFinalFenceRejectWithoutProviderCall() throws Exception {
        for (String change : List.of("rotation", "expiry", "revocation", "invalidation-restored")) {
            fixture(); clearInvocations(provider);
            var expiry=LocalDateTime.ofInstant(Instant.now().plusSeconds(3600),ZoneOffset.UTC).withNano(123456000);
            jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=?,refresh_token_encrypted=?,token_expires_at=? WHERE id=?",
                    "fixture-encrypted-A","fixture-refresh-A",expiry,account);
            var validated=new CountDownLatch(1);var release=new CountDownLatch(1);
            var snapshot=new java.util.concurrent.atomic.AtomicReference<ConnectedPlatform.CredentialSnapshot>();
            doAnswer(inv->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                ConnectedPlatform candidate=inv.getArgument(0);
                snapshot.set(candidate.credentialSnapshot());
                assertThat(snapshot.get()).isEqualTo(new ConnectedPlatform.CredentialSnapshot(2,expiry.toInstant(ZoneOffset.UTC)));
                validated.countDown();await(release);return true;
            }).when(provider).validateCredentials(any());
            Map<String,Object> claimed;
            try(var pool=Executors.newSingleThreadExecutor()) {
                var job=pool.submit(()->catchThrowable(this::scheduled));
                try {
                    await(validated);claimed=state();
                    assertThat(claimed).containsEntry("status","PUBLISHING").containsEntry("dispatch_started_at",null);
                    new TransactionTemplate(manager).executeWithoutResult(tx->{
                        switch(change) {
                            case "rotation" -> jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=?,refresh_token_encrypted=? WHERE id=?","fixture-encrypted-B","fixture-refresh-B",account);
                            case "expiry" -> jdbc.update("UPDATE publication.social_connected_platform SET token_expires_at=? WHERE id=?",LocalDateTime.ofInstant(Instant.now().minusSeconds(60),ZoneOffset.UTC),account);
                            case "revocation" -> jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=NULL,refresh_token_encrypted=NULL WHERE id=?",account);
                            default -> {jdbc.update("UPDATE publication.social_connected_platform SET status='INACTIVE' WHERE id=?",account);jdbc.update("UPDATE publication.social_connected_platform SET status='ACTIVE' WHERE id=?",account);}
                        }
                    });
                    assertThat(jdbc.queryForObject("SELECT credential_revision FROM publication.social_connected_platform WHERE id=?",Long.class,account)).isGreaterThan(snapshot.get().revision());
                } finally {release.countDown();}
                assertThat(job.get(15,TimeUnit.SECONDS)).isInstanceOf(IllegalStateException.class).hasMessageContaining("credentials changed");
            }
            verify(provider,never()).publish(any(),any());
            var rejected=state();
            assertThat(rejected).containsEntry("status","FAILED").containsEntry("retry_count",1)
                    .containsEntry("publication_attempt_id",claimed.get("publication_attempt_id"))
                    .containsEntry("attempt_account_id",account).containsEntry("attempt_binding_version",2L)
                    .containsEntry("dispatch_started_at",null).containsEntry("attempt_credential_revision",null)
                    .containsEntry("attempt_credential_expires_at",null).containsEntry("platform_post_id",null)
                    .containsEntry("error_code","PRE_DISPATCH_REJECTED")
                    .containsEntry("error_message","Publication prerequisites rejected before dispatch");
            jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=?,refresh_token_encrypted=?,token_expires_at=? WHERE id=?","fixture-encrypted-C","fixture-refresh-C",expiry,account);
            var restoredRevision=jdbc.queryForObject("SELECT credential_revision FROM publication.social_connected_platform WHERE id=?",Long.class,account);
            doReturn(true).when(provider).validateCredentials(any());
            service.retryPost(tenant,actor,id);
            assertThat(state()).containsEntry("status","PUBLISHED").containsEntry("retry_count",1)
                    .containsEntry("attempt_credential_revision",restoredRevision).containsEntry("attempt_account_id",account);
            assertThat(state().get("publication_attempt_id")).isNotEqualTo(rejected.get("publication_attempt_id"));
            verify(provider).publish(any(),argThat(a->a.id().equals(account)&&a.bindingVersion()==2&&a.credentialRevision()==restoredRevision));
        }
    }

    @Test void credentialExpiryIsUtcAndPastExpiryRejectsBeforeValidation() {
        var expiry=LocalDateTime.ofInstant(Instant.now().minusSeconds(60),ZoneOffset.UTC);
        jdbc.update("UPDATE publication.social_connected_platform SET token_expires_at=? WHERE id=?",expiry,account);
        assertThatThrownBy(this::publish).hasMessageContaining("expired");
        assertThat(state()).containsEntry("status","FAILED").containsEntry("retry_count",1).containsEntry("dispatch_started_at",null);
        verify(provider,never()).validateCredentials(any());verify(provider,never()).publish(any(),any());
    }

    @Test void unchangedCredentialSnapshotPermitsExactBindingAndPersistsSnapshot() {
        jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted='stable', refresh_token_encrypted='stable-refresh', token_expires_at=? WHERE id=?", LocalDateTime.now(ZoneOffset.UTC).plusHours(1), account);
        publish();
        var row=state();
        assertThat(row.get("attempt_credential_revision")).isEqualTo(2L);
        assertThat(row.get("attempt_credential_expires_at")).isNotNull();
        assertThat(row.get("attempt_account_id")).isEqualTo(account);
        verify(provider).publish(any(),any());
    }

    @Test void credentialChangeAfterCommittedDispatchDoesNotRewriteOrRedispatch() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        doAnswer(inv->{entered.countDown();await(release);return success();}).when(provider).publish(any(),any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var job=pool.submit(this::scheduled);
            try {
                await(entered);
                var dispatched=state();
                assertThat(dispatched.get("dispatch_started_at")).isNotNull();
                assertThat(dispatched).containsEntry("attempt_credential_revision",1L);
                jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=? WHERE id=?","fixture-after-dispatch",account);
                assertThat(state()).isEqualTo(dispatched);
            } finally {release.countDown();}
            job.get(15,TimeUnit.SECONDS);
        }
        var before=state();assertThat(before).containsEntry("status","PUBLISHED");
        scheduler.processScheduledPosts();assertThat(state()).isEqualTo(before);verify(provider).publish(any(),any());
    }

    @Test void ordinaryPublicationRepeatedProcessingAndExactBoundAccount() {
        publish(); var before=state();
        assertThat(before).containsEntry("status","PUBLISHED").containsEntry("retry_count",0).containsEntry("attempt_account_id",account).containsEntry("attempt_binding_version",2L);
        scheduler.processScheduledPosts();
        assertThatThrownBy(this::publish).isInstanceOf(IllegalArgumentException.class);
        assertThat(state()).isEqualTo(before);
        var captured=org.mockito.ArgumentCaptor.forClass(ConnectedPlatform.class);
        verify(provider).publish(any(),captured.capture());
        assertThat(captured.getValue().id()).isEqualTo(account);
        assertThat(captured.getValue().bindingVersion()).isEqualTo(2);
    }
    @Test void overlappingSchedulersCannotAcquireSecondAttempt() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        doAnswer(inv->{entered.countDown();await(release);return success();}).when(provider).publish(any(),any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var first=pool.submit(scheduler::processScheduledPosts);
            try {await(entered);var owned=state();scheduler.processScheduledPosts();assertThat(state()).isEqualTo(owned);
                assertThatThrownBy(this::publish).isInstanceOf(IllegalArgumentException.class);
                verify(provider).publish(any(),any());
            } finally {release.countDown();}
            first.get(15,TimeUnit.SECONDS);
        }
        assertThat(state()).containsEntry("status","PUBLISHED");
    }
    @Test void simultaneousCompareAndSetHasExactlyOneWinner() throws Exception {
        var barrier=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Boolean> claim=()->{TenantContext.set(tenant);try {barrier.await(10,TimeUnit.SECONDS);return new TransactionTemplate(manager).execute(tx->posts.claim(tenant,actor,id,UUID.randomUUID().toString(),PostStatus.SCHEDULED,Instant.now()).isPresent());} finally{TenantContext.clear();}};
            var a=pool.submit(claim);var b=pool.submit(claim);
            assertThat(List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        var before=state();scheduler.processScheduledPosts();assertThat(state()).isEqualTo(before);
        assertThatThrownBy(()->service.retryPost(tenant,actor,id)).isInstanceOf(IllegalStateException.class);
        assertThat(state()).isEqualTo(before);verify(provider,never()).publish(any(),any());
    }
    @Test void obsoleteFailureCannotOverwriteCommittedSuccessAndStaleWritesPreserveEveryField() {
        publish();var before=state();var current=attempt();
        assertThat(posts.failBeforeDispatch(current,Instant.now())).isFalse();
        assertThat(posts.unresolved(current,Instant.now())).isFalse();
        assertThat(posts.complete(new SocialPostRepository.Attempt(current.post(),UUID.randomUUID().toString()),"wrong","wrong",Instant.now())).isFalse();
        assertThat(state()).isEqualTo(before);
    }
    @Test void staleFailureMustNotOverwriteCommittedSuccess() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(inv->{if(calls.incrementAndGet()==1){entered.countDown();await(release);throw new IllegalStateException("obsolete predispatch failure");}return true;})
                .when(provider).validateCredentials(any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var obsolete=pool.submit(()->assertThatThrownBy(this::scheduled).hasMessageContaining("obsolete"));
            Map<String,Object> committed;
            try {
                await(entered);
                // The old harness's second unowned dispatch is now impossible. Explicitly cancel
                // before dispatch, then supersede safely to exercise a genuinely obsolete worker.
                service.cancelScheduled(tenant,actor,id);
                service.schedulePost(tenant,actor,id,new com.example.platform.social.api.dto.SchedulePostRequest(Instant.now().minusSeconds(1).toString()));
                publish();committed=state();assertThat(committed).containsEntry("status","PUBLISHED");
            } finally {release.countDown();}
            obsolete.get(15,TimeUnit.SECONDS);
            assertThat(state()).isEqualTo(committed);assertThat(state()).containsEntry("status","PUBLISHED");
            verify(provider).publish(any(),any());
        }
    }
    @Test void negativeProviderResponseIsNotProofThatRedispatchIsSafe() {
        doReturn(new PublishResult(false,null,null,"REMOTE_FAILURE","unconfirmed")).when(provider).publish(any(),any());
        assertThatThrownBy(this::publish).hasMessageContaining("unresolved");
        var before=state();assertThat(before).containsEntry("status","UNRESOLVED").containsEntry("retry_count",0);
        scheduler.processScheduledPosts();assertThat(state()).isEqualTo(before);verify(provider).publish(any(),any());
    }
    @Test void databaseOutagePreservesDispatchMarkerAndBothErrorsAfterRecovery() {
        doAnswer(inv->{
            jdbc.execute("CREATE OR REPLACE FUNCTION reject_social_writes() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'controlled write outage'; END $$");
            jdbc.execute("CREATE TRIGGER reject_social_writes BEFORE UPDATE ON publication.social_post FOR EACH ROW EXECUTE FUNCTION reject_social_writes()");
            return success();
        }).when(provider).publish(any(),any());
        try {
            var failure=catchThrowable(this::publish);
            assertThat(failure).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(failure.getSuppressed()).hasSize(1);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS reject_social_writes ON publication.social_post");
            jdbc.execute("DROP FUNCTION IF EXISTS reject_social_writes()");
        }
        var before=state();assertThat(before).containsEntry("status","PUBLISHING");assertThat(before.get("dispatch_started_at")).isNotNull();
        scheduler.processScheduledPosts();assertThatThrownBy(()->service.retryPost(tenant,actor,id)).isInstanceOf(IllegalStateException.class);
        assertThat(state()).isEqualTo(before);verify(provider).publish(any(),any());
    }
    @Test void predispatchCredentialFailureAllowsExplicitRetry() {
        doReturn(false).when(provider).validateCredentials(any());
        assertThatThrownBy(this::publish).hasMessageContaining("credentials");
        var first=state();assertThat(first).containsEntry("status","FAILED").containsEntry("retry_count",1).containsEntry("dispatch_started_at",null);
        verify(provider,never()).publish(any(),any());
        doReturn(true).when(provider).validateCredentials(any());service.retryPost(tenant,actor,id);
        assertThat(state()).containsEntry("status","PUBLISHED").containsEntry("retry_count",1);
        assertThat(state().get("publication_attempt_id")).isNotEqualTo(first.get("publication_attempt_id"));
    }
    @Test void uncertainOutcomeNeverAutomaticallyRetries() {
        doThrow(new IllegalStateException("network outcome unknown")).when(provider).publish(any(),any());
        assertThatThrownBy(this::publish).hasMessageContaining("unknown");
        var before=state();assertThat(before).containsEntry("status","UNRESOLVED").containsEntry("retry_count",0);
        scheduler.processScheduledPosts();
        assertThatThrownBy(()->service.retryPost(tenant,actor,id)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->service.schedulePost(tenant,actor,id,new com.example.platform.social.api.dto.SchedulePostRequest(Instant.now().toString()))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->service.deletePost(tenant,actor,id)).isInstanceOf(IllegalStateException.class);
        assertThat(state()).isEqualTo(before);verify(provider).publish(any(),any());
    }
    @Test void enclosingTransactionRejectedBeforeAnyEffects() {
        var before=state();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->publish())).hasMessageContaining("enclosing transaction");
        assertThat(state()).isEqualTo(before);verify(provider,never()).publish(any(),any());publish();
        assertThat(state()).containsEntry("status","PUBLISHED");
    }
    @Test void cancellationFencesLateSuccessAndFailure() throws Exception {
        for(boolean failed:List.of(false,true)) {
            if(failed) {fixture();clearInvocations(provider);}
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            doAnswer(inv->{entered.countDown();await(release);if(failed)throw new IllegalStateException("late failure");return success();}).when(provider).publish(any(),any());
            try(var pool=Executors.newSingleThreadExecutor()) {
                var job=pool.submit(()->assertThatThrownBy(this::scheduled).isInstanceOf(IllegalStateException.class));
                Map<String,Object> cancelled;
                try {await(entered);service.cancelScheduled(tenant,actor,id);cancelled=state();assertThat(cancelled).containsEntry("status","UNRESOLVED").containsEntry("error_code","CANCELLED_AFTER_DISPATCH");}
                finally {release.countDown();}
                job.get(15,TimeUnit.SECONDS);assertThat(state()).isEqualTo(cancelled);
            }
        }
    }
    @Test void cancellationBeforeDispatchAllowsNewAttemptButFencesOldWorker() {
        var old=new TransactionTemplate(manager).execute(tx->posts.claim(tenant,actor,id,UUID.randomUUID().toString(),PostStatus.SCHEDULED,Instant.now()).orElseThrow());
        service.cancelScheduled(tenant,actor,id);
        service.schedulePost(tenant,actor,id,new com.example.platform.social.api.dto.SchedulePostRequest(Instant.now().minusSeconds(1).toString()));
        publish();var before=state();
        assertThat(posts.markDispatched(old, new ConnectedPlatform.CredentialSnapshot(1L, null), Instant.now())).isFalse();assertThat(posts.failBeforeDispatch(old,Instant.now())).isFalse();assertThat(posts.complete(old,"late","late",Instant.now())).isFalse();assertThat(state()).isEqualTo(before);
    }
    @Test void invalidBindingsAndCanonicalPermissionFailClosed() {
        for(String change:List.of(
                "UPDATE publication.social_post SET project_id=NULL,connected_platform_id=NULL,connected_platform_binding_version=NULL WHERE id=?",
                "UPDATE publication.social_connected_platform SET status='INACTIVE' WHERE id=?",
                "UPDATE identity.workspace_member SET status='REMOVED' WHERE id=?",
                "DELETE FROM identity.user_role_assignment WHERE id=?",
                "UPDATE identity.project SET status='ARCHIVED' WHERE id=?")) {
            jdbc.update(change,change.contains("social_post")?id:change.contains("social_connected")?account:change.contains("project SET")?project:actor);
            assertThatThrownBy(this::publish).isInstanceOf(RuntimeException.class);
            assertThat(state()).containsEntry("status","FAILED").containsEntry("dispatch_started_at",null).containsEntry("platform_post_id",null).containsEntry("retry_count",1);
            verify(provider,never()).publish(any(),any());fixture();
        }
        var before=state();assertThatThrownBy(()->service.publishNow(tenant,"foreign",id)).isInstanceOf(IllegalArgumentException.class);assertThat(state()).isEqualTo(before);
        TenantContext.set("foreign");assertThatThrownBy(this::publish).isInstanceOf(RuntimeException.class);TenantContext.set(tenant);assertThat(state()).isEqualTo(before);
        // Invalid revision cannot exist under the composite FK; this is separate schema evidence.
        assertThatThrownBy(()->jdbc.update("UPDATE publication.social_post SET connected_platform_binding_version=99 WHERE id=?",id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(state()).isEqualTo(before);
    }
    @Test void accountChangeBeforeDispatchRejectsButAfterDispatchCannotRecallRequest() throws Exception {
        var checking=new CountDownLatch(1);var checked=new CountDownLatch(1);
        doAnswer(inv->{checking.countDown();await(checked);return true;}).when(provider).validateCredentials(any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var job=pool.submit(()->assertThatThrownBy(this::scheduled).hasMessageContaining("binding"));
            try {await(checking);jdbc.update("UPDATE publication.social_connected_platform SET status='INACTIVE' WHERE id=?",account);}
            finally {checked.countDown();}
            job.get(15,TimeUnit.SECONDS);
        }
        assertThat(state()).containsEntry("status","FAILED").containsEntry("dispatch_started_at",null);
        verify(provider,never()).publish(any(),any());
        jdbc.update("UPDATE publication.social_connected_platform SET status='ACTIVE' WHERE id=?",account);
        doReturn(true).when(provider).validateCredentials(any());
        var sent=new CountDownLatch(1);var response=new CountDownLatch(1);
        doAnswer(inv->{sent.countDown();await(response);return success();}).when(provider).publish(any(),any());
        service.schedulePost(tenant,actor,id,new com.example.platform.social.api.dto.SchedulePostRequest(Instant.now().minusSeconds(1).toString()));
        try(var pool=Executors.newSingleThreadExecutor()) {
            var job=pool.submit(this::scheduled);
            try {await(sent);jdbc.update("UPDATE publication.social_connected_platform SET status='INACTIVE' WHERE id=?",account);}
            finally {response.countDown();}
            job.get(15,TimeUnit.SECONDS);
        }
        assertThat(state()).containsEntry("status","PUBLISHED").containsEntry("attempt_account_id",account);
    }
    @Test void completionDatabaseFailureRetainsCommittedDispatchAndCannotRepublish() {
        jdbc.execute("CREATE OR REPLACE FUNCTION reject_social_completion() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.status='PUBLISHED' THEN RAISE EXCEPTION 'controlled completion failure'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER reject_social_completion BEFORE UPDATE ON publication.social_post FOR EACH ROW EXECUTE FUNCTION reject_social_completion()");
        try {assertThatThrownBy(this::publish).isInstanceOf(org.springframework.dao.DataAccessException.class);}
        finally {jdbc.execute("DROP TRIGGER reject_social_completion ON publication.social_post");jdbc.execute("DROP FUNCTION reject_social_completion()");}
        var before=state();assertThat(before).containsEntry("status","UNRESOLVED");assertThat(before.get("dispatch_started_at")).isNotNull();
        scheduler.processScheduledPosts();assertThatThrownBy(()->service.retryPost(tenant,actor,id)).isInstanceOf(IllegalStateException.class);assertThat(state()).isEqualTo(before);verify(provider).publish(any(),any());
    }
}
