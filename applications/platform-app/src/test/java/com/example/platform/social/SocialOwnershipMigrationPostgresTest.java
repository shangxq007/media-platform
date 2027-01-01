package com.example.platform.social;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

public class SocialOwnershipMigrationPostgresTest extends PostgresTestContainerSupport {
    private static final String[] STATES = {"DRAFT", "SCHEDULED", "PUBLISHED", "PUBLISHING", "FAILED"};
    private static final String HISTORY = "SELECT id,status,retry_count,platform_post_id,error_code,error_message,"
            + "publication_attempt_id,dispatch_started_at,attempt_credential_revision FROM ";

    /** Runs before the general bootstrap upgrades this selector's class-owned database. */
    public static void upgrade(com.example.platform.shared.test.TestDatabaseConnectionProvider provider) {
        assertThat(provider.isIsolatedLocalResource()).isTrue();
        assertThat(provider.runId()).isEqualTo("pgsuite");
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(provider.jdbcUrl(), provider.username(), provider.secret()));
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.flyway_schema_history') IS NULL", Boolean.class)).isTrue();
        var config = Flyway.configure().dataSource(provider.jdbcUrl(), provider.username(), provider.secret())
                .defaultSchema("public").locations("classpath:db/migration").validateMigrationNaming(true);
        assertThat(config.target("1").load().migrate().migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT checksum FROM public.flyway_schema_history WHERE version='1' AND success",
                Integer.class)).isEqualTo(-1975529748);
        for (String status : STATES) {
            jdbc.update("INSERT INTO public.social_post(id,tenant_id,user_id,platform_type,status,retry_count,"
                    + "platform_post_id,error_code,error_message) VALUES (?,'tenant','actor','TWITTER',?,3,"
                    + "'legacy-result','legacy-code','legacy-message')", status, status);
        }
        jdbc.update("INSERT INTO public.social_connected_platform(id,tenant_id,user_id,platform_type,access_token_encrypted,"
                + "refresh_token_encrypted,token_expires_at) VALUES ('legacy','tenant','actor','TWITTER',?,?,?)",
                "fixture-encrypted-A", "fixture-refresh-A", java.time.LocalDateTime.of(2030,1,1,0,0));
        var rows = jdbc.queryForList(HISTORY + "public.social_post ORDER BY id");
        assertThat(rows).hasSize(STATES.length);
        assertThat(config.target("2").load().migrate().migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.social_post') IS NULL", Boolean.class)).isTrue();
        assertThat(jdbc.queryForList(HISTORY + "publication.social_post ORDER BY id")).isEqualTo(rows);
        var latest = config.target(org.flywaydb.core.api.MigrationVersion.LATEST).load();
        assertThat(latest.migrate().success).isTrue();
        latest.validate();
        assertThat(jdbc.queryForList(HISTORY + "publication.social_post ORDER BY id")).isEqualTo(rows);
        assertThat(latest.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList(HISTORY + "publication.social_post ORDER BY id")).isEqualTo(rows);
    }

    @Test void deliveredSchemaUpgradesWithoutLosingHistoricalRowsOrRetryEvidence() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl(), username(), password()));
        var config = Flyway.configure().dataSource(jdbcUrl(), username(), password()).defaultSchema("public")
                .locations("classpath:db/migration");
        var posts = new com.example.platform.social.infrastructure.persistence.SocialPostRepository(jdbc);
        var rows = jdbc.queryForList(HISTORY + "publication.social_post ORDER BY id");
        assertThat(rows).hasSize(5);
        com.example.platform.shared.web.TenantContext.set("tenant");
        try {
            for (String status : STATES) {
                var row = jdbc.queryForMap(HISTORY + "publication.social_post WHERE id=?", status);
                assertThat(row).containsEntry("retry_count",3).containsEntry("platform_post_id","legacy-result")
                        .containsEntry("publication_attempt_id",null).containsEntry("error_code","legacy-code")
                        .containsEntry("error_message","legacy-message").containsEntry("status", status);
                boolean uncertain = status.equals("FAILED") || status.equals("PUBLISHING");
                assertThat(posts.findById(status).orElseThrow().status().name()).isEqualTo(uncertain ? "UNRESOLVED" : status);
                if (uncertain) {
                    var now = java.time.Instant.now();
                    assertThat(posts.claim("tenant", "actor", status, "retry",
                            com.example.platform.social.domain.PostStatus.FAILED, now)).isEmpty();
                    assertThat(posts.cancel("tenant", "actor", status, now)).isFalse();
                    assertThat(posts.schedule("tenant", "actor", status, now, now)).isFalse();
                    assertThat(posts.delete("tenant", "actor", status)).isFalse();
                }
            }
        } finally {
            com.example.platform.shared.web.TenantContext.clear();
        }
        assertThat(jdbc.queryForList(HISTORY + "publication.social_post ORDER BY id")).isEqualTo(rows);
        assertThat(config.load().validateWithResult().validationSuccessful).isTrue();
        assertThat(jdbc.queryForObject("SELECT credential_revision FROM publication.social_connected_platform WHERE id='legacy'",Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication.social_post WHERE attempt_credential_revision IS NOT NULL",Integer.class)).isZero();
        jdbc.update("UPDATE publication.social_connected_platform SET credential_revision=99 WHERE id='legacy'");
        assertThat(jdbc.queryForObject("SELECT credential_revision FROM publication.social_connected_platform WHERE id='legacy'",Long.class)).isEqualTo(1L);
        jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=?,credential_revision=1 WHERE id='legacy'", "fixture-encrypted-B");
        assertThat(jdbc.queryForObject("SELECT credential_revision FROM publication.social_connected_platform WHERE id='legacy'",Long.class)).isEqualTo(2L);
        jdbc.update("UPDATE publication.social_connected_platform SET access_token_encrypted=? WHERE id='legacy'", "fixture-encrypted-B");
        assertThat(jdbc.queryForObject("SELECT credential_revision FROM publication.social_connected_platform WHERE id='legacy'",Long.class)).isEqualTo(2L);
        assertThat(config.load().validateWithResult().validationSuccessful).isTrue();
    }
}
