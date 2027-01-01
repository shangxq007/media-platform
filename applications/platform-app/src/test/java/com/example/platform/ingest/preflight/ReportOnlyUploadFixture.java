package com.example.platform.ingest.preflight;

import com.example.platform.ingest.contract.UploadPreflightResult;
import com.example.platform.ingest.preflight.policy.PreflightPolicyEvaluationInput;
import com.example.platform.ingest.preflight.policy.ReportOnlyPreflightPolicyEvaluator;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;

import static org.mockito.Mockito.*;

/** Historical report-only cases against the detectors and evaluator. No upload or writer. */
record ReportOnlyUploadFixture(IngestMetadataMerger merger, ReportOnlyPreflightPolicyEvaluator evaluator,
                               boolean enabled) {
    @SuppressWarnings("unchecked")
    static <T> ObjectProvider<T> mockProvider(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    Optional<UploadPreflightResult> maybeEvaluate(byte[] bytes, String name, String mime) {
        if (!enabled || merger == null) return Optional.empty();
        var result = merger.evaluate(bytes, name, mime, null);
        if (evaluator != null) {
            var report = SafePreflightReportMapper.fromPreflightResult(result);
            evaluator.evaluateReportOnly(PreflightPolicyEvaluationInput.fromSafeReport(report));
        }
        return Optional.of(result);
    }
}
