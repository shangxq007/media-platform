package com.example.platform.entitlement.app;

import com.example.platform.entitlement.domain.QuotaUsageCommand;
import com.example.platform.entitlement.domain.QuotaUsageQuery;
import com.example.platform.entitlement.domain.QuotaUsageResult;
import com.example.platform.entitlement.infrastructure.QuotaUsageJdbcRepository;
import com.example.platform.entitlement.api.commercial.CommercialDecisionReason;
import com.example.platform.shared.commercial.CommercialEvidenceRef;
import com.example.platform.entitlement.api.commercial.QuotaDecision;
import java.util.List;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Sole logical writer and decision boundary for canonical quota usage. */
@Service
public class QuotaUsageAuthority {

    public static final String AUTHORITY_VERSION = "quota-usage-v1";

    private final QuotaUsageJdbcRepository repository;

    public QuotaUsageAuthority(QuotaUsageJdbcRepository repository) {
        this.repository = repository;
    }

    /** Consumption and immutable operation audit execute in one proxy-owned transaction. */
    @Transactional
    public QuotaUsageResult execute(QuotaUsageCommand command) {
        return repository.apply(command);
    }

    /** Read-only replay check. The final mutation still goes through execute. */
    @Transactional(readOnly = true)
    public boolean alreadyApplied(QuotaUsageCommand command) {
        return repository.alreadyApplied(command);
    }

    @Transactional(readOnly = true)
    public BigDecimal currentUsage(QuotaUsageQuery query) {
        return repository.currentUsage(query);
    }

    @Transactional(readOnly = true)
    public QuotaDecision decide(QuotaUsageQuery query) {
        BigDecimal used = repository.currentUsage(query);
        boolean allowed = used.compareTo(query.limitUnits()) <= 0
                && query.requestedUnits().compareTo(query.limitUnits().subtract(used)) <= 0;
        String evidenceId = String.join(":",
                query.principal().tenantId(),
                query.principal().principalType().name(),
                query.principal().principalId(),
                query.quotaKey(),
                query.periodStart().toString(),
                query.periodEnd().toString());
        return new QuotaDecision(
                query.principal(),
                query.quotaKey(),
                query.requestedUnits(),
                query.limitUnits(),
                used,
                allowed,
                allowed ? CommercialDecisionReason.ALLOWED : CommercialDecisionReason.QUOTA_EXCEEDED,
                List.of(new CommercialEvidenceRef(
                        "QuotaUsageAuthority", "QUOTA_USAGE_PERIOD", evidenceId)),
                AUTHORITY_VERSION,
                query.traceId(),
                query.decidedAt());
    }
}
