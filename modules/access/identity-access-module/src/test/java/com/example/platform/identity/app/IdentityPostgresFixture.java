package com.example.platform.identity.app;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.sql.Connection;
import java.sql.SQLException;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** Exercise the migrated identity schema without replacing tables or clearing other rows. */
public abstract class IdentityPostgresFixture extends PostgresTestContainerSupport {
    private Connection connection;
    protected DSLContext dsl;

    @BeforeEach
    protected final void beginFixture() throws SQLException {
        connection = openConnection();
        connection.setAutoCommit(false);
        dsl = DSL.using(connection, SQLDialect.POSTGRES);
    }

    @AfterEach
    protected final void rollbackFixture() throws SQLException {
        if (connection == null) return;
        try (var owned = connection) {
            owned.rollback();
        }
    }
}
