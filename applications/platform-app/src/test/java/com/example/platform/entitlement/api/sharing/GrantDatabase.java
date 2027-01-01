package com.example.platform.entitlement.api.sharing;

import com.example.platform.entitlement.sharing.SharedResourceJdbcRepository;
import java.time.Clock;
import org.springframework.jdbc.core.JdbcTemplate;

public final class GrantDatabase {
    private GrantDatabase() {}
    public static GrantLedger open(JdbcTemplate jdbc, Clock clock) {
        return new SharedResourceJdbcRepository(jdbc, clock);
    }
}
