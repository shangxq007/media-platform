package com.example.platform.ingest.preflight;

import static com.example.platform.ingest.preflight.ReportOnlyUploadFixture.mockProvider;
import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.ingest.contract.UploadPreflightDecision;
import com.example.platform.ingest.experimental.tika.TikaDetectorProvider;
import com.example.platform.ingest.experimental.tika.TikaExperimentalProperties;
import com.example.platform.ingest.preflight.ffprobe.FFprobeMediaMetadataProvider;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class UploadReportOnlyPreflightHookTest {

    @Test
    void productionPreflightHasNeitherUploadHookNorReportWriter() {
        for (String name : java.util.List.of("UploadReportOnlyPreflightHook",
                "persistence.writer.SafePreflightReportPersistenceWriter",
                "persistence.writer.SafePreflightReportRecordMapper")) {
            assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.ingest.preflight." + name));
        }
        assertFalse(java.util.Arrays.stream(
                com.example.platform.ingest.preflight.persistence.SafePreflightReportRecordRepository.class.getMethods())
                .anyMatch(method -> method.getName().equals("save")));
    }

    @Test
    void testDisabledByDefault() {
        TikaExperimentalProperties tikaProps = new TikaExperimentalProperties();
        tikaProps.setEnabled(true);
        TikaDetectorProvider tikaProvider = new TikaDetectorProvider(tikaProps);
        FFprobeMediaMetadataProvider ffprobeProvider = new FFprobeMediaMetadataProvider();
        IngestMetadataMerger merger = new IngestMetadataMerger(mockProvider(tikaProvider), mockProvider(ffprobeProvider));

        var hook = new ReportOnlyUploadFixture(merger, null, false);
        byte[] pngBytes = new byte[]{(byte)0x89, 0x50, 0x4E, 0x47};
        Optional<?> result = hook.maybeEvaluate(pngBytes, "test.png", "image/png");

        assertTrue(result.isEmpty());
    }

    @Test
    void testEnabledReportOnly() {
        TikaExperimentalProperties tikaProps = new TikaExperimentalProperties();
        tikaProps.setEnabled(true);
        TikaDetectorProvider tikaProvider = new TikaDetectorProvider(tikaProps);
        FFprobeMediaMetadataProvider ffprobeProvider = new FFprobeMediaMetadataProvider();
        IngestMetadataMerger merger = new IngestMetadataMerger(mockProvider(tikaProvider), mockProvider(ffprobeProvider));

        var hook = new ReportOnlyUploadFixture(merger, null, true);
        byte[] pngBytes = new byte[]{(byte)0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        var result = hook.maybeEvaluate(pngBytes, "test.png", "image/png");

        assertTrue(result.isPresent());
        assertNotEquals(UploadPreflightDecision.REJECT, result.get().decision());
    }

    @Test
    void testFailOpenOnError() {
        var hook = new ReportOnlyUploadFixture(null, null, true);
        var result = hook.maybeEvaluate(new byte[0], "test.txt", "text/plain");

        assertTrue(result.isEmpty());
    }
}
