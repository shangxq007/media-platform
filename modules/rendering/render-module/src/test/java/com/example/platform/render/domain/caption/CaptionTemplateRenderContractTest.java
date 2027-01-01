package com.example.platform.render.domain.caption;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for Caption Template Render MVP contract.
 * Proves: validation, safety, no provider/storage internals, contract shape.
 */
class CaptionTemplateRenderContractTest {

    private final CaptionTemplateRenderContractValidator validator = new CaptionTemplateRenderContractValidator();

    private void assertRejected(CaptionTemplateRenderRequest request, String reason) {
        var result = validator.validate(request);
        assertFalse(result.valid());
        assertEquals(List.of(reason), result.errors());
    }

    // --- Valid requests ---

    @Test
    @DisplayName("Valid minimal request passes validation")
    void validMinimalRequestPasses() {
        CaptionTemplateRenderRequest request = minimalRequest();
        CaptionTemplateValidationResult result = validator.validate(request);
        assertTrue(result.valid(), "Errors: " + result.errors());
    }

    @Test
    @DisplayName("Valid request with custom style passes")
    void validCustomStylePasses() {
        CaptionStyleSpec style = new CaptionStyleSpec(
                CaptionPlacement.TOP_CENTER,
                new FontStyleSpec("Liberation Sans", 700, "#FFFF00", "#000000", 3, "#00000080"),
                32, 3, 1.2, "center");
        CaptionTemplateSpec template = new CaptionTemplateSpec("tpl-1", "Yellow Bold", style);
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1", List.of(
                        new CaptionSegmentSpec(0, 2000, "Hello"),
                        new CaptionSegmentSpec(2000, 4000, "World")),
                template, CaptionOutputProfileSpec.hd720p(), Map.of());

        CaptionTemplateValidationResult result = validator.validate(request);
        assertTrue(result.valid(), "Errors: " + result.errors());
    }

    // --- Missing required fields ---

    @Test
    @DisplayName("Missing projectId fails")
    void missingProjectIdFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                null, "prod-1", List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "projectId is required");
    }

    @Test
    @DisplayName("Blank projectId fails")
    void blankProjectIdFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "  ", "prod-1", List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "projectId is required");
    }

    @Test
    @DisplayName("Missing sourceProductId fails")
    void missingSourceProductIdFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", null, List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "sourceProductId is required");
    }

    @Test
    @DisplayName("Empty caption segments fails")
    void emptySegmentsFail() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1", List.of(), minimalRequest().template(), null, Map.of());
        assertRejected(request, "At least one caption segment is required");
    }

    @Test
    @DisplayName("Null caption segments fails")
    void nullSegmentsFail() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1", null, minimalRequest().template(), null, Map.of());
        assertRejected(request, "At least one caption segment is required");
    }

    // --- Segment validation ---

    @Test
    @DisplayName("Negative startMs fails")
    void negativeStartMsFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(-1, 1000, "Hi")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: startMs must be >= 0");
    }

    @Test
    @DisplayName("endMs <= startMs fails")
    void endBeforeStartFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(1000, 1000, "Hi")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: endMs must be > startMs");
    }

    @Test
    @DisplayName("Blank caption text fails")
    void blankTextFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "  ")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: text must not be blank");
    }

    @Test
    @DisplayName("Too many segments fails")
    void tooManySegmentsFail() {
        List<CaptionSegmentSpec> segments = new java.util.ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            segments.add(new CaptionSegmentSpec(i * 100, (i + 1) * 100, "Text " + i));
        }
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1", segments, minimalRequest().template(), null, Map.of());
        assertRejected(request, "Too many segments: 1001 (max 1000)");
    }

    @Test
    @DisplayName("Too long text fails")
    void tooLongTextFails() {
        String longText = "A".repeat(10001);
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, longText)),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: text too long (10001 max 10000)");
    }

    // --- Injection/safety validation ---

    @Test
    @DisplayName("Script tag in text fails")
    void scriptTagFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "<script>alert(1)</script>")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: script tags not allowed");
    }

    @Test
    @DisplayName("ASS override injection in text fails")
    void assOverrideFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hello {\\b1}world")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: ASS override codes not allowed in text");
    }

    @Test
    @DisplayName("Local path in text fails")
    void localPathInTextFails() {
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "See /tmp/secret.txt")),
                minimalRequest().template(), null, Map.of());
        assertRejected(request, "Segment[0]: local paths not allowed in text");
    }

    // --- Style validation ---

    @Test
    @DisplayName("Disallowed font family fails")
    void disallowedFontFails() {
        CaptionStyleSpec style = new CaptionStyleSpec(
                CaptionPlacement.BOTTOM_CENTER,
                new FontStyleSpec("EvilFont", 400, "#FFFFFF", "#000000", 2, null),
                24, 2, 1.4, "center");
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                new CaptionTemplateSpec(null, "test", style), null, Map.of());
        assertRejected(request, "Font family not allowed: EvilFont");
    }

    @Test
    @DisplayName("Invalid color fails")
    void invalidColorFails() {
        CaptionStyleSpec style = new CaptionStyleSpec(
                CaptionPlacement.BOTTOM_CENTER,
                new FontStyleSpec("DejaVu Sans", 400, "not-a-color", "#000000", 2, null),
                24, 2, 1.4, "center");
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                new CaptionTemplateSpec(null, "test", style), null, Map.of());
        assertRejected(request, "Invalid font color: not-a-color");
    }

    @Test
    @DisplayName("Oversized font fails")
    void oversizedFontFails() {
        CaptionStyleSpec style = new CaptionStyleSpec(
                CaptionPlacement.BOTTOM_CENTER, new FontStyleSpec("DejaVu Sans", 400, "#FFFFFF", "#000000", 2, null),
                300, 2, 1.4, "center");
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                new CaptionTemplateSpec(null, "test", style), null, Map.of());
        assertRejected(request, "Font size out of range (8-200)");
    }

    @Test
    @DisplayName("Missing font family fails closed (no invented default)")
    void missingFontFamilyFailsClosed() {
        // ROADMAP_19 FINAL TIMELINE AUTHORITY CANONICALIZATION:
        // a style with no explicit font family must be rejected — never
        // silently defaulted to an invented platform font.
        CaptionStyleSpec style = new CaptionStyleSpec(
                CaptionPlacement.BOTTOM_CENTER,
                new FontStyleSpec(null, 400, "#FFFFFF", "#000000", 2, null),
                24, 2, 1.4, "center");
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                new CaptionTemplateSpec(null, "test", style), null, Map.of());
        CaptionTemplateValidationResult result = validator.validate(request);
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("Font family is required")),
                "Expected explicit font-family requirement, got: " + result.errors());
    }

    @Test
    @DisplayName("Request without template style fails closed (no implicit default)")
    void missingTemplateFailsClosed() {
        // ROADMAP_19 FINAL TIMELINE AUTHORITY CANONICALIZATION:
        // a request with no template style must be rejected at the contract
        // boundary — the render projection cannot invent a font.
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                null, null, Map.of());
        CaptionTemplateValidationResult result = validator.validate(request);
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("explicit font family")),
                "Expected explicit template-style requirement, got: " + result.errors());
    }

    @Test
    @DisplayName("Unsupported output container fails")
    void unsupportedContainerFails() {
        CaptionOutputProfileSpec profile = new CaptionOutputProfileSpec(1920, 1080, 30, "avi");
        CaptionTemplateRenderRequest request = new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 1000, "Hi")),
                minimalRequest().template(), profile, Map.of());
        assertRejected(request, "Unsupported container: avi");
    }

    @Test
    void nullFontIsRejectedByBothBoundaries() {
        var style = new CaptionStyleSpec(CaptionPlacement.CENTER, null, 24, 2, 1.4, "center");
        var request = new CaptionTemplateRenderRequest("p", "s", minimalRequest().captionSegments(),
                new CaptionTemplateSpec(null, "inline", style), null, Map.of());
        assertRejected(request, "Font family is required; no implicit font default");
        assertThrows(IllegalArgumentException.class, () -> new CaptionTemplateTimelineAdapter().adapt(request));
    }

    @Test
    void nullCaptionAndMissingPlacementAreReportedInsteadOfDereferenced() {
        var template = minimalRequest().template();
        assertRejected(new CaptionTemplateRenderRequest("p", "s", java.util.Collections.singletonList(null),
                template, null, Map.of()), "Segment[0]: caption is required");
        var style = new CaptionStyleSpec(null, template.style().font(), 24, 2, 1.4, "center");
        assertRejected(new CaptionTemplateRenderRequest("p", "s", minimalRequest().captionSegments(),
                new CaptionTemplateSpec(null, "inline", style), null, Map.of()), "Caption placement is required");
    }

    @Test
    void nonFiniteOrUnrepresentableRatesNeverReachProjection() {
        var base = minimalRequest();
        for (double rate : new double[]{Double.NaN, Double.POSITIVE_INFINITY, 0, -1, 1e-22}) {
            var request = new CaptionTemplateRenderRequest("p", "s", base.captionSegments(), base.template(),
                    new CaptionOutputProfileSpec(1920, 1080, rate, "mp4"), Map.of());
            assertRejected(request, "FPS must be positive and representable");
            if (rate == 1e-22) {
                assertThrows(ArithmeticException.class, () -> new CaptionTemplateTimelineAdapter().adapt(request));
            } else {
                assertThrows(IllegalArgumentException.class, () -> new CaptionTemplateTimelineAdapter().adapt(request));
            }
        }
    }

    // --- Contract safety ---

    @Test
    @DisplayName("Request does not expose provider/backend/storage internals")
    void requestNoInternals() {
        CaptionTemplateRenderRequest request = minimalRequest();
        String str = request.toString();
        assertFalse(str.contains("bucket"));
        assertFalse(str.contains("objectKey"));
        assertFalse(str.contains("rootPath"));
        assertFalse(str.contains("signedUrl"));
        assertFalse(str.contains("materializedPath"));
        assertFalse(str.contains("providerName"));
        assertFalse(str.contains("backendName"));
    }

    @Test
    @DisplayName("Result does not expose provider/storage internals")
    void resultNoInternals() {
        CaptionTemplateRenderResult result = CaptionTemplateRenderResult.success(
                "rj-1", "prod-1", CaptionOutputProfileSpec.hd1080p());
        String str = result.toString();
        assertFalse(str.contains("bucket"));
        assertFalse(str.contains("objectKey"));
        assertFalse(str.contains("signedUrl"));
        assertFalse(str.contains("providerName"));
    }

    @Test
    @DisplayName("Contract does not reference Remotion execution classes")
    void contractNoRemotionExecution() {
        CaptionTemplateRenderRequest request = minimalRequest();
        assertNotNull(request);
        for (var component : request.getClass().getRecordComponents()) {
            assertFalse(component.getGenericType().getTypeName().toLowerCase(java.util.Locale.ROOT).contains("remotion"));
        }
    }

    @Test
    @DisplayName("Contract does not allow provider selection")
    void contractNoProviderSelection() {
        // CaptionTemplateRenderRequest has no providerName field
        CaptionTemplateRenderRequest request = minimalRequest();
        assertEquals(List.of("projectId", "sourceProductId", "captionSegments", "template",
                "outputProfile", "safeMetadata"), java.util.Arrays.stream(request.getClass().getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList());
        assertNotNull(request.projectId());
        assertNotNull(request.sourceProductId());
    }

    @Test
    @DisplayName("Default output profile is 1080p MP4")
    void defaultOutputProfile() {
        CaptionOutputProfileSpec profile = CaptionOutputProfileSpec.hd1080p();
        assertEquals(1920, profile.width());
        assertEquals(1080, profile.height());
        assertEquals(30.0, profile.fps());
        assertEquals("mp4", profile.container());
    }

    @Test
    @DisplayName("Default template carries NO invented font family")
    void defaultTemplate() {
        // ROADMAP_19 FINAL TIMELINE AUTHORITY CANONICALIZATION:
        // the default style must NOT invent a platform font — family stays
        // null so consumers without explicit selection fail closed.
        CaptionTemplateSpec template = CaptionTemplateSpec.defaults();
        assertNull(template.templateId());
        assertEquals(CaptionPlacement.BOTTOM_CENTER, template.style().placement());
        assertNull(template.style().font().family(),
                "default style must not invent a font family");
    }

    @Test
    @DisplayName("Validation result is safe structured")
    void validationResultSafe() {
        CaptionTemplateValidationResult result = validator.validate(null);
        assertFalse(result.valid());
        assertFalse(result.errors().isEmpty());
    }

    // --- Helpers ---

    private CaptionTemplateRenderRequest minimalRequest() {
        return new CaptionTemplateRenderRequest(
                "proj-1", "prod-1",
                List.of(new CaptionSegmentSpec(0, 3000, "Hello World")),
                new CaptionTemplateSpec(null, "inline",
                        new CaptionStyleSpec(CaptionPlacement.BOTTOM_CENTER,
                                new FontStyleSpec("DejaVu Sans", 400, "#FFFFFF", "#000000", 2, null),
                                24, 2, 1.4, "center")),
                null, Map.of());
    }
}
