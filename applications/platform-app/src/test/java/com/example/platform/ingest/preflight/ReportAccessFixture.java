package com.example.platform.ingest.preflight;

import com.example.platform.ingest.preflight.persistence.SafePreflightReportRecordRepository;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;

/** Observe the real repository inside Ingest. A denied HTTP request must not reach it. */
@org.springframework.modulith.NamedInterface("report-tests")
public abstract class ReportAccessFixture extends PostgresTestContainerSupport {
    @MockitoSpyBean
    private SafePreflightReportRecordRepository reports;

    protected final void startObservingReports() {
        clearInvocations(reports);
    }

    protected final void assertReportsUntouched() {
        verifyNoInteractions(reports);
    }
}
