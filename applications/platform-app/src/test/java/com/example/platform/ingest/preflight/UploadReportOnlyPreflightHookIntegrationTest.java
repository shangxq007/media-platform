package com.example.platform.ingest.preflight;

import static com.example.platform.ingest.preflight.ReportOnlyUploadFixture.mockProvider;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.ingest.contract.*;
import com.example.platform.ingest.experimental.tika.TikaDetectorProvider;
import com.example.platform.ingest.experimental.tika.TikaExperimentalProperties;
import com.example.platform.ingest.preflight.ffprobe.FFprobeMediaMetadataProvider;
import com.example.platform.ingest.preflight.policy.PreflightPolicyEvaluationInput;
import com.example.platform.ingest.preflight.policy.ReportOnlyPreflightPolicyEvaluator;
import org.junit.jupiter.api.Test;

class UploadReportOnlyPreflightHookIntegrationTest {

    @Test
    void testHookDisabledEvaluatorNotInvoked() {
        var hook = createHook(false);
        byte[] pngBytes = new byte[]{(byte)0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        var result = hook.maybeEvaluate(pngBytes, "test.png", "image/png");
        assertTrue(result.isEmpty());
        verifyNoInteractions(hook.evaluator());
    }

    @Test
    void testHookEnabledEvaluatorInvoked() {
        var hook = createHook(true);
        byte[] pngBytes = new byte[]{(byte)0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        var result = hook.maybeEvaluate(pngBytes, "test.png", "image/png");
        assertTrue(result.isPresent());
        verify(hook.evaluator()).evaluateReportOnly(any(PreflightPolicyEvaluationInput.class));
        assertNotEquals(UploadPreflightDecision.REJECT, result.get().decision());
    }

    @Test
    void testNoRejectionFromPolicyEvaluator() {
        var hook = createHook(true);
        byte[] pngBytes = new byte[]{(byte)0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        var result = hook.maybeEvaluate(pngBytes, "test.txt", "text/plain");
        assertTrue(result.isPresent());
        verify(hook.evaluator()).evaluateReportOnly(any(PreflightPolicyEvaluationInput.class));
        assertNotEquals(UploadPreflightDecision.REJECT, result.get().decision());
    }

    @Test
    void testFailOpenOnError() {
        var hook = new ReportOnlyUploadFixture(null, null, true);
        var result = hook.maybeEvaluate(new byte[0], "test.txt", "text/plain");
        assertTrue(result.isEmpty());
    }

    private ReportOnlyUploadFixture createHook(boolean hookEnabled) {
        TikaExperimentalProperties tikaProps = new TikaExperimentalProperties();
        tikaProps.setEnabled(true);
        TikaDetectorProvider tikaProvider = new TikaDetectorProvider(tikaProps);
        FFprobeMediaMetadataProvider ffprobeProvider = new FFprobeMediaMetadataProvider();
        IngestMetadataMerger merger = new IngestMetadataMerger(mockProvider(tikaProvider), mockProvider(ffprobeProvider));
        return new ReportOnlyUploadFixture(merger, spy(new ReportOnlyPreflightPolicyEvaluator()), hookEnabled);
    }
}
