package com.example.platform.ingest.preflight.persistence.retention;

import com.example.platform.ingest.preflight.persistence.contract.SafePreflightPersistenceAccessScope;
import com.example.platform.ingest.preflight.persistence.contract.SafePreflightPersistenceContractProperties;
import com.example.platform.ingest.preflight.persistence.contract.SafePreflightPersistenceContractValidator;
import com.example.platform.ingest.preflight.persistence.SafePreflightReportRecordRepository;
import com.example.platform.ingest.preflight.persistence.contract.SafePreflightPersistenceMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class SafePreflightReportRetentionDryRunService {

    private static final int MAX_BATCH_LIMIT = 1000;
    private static final int MAX_RETENTION_DAYS = 7;

    private final SafePreflightReportRecordRepository repository;

    private final SafePreflightPersistenceContractProperties config;
    private final SafePreflightPersistenceContractValidator validator;

    public SafePreflightReportRetentionDryRunService(SafePreflightReportRecordRepository repository,
            SafePreflightPersistenceContractProperties config, SafePreflightPersistenceContractValidator validator) {
        this.repository = repository;
        this.config = config;
        this.validator = validator;
    }

    public SafePreflightReportRetentionDryRunResponse executeDryRun(String tenantId, String projectId,
                                                                      int batchLimit,
                                                                      SafePreflightReportRetentionDryRunStrategy strategy) {
        Instant now = Instant.now();
        List<SafePreflightReportRetentionSafetyCheck> safetyChecks = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        boolean enabled = config.getMode() == SafePreflightPersistenceMode.DEV_PREVIEW_EPHEMERAL_ONLY;
        safetyChecks.add(new SafePreflightReportRetentionSafetyCheck("modeIsDevPreviewEphemeralOnly", enabled,
                "Requires temporary development storage"));
        safetyChecks.add(new SafePreflightReportRetentionSafetyCheck("accessScopeIsDevOnly",
                config.getAccessScope() == SafePreflightPersistenceAccessScope.DEV_ONLY, "Requires DEV_ONLY"));
        safetyChecks.add(new SafePreflightReportRetentionSafetyCheck("retentionDaysMaxWithinLimit",
                config.getRetentionDays() >= 1 && config.getRetentionDays() <= MAX_RETENTION_DAYS, "Retention must be 1-7 days"));
        safetyChecks.add(new SafePreflightReportRetentionSafetyCheck("batchLimitWithinLimit",
                batchLimit >= 1 && batchLimit <= MAX_BATCH_LIMIT, "Batch limit must be 1-1000"));
        safetyChecks.add(new SafePreflightReportRetentionSafetyCheck("tenantProjectScopePresent",
                tenantId != null && !tenantId.isBlank() && projectId != null && !projectId.isBlank(), "Requires project scope"));
        safetyChecks.add(new SafePreflightReportRetentionSafetyCheck("validPersistenceContract",
                validator.isValid(config), "Requires valid persistence settings"));
        if (safetyChecks.stream().anyMatch(check -> !check.passed())) {
            var outcome = config.getMode() == SafePreflightPersistenceMode.DISABLED
                    ? SafePreflightReportRetentionDryRunOutcome.SKIPPED_DISABLED
                    : SafePreflightReportRetentionDryRunOutcome.SKIPPED_INVALID_CONFIG;
            return buildResponse(tenantId, projectId, strategy, now, batchLimit, 0, 0, 0, 0, null, null,
                    false, safetyChecks, outcome, warnings);
        }

        try {
            var eligible = repository.expiredReports(tenantId, projectId, now);
            long eligibleCount = eligible.count();
            int wouldProcess = (int) Math.min(eligibleCount, batchLimit);

            int wouldDelete = 0;
            int wouldMarkExpired = 0;

            if (strategy == SafePreflightReportRetentionDryRunStrategy.PHYSICAL_DELETE_CANDIDATE) {
                wouldDelete = wouldProcess;
            } else if (strategy == SafePreflightReportRetentionDryRunStrategy.MARK_EXPIRED_CANDIDATE) {
                wouldMarkExpired = wouldProcess;
            }

            return buildResponse(tenantId, projectId, strategy, now, batchLimit, eligibleCount, wouldProcess, wouldDelete, wouldMarkExpired,
                eligible.oldest(), eligible.newest(), true, safetyChecks, SafePreflightReportRetentionDryRunOutcome.DRY_RUN_COMPLETE, warnings);

        } catch (Exception e) {
            warnings.add("Repository query failed");
            return buildResponse(tenantId, projectId, strategy, now, batchLimit, 0, 0, 0, 0, null, null,
                false, safetyChecks, SafePreflightReportRetentionDryRunOutcome.FAILED_SAFE, warnings);
        }
    }

    private SafePreflightReportRetentionDryRunResponse buildResponse(
            String tenantId, String projectId, SafePreflightReportRetentionDryRunStrategy strategy,
            Instant now, int batchLimit, long eligibleCount, int wouldProcess, int wouldDelete, int wouldMarkExpired,
            Instant oldestExpired, Instant newestExpired, boolean safetyChecksPassed,
            List<SafePreflightReportRetentionSafetyCheck> safetyChecks,
            SafePreflightReportRetentionDryRunOutcome outcome, List<String> warnings) {

        return new SafePreflightReportRetentionDryRunResponse(
            tenantId, projectId, String.valueOf(config.getMode()), String.valueOf(config.getAccessScope()),
            strategy, now, MAX_RETENTION_DAYS, batchLimit, MAX_BATCH_LIMIT,
            eligibleCount, wouldProcess, wouldDelete, wouldMarkExpired,
            oldestExpired, newestExpired, safetyChecksPassed, safetyChecks, outcome, warnings
        );
    }
}
