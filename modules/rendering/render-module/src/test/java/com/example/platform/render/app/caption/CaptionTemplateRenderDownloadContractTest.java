package com.example.platform.render.app.caption;

import com.example.platform.render.domain.caption.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Output identity and redaction survive the removal of the old submission DTO. */
class CaptionTemplateRenderDownloadContractTest {
    private final CaptionTemplateRenderResult response = CaptionTemplateRenderResult.success(
            "rj-1", "prod-out-1", CaptionOutputProfileSpec.hd1080p());

    private String resultText() {
        try {
            return response.toString() + new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(response);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    @DisplayName("Success response exposes outputProductId")
    void successResponseExposesOutputProductId() {
        assertNotNull(response.outputProductId());
        assertEquals("prod-out-1", response.outputProductId());
    }

    @Test
    @DisplayName("Success response has ready=true")
    void successResponseReady() {
        assertTrue(response.ready());
        assertTrue(response.isSuccess());
        assertFalse(response.hasValidationErrors());
        assertEquals("READY", response.status());
    }

    @Test
    @DisplayName("Response does not expose raw download URL")
    void responseNoRawDownloadUrl() {
        String str = resultText();
        assertFalse(str.contains("signedUrl"));
        assertFalse(str.contains("downloadUrl"));
        assertFalse(str.contains("presign"));
    }

    @Test
    @DisplayName("Response does not expose storage internals")
    void responseNoStorageInternals() {
        String str = resultText();
        assertFalse(str.contains("bucket"));
        assertFalse(str.contains("objectKey"));
        assertFalse(str.contains("rootPath"));
        assertFalse(str.contains("relativePath"));
        assertFalse(str.contains("materializedPath"));
        assertFalse(str.contains("storageReferenceId"));
    }

    @Test
    @DisplayName("Response does not expose provider internals")
    void responseNoProviderInternals() {
        String str = resultText();
        assertFalse(str.contains("providerName"));
        assertFalse(str.contains("backendName"));
        assertFalse(str.contains("executionEnvironment"));
    }

    @Test
    @DisplayName("Response does not expose graph/plan/correlation IDs")
    void responseNoInternalIds() {
        String str = resultText();
        assertFalse(str.contains("renderCorrelationId"));
        assertFalse(str.contains("renderExecutionPlanId"));
        assertFalse(str.contains("artifactGraphId"));
        assertFalse(str.contains("capabilityGraphId"));
        assertFalse(str.contains("providerBindingPlanId"));
    }

    @Test
    @DisplayName("Validation failure response has safe error structure")
    void validationFailureSafe() {
        var response = CaptionTemplateRenderResult.validationFailed(List.of("Text must not be blank"));
        assertTrue(response.hasValidationErrors());
        assertFalse(response.isSuccess());
        assertFalse(response.ready());
        assertEquals("VALIDATION_FAILED", response.status());
        assertEquals(1, response.validationErrors().size());
        assertNull(response.outputProductId());
    }

    @Test
    @DisplayName("Failed response has safe structure")
    void failedResponseSafe() {
        var response = new CaptionTemplateRenderResult(null, null, "FAILED", false, null,
                List.of(), "Internal error", Map.of());
        assertFalse(response.isSuccess());

        assertFalse(response.ready());
        assertEquals("FAILED", response.status());
        assertNull(response.outputProductId());
    }

    @Test
    @DisplayName("Output identity does not grant download access")
    void v0OutputProductIdIsDownloadMechanism() {
        assertNotNull(response.outputProductId());
        assertFalse(resultText().contains("downloadAvailable"));
        assertFalse(resultText().contains("previewAvailable"));
    }
}
