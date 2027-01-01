package com.example.platform.entitlement.app;

import com.example.platform.entitlement.infrastructure.QuotaUsageJdbcRepository;
import org.springframework.jdbc.core.JdbcTemplate;

public final class QuotaFixture {
    private QuotaFixture() {}
    public static QuotaConsumptionApplicationService usage(JdbcTemplate jdbc) {
        return new QuotaConsumptionApplicationService(new QuotaPolicyService(),
                new QuotaUsageAuthority(new QuotaUsageJdbcRepository(jdbc)));
    }
}
