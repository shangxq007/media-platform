package com.example.platform.marketplace;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

public class MarketplaceMigrationTest extends MarketplaceHistory {
    /** Only the canonical Artifact baseline is an installed upgrade path. */
    public static void upgrade(com.example.platform.shared.test.TestDatabaseConnectionProvider provider) {
        assertThat(provider.isIsolatedLocalResource()).isTrue();
        assertThat(provider.runId()).isEqualTo("pgsuite");
        var dataSource = new DriverManagerDataSource(provider.jdbcUrl(), provider.username(), provider.secret());
        var db = new JdbcTemplate(dataSource);
        assertThat(db.queryForObject("select to_regclass('public.flyway_schema_history') is null", Boolean.class)).isTrue();
        var config = Flyway.configure().dataSource(dataSource).defaultSchema("public")
                .locations("classpath:db/migration").validateMigrationNaming(true);
        assertThat(config.target("1").load().migrate().migrationsExecuted).isOne();
        assertThat(db.queryForObject("select checksum from public.flyway_schema_history where version='1' and success",
                Integer.class)).isEqualTo(-1975529748);
        db.update("""
                insert into public.artifact(id,tenant_id,content_digest,byte_length,media_type,artifact_kind,state,created_at)
                values ('old-artifact','tenant',repeat('a',64),12,'video/mp4','VIDEO','AVAILABLE',now())
                """);
        db.update("""
                insert into public.marketplace_listing(id,artifact_id,tenant_id,listing_type,title,status,
                                                        legacy_snapshot,created_at,updated_at)
                values ('history','old-artifact','tenant','MEDIA','Old title','PUBLISHED',
                        '{"title":"Old title","status":"PUBLISHED"}',now(),now())
                """);
        db.update("""
                insert into public.platform_job(id,job_type,aggregate_type,aggregate_id,status,payload_json,created_at)
                values ('old-job','MARKETPLACE_PREPARE','ASSET','old-asset','FAILED','{"assetId":"old-asset"}',now())
                """);
        db.update("""
                insert into public.platform_task(id,job_id,task_type,capability,status,error_message,created_at)
                values ('old-task','old-job','PACKAGE','PACKAGE','FAILED','MARKETPLACE_OWNER_MIGRATION',now())
                """);
        db.update("""
                insert into public.outbox_events(id,aggregate_type,aggregate_id,event_type,event_version,payload,status,
                                                idempotency_key,last_error_code,created_at)
                values ('old-event','ASSET','old-asset','asset.published',1,'{"assetId":"old-asset"}',
                        'DEAD_LETTER','old-key','RETIRED_MARKETPLACE_EVENT_SCHEMA',now())
                """);
        var before = history(db, "public.", "public.", "public.");
        assertThat(config.target("2").load().migrate().migrationsExecuted).isOne();
        assertThat(db.queryForObject("select to_regclass('public.marketplace_listing') is null", Boolean.class)).isTrue();
        assertThat(history(db, "marketplace.", "execution.", "infrastructure.")).isEqualTo(before);
        var current = config.target(org.flywaydb.core.api.MigrationVersion.LATEST).load();
        assertThat(current.migrate().success).isTrue();
        current.validate();
        assertThat(history(db, "marketplace.", "execution.", "infrastructure.")).isEqualTo(before);
        assertThat(current.migrate().migrationsExecuted).isZero();
        assertThat(history(db, "marketplace.", "execution.", "infrastructure.")).isEqualTo(before);
        System.out.println("MARKETPLACE_HISTORY checksum=-1975529748 V2=1 archivedRows=4 replay=0");
    }

    private static java.util.List<java.util.Map<String, Object>> history(
            JdbcTemplate db, String listings, String execution, String events) {
        return java.util.List.of(
                db.queryForMap("select id,artifact_id,tenant_id,project_id,workspace_id,admitted_at,legacy_snapshot::text,"
                        + "title,status,aggregate_version,updated_at from " + listings + "marketplace_listing where id='history'"),
                db.queryForMap("select id,job_type,status,payload_json,updated_at from " + execution + "platform_job where id='old-job'"),
                db.queryForMap("select id,job_id,status,error_message,updated_at from " + execution + "platform_task where id='old-task'"),
                db.queryForMap("select id,event_version,payload,status,idempotency_key,last_error_code,locked_at,locked_by from "
                        + events + "outbox_events where id='old-event'"));
    }

    @Test void historicalListingAndReviewEvidenceSurviveWhileInvalidPendingPreparationStops() throws Exception {
        assertThat(jdbc.queryForObject("select admitted_at is null and artifact_id='old-artifact' "
                + "from marketplace.marketplace_listing where id='history'", Boolean.class)).isTrue();
        jdbc.update("insert into tenant(id,name,status,created_at) values ('tenant','tenant','ACTIVE',now())");
        jdbc.update("insert into project(id,tenant_id,name,status,created_at) values ('historical-project','tenant','Historical','ACTIVE',now())");
        jdbc.update("insert into media_asset(id,tenant_id,project_id,storage_key,media_type,filename,media_version,publish_status,created_at) values ('asset','tenant','historical-project','old/key','VIDEO','old.mp4','v1','PUBLISHED',now())");
        jdbc.update("insert into marketplace_listing(id,asset_id,tenant_id,project_id,listing_type,title,status,version,created_at,updated_at) values ('listing','asset','tenant',null,'MEDIA','Historical title','PUBLISHED','1.0',now(),now())");
        jdbc.update("insert into timeline_review(id,project_id,tenant_id,revision_id,target_type,author_user_id,title,status,created_at,updated_at) values ('review','historical-project','tenant','asset','ASSET','historical-author','Historical review','APPROVED',now(),now())");
        String review=jdbc.queryForObject("select row_to_json(r)::text from timeline_review r where id='review'",String.class);
        for(String job:new String[]{"pending","completed"}) {
            jdbc.update("insert into platform_job(id,job_type,aggregate_type,aggregate_id,tenant_id,project_id,status,payload_json,created_at) values (?,'MARKETPLACE_PREPARE','ASSET','asset',null,null,?,'{\"assetId\":\"asset\"}',now())",job,job.equals("pending")?"PENDING":"COMPLETED");
            jdbc.update("insert into platform_task(id,job_id,task_type,capability,status,created_at) values (?,?,'PACKAGE','PACKAGE',?,now())","task-"+job,job,job.equals("pending")?"PENDING":"COMPLETED");
        }
        retirePreparation();
        assertThat(jdbc.queryForObject("select admitted_at is null from marketplace_listing where id='listing'",Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("select legacy_snapshot->>'title' from marketplace_listing where id='listing'",String.class)).isEqualTo("Historical title");
        assertThat(jdbc.queryForObject("select legacy_snapshot->>'status' from marketplace_listing where id='listing'",String.class)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("select row_to_json(r)::text from timeline_review r where id='review'",String.class)).isEqualTo(review);
        assertThat(jdbc.queryForObject("select status from platform_job where id='pending'",String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select payload_json from platform_job where id='pending'",String.class)).isEqualTo("{\"assetId\":\"asset\"}");
        assertThat(jdbc.queryForObject("select error_message from platform_task where id='task-pending'",String.class)).contains("MARKETPLACE_OWNER_MIGRATION");
        assertThat(jdbc.queryForObject("select status from platform_job where id='completed'",String.class)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select count(*) from marketplace_review",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from outbox_events",Integer.class)).isZero();
    }

    @Test void retiredPendingEnvelopesAreExplicitlyDeadLetteredWithoutRewritingEvidence() throws Exception {
        retirePreparation();
        String payload="{\"envelopeVersion\":1,\"tenantId\":\"tenant\",\"eventType\":\"asset.published\",\"eventVersion\":1,\"aggregateType\":\"ASSET\",\"aggregateId\":\"asset\",\"payload\":{\"assetId\":\"asset\",\"assetVersion\":\"v1\",\"assetType\":\"MEDIA\",\"projectId\":\"project\",\"publishStatus\":\"PUBLISHED\"}}";
        for(String status:java.util.List.of("PENDING","FAILED","PROCESSING","PROCESSED"))
            jdbc.update("insert into outbox_events(id,aggregate_type,aggregate_id,event_type,event_version,payload,status,created_at,idempotency_key,locked_by,locked_at) values (?,'ASSET','asset','asset.published',1,?,?,now(),?,'old-claim',now())",status,payload,status,"key-"+status);
        retireEvents();
        for(String status:java.util.List.of("PENDING","FAILED","PROCESSING")) {
            var row=jdbc.queryForMap("select * from outbox_events where id=?",status);
            assertThat(row.get("status")).isEqualTo("DEAD_LETTER");assertThat(row.get("payload")).isEqualTo(payload);
            assertThat(row.get("event_version")).isEqualTo(1);assertThat(row.get("idempotency_key")).isEqualTo("key-"+status);
            assertThat(row.get("last_error_code")).isEqualTo("RETIRED_MARKETPLACE_EVENT_SCHEMA");assertThat(row.get("locked_by")).isNull();
        }
        assertThat(jdbc.queryForObject("select status from outbox_events where id='PROCESSED'",String.class)).isEqualTo("PROCESSED");
        assertThat(jdbc.queryForObject("select count(*) from outbox_events",Integer.class)).isEqualTo(4);
    }
}
