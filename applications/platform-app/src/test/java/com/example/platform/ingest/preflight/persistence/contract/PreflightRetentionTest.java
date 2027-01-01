package com.example.platform.ingest.preflight.persistence.contract;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.ingest.preflight.persistence.SafePreflightReportRecordRepository;
import com.example.platform.ingest.preflight.persistence.retention.*;
import org.junit.jupiter.api.Test;

class PreflightRetentionTest {
    @Test
    void disabledOrUnsafeConfigurationCannotReadCandidateMetadata() {
        var repository = mock(SafePreflightReportRecordRepository.class);
        var settings = new SafePreflightPersistenceContractProperties();
        var service = new SafePreflightReportRetentionDryRunService(repository, settings,
                new SafePreflightPersistenceContractValidator());
        var strategy = SafePreflightReportRetentionDryRunStrategy.PHYSICAL_DELETE_CANDIDATE;
        var disabled = service.executeDryRun("t", "p", 10, strategy);
        assertFalse(disabled.safetyChecksPassed());
        assertEquals(SafePreflightReportRetentionDryRunOutcome.SKIPPED_DISABLED, disabled.outcome());
        assertEquals("DISABLED", disabled.mode());
        settings.setMode(SafePreflightPersistenceMode.DEV_PREVIEW_EPHEMERAL_ONLY);
        settings.setAllowRawMetadata(true);
        assertEquals(SafePreflightReportRetentionDryRunOutcome.SKIPPED_INVALID_CONFIG,
                service.executeDryRun("t", "p", 10, strategy).outcome());
        settings.setAllowRawMetadata(false);
        assertFalse(service.executeDryRun("t", " ", 10, strategy).safetyChecksPassed());
        assertFalse(service.executeDryRun("t", "p", 1001, strategy).safetyChecksPassed());
        verifyNoInteractions(repository);
    }
}
