package com.example.platform.render.app;

import com.example.platform.timeline.api.composition.TimelinePatches;
import com.example.platform.timeline.app.TimelinePatchService;
import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.timeline.app.TimelineCanonicalizer;
import com.example.platform.render.domain.interchange.TimelineExtensionsReader;
import com.fasterxml.jackson.databind.node.TextNode;
import com.example.platform.shared.test.FixturePath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimelinePatchServiceTest {

    private final TimelinePatchService patchService = new TimelinePatchService(
            new TimelineCanonicalizer());

    @Test
    void replaceSubtitleCueText() throws Exception {
        String base = loadSample();
        var result = patchService.applyPatch(base, List.of(
                new TimelinePatches.PatchOperation(
                        "replace",
                        "/composition/subtitleTracks/0/cues/0/text",
                        new TextNode("新标题"))));
        assertTrue(result.success());
        assertTrue(result.timelineJson().contains("新标题"));
        assertTrue(result.timelineJson().contains("\"revision\" : 43")
                || result.timelineJson().contains("\"revision\": 43"));
    }

    @Test
    void rejectsLegacyTracksJson() {
        String legacy = """
                {"id":"tl-legacy","tracks":[{"id":"t1","type":"VIDEO","clips":[]}]}
                """;
        var result = patchService.applyPatch(legacy, List.of(
                new TimelinePatches.PatchOperation(
                        "replace", "/name", new TextNode("x"))));
        assertFalse(result.success());
    }

    @Test
    void unsupportedExchangeInputCannotProduceAnEditOrAPlaceholder() {
        for (String input : List.of("AAF-PLACEHOLDER", "{\"slots\":[{\"duration\":4}]}",
                "<fcpxml/>", "TITLE: EDIT")) {
            var result = patchService.applyPatch(input, List.of());
            assertFalse(result.success());
            assertNull(result.timelineJson());
            assertTrue(result.appliedOps().isEmpty());
            assertFalse(result.errors().toString().contains("import_"));
        }
        for (String name : List.of("app.aaf.AafConversionService", "app.aaf.AafConversionWorkerProcessor",
                "domain.standards.AafTimelineAdapter", "domain.standards.EdlTimelineAdapter",
                "domain.standards.FcpXmlTimelineAdapter")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "com.example.platform.render." + name, false, getClass().getClassLoader()));
        }
    }

    private String loadSample() throws Exception {
        Path path = FixturePath.docsFixture("media-rendering/examples/timeline-v1-full-sample.json");
        return Files.readString(path);
    }
}
