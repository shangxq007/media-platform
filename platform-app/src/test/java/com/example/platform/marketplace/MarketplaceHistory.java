package com.example.platform.marketplace;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.HexFormat;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Pre-consolidation examples only. The archived SQL has no access to live tables via search_path. */
abstract class MarketplaceHistory extends PostgresTestContainerSupport {
    private Connection connection;
    private String schema;
    JdbcTemplate jdbc;

    @BeforeEach
    final void startHistory() throws Exception {
        assertThat(PROVIDER.isIsolatedLocalResource()).isTrue();
        assertThat(PROVIDER.runId()).isEqualTo("pgsuite");
        schema = isolatedSchemaName();
        connection = openConnection();
        connection.setAutoCommit(false);
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        jdbc.execute("create schema " + schema);
        jdbc.execute("set local search_path to " + schema);
        assertThat(jdbc.queryForObject("select current_schema()", String.class)).isEqualTo(schema);
        run("tables.sql", "eaff083492e658ac3bd09499a6f7e62af3047ff806b5b066a0f05253c505613b");
    }

    @AfterEach
    final void rollbackHistory() throws Exception {
        if (connection != null) {
            try (var owned = connection) {
                owned.rollback();
            }
            try (var check = openConnection()) {
                var db = new JdbcTemplate(new SingleConnectionDataSource(check, true));
                assertThat(db.queryForObject("select to_regnamespace(?) is null", Boolean.class, schema)).isTrue();
            }
        }
    }

    // Exact V6 and V7 bytes at 05fd37819f44a75250982c07748352556bcd8425, outside db/migration.
    final void retirePreparation() throws Exception {
        run("owner.sql", "2a24de5f9c23797efba091433af3dc0e15e02d850fd0544f25af2ac5e3dd7a14");
    }

    final void retireEvents() throws Exception {
        run("event-retirement.sql", "f4a54fdb7c0b41fd557ca499506a54acb93a19572720289f2788d2db368eafa8");
    }

    private void run(String file, String digest) throws Exception {
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/marketplace-history/" + file))) {
            byte[] bytes = in.readAllBytes();
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).isEqualTo(digest);
            jdbc.execute(new String(bytes, StandardCharsets.UTF_8));
        }
    }
}
