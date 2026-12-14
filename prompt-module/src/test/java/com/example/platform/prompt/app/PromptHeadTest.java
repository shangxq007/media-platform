package com.example.platform.prompt.app;

import com.example.platform.prompt.domain.PromptTemplateVersion;
import com.example.platform.shared.web.PlatformException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PromptHeadTest {
    private final PromptTemplateService catalog = new PromptTemplateService(null);
    private final String id = catalog.createTemplate("Local", null, "general", List.of(), "owner", "1").templateId();
    private static final OffsetDateTime TIME = OffsetDateTime.parse("2026-12-14T00:00:00Z");

    private PromptTemplateVersion write(String text) {
        return catalog.createVersion(id, text, null, null, "editor", catalog.snapshot(id).revision());
    }

    private PromptTemplateVersion restored(PromptTemplateVersion v, String parent, OffsetDateTime time) {
        return new PromptTemplateVersion(v.versionId(), id, v.promptVersion(), v.templateBody(),
                v.variableSchemaJson(), v.changelog(), v.createdBy(), time, v.checksum(), parent, false);
    }

    private void conflict(Runnable action) {
        assertEquals(409, assertThrows(PlatformException.class, action::run).getErrorCode().status());
    }

    @ParameterizedTest
    @ValueSource(ints = {34, 36})
    void occupiedSuccessorIsNeverAdoptedOrSkipped(int patch) {
        for (int i = 0; i < patch; i++) write("prior " + i);
        var current = write("Body-version");
        var accepted = catalog.getTemplate(id);
        var unused = write("Body-pointer");
        var history = catalog.listVersions(id);
        var reader = new PromptTemplateService(null);
        reader.restoreCatalogEntry(accepted, history);
        assertEquals("1.0." + patch, reader.getCurrentVersion(id).promptVersion());
        assertEquals("Body-version", reader.render(id, null, Map.of(), true).renderedPrompt());
        assertEquals("Body-pointer", reader.render(id, unused.promptVersion(), Map.of(), true).renderedPrompt());
        conflict(() -> reader.createVersion(id, "next", null, null, "another", reader.snapshot(id).revision()));
        assertEquals(current, reader.getCurrentVersion(id));
        assertEquals(history, reader.listVersions(id));
        var other = reader.createTemplate("Other", null, null, List.of(), "another", "1");
        var first = reader.createVersion(other.templateId(), "independent", null, null, "another", reader.snapshot(other.templateId()).revision());
        assertNotEquals(unused.versionId(), first.versionId());
        assertEquals(unused, reader.getVersion(unused.versionId()));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 1})
    void parentageIsIndependentOfClockAndPresentationOrder(int milliseconds) {
        for (int i = 0; i < 27; i++) write("history " + i);
        var parent = write("secret: synthetic marker");
        var head = write("Body-append");
        var history = new ArrayList<>(catalog.listVersions(id));
        history.set(27, restored(parent, parent.previousVersion(), TIME));
        history.set(28, restored(head, parent.promptVersion(), TIME.plusNanos(milliseconds * 1_000_000L)));
        if (milliseconds <= 0) Collections.swap(history, 27, 28);
        catalog.restoreCatalogEntry(catalog.getTemplate(id), history);
        assertEquals("Body-append", catalog.render(id, null, Map.of(), true).renderedPrompt());
        assertTrue(catalog.validateTemplate(id).valid());
        assertEquals(parent.templateBody(), catalog.render(id, "1.0.27", Map.of(), true).renderedPrompt());
        var next = write("confirmed");
        assertEquals("1.0.29", next.promptVersion());
        assertEquals("1.0.28", next.previousVersion());
        assertEquals(next, catalog.getCurrentVersion(id));
    }

    @Test
    void aMissingOrAmbiguousPointerIsNotAnEmptyDraft() {
        var empty = catalog.getTemplate(id);
        assertNull(catalog.getCurrentVersion(id));
        var first = write("first");
        assertEquals("1.0.0", first.promptVersion());
        var pinned = catalog.getTemplate(id);
        catalog.restoreCatalogEntry(empty, List.of(first));
        conflict(() -> catalog.getCurrentVersion(id));
        conflict(() -> write("unsafe"));
        catalog.hydrateTemplate(pinned.withCurrentVersion("1.0.7"));
        conflict(() -> catalog.render(id, null, Map.of(), true));
        assertEquals("first", catalog.render(id, first.promptVersion(), Map.of(), true).renderedPrompt());
        catalog.restoreCatalogEntry(pinned, List.of(first, first));
        conflict(() -> catalog.getCurrentVersion(id));
        conflict(() -> catalog.rollbackToVersion(id, first.promptVersion(), "editor", catalog.snapshot(id).revision()));
        conflict(() -> write("unsafe"));
    }

    @Test
    void missingOrCyclicAncestorsPreventExtensionWithoutHidingTheValidHead() {
        var first = write("first");
        var second = write("second");
        var pinned = catalog.getTemplate(id);
        for (var broken : List.of(List.of(second), List.of(first, restored(second, null, TIME)),
                List.of(restored(first, second.promptVersion(), TIME), second))) {
            catalog.restoreCatalogEntry(pinned, broken);
            assertEquals(second.versionId(), catalog.getCurrentVersion(id).versionId());
            conflict(() -> write("unsafe"));
            assertEquals(broken, catalog.listVersions(id));
        }
    }

    @Test
    void digestDamageBlocksUseButDoesNotHideIndependentHistory() {
        var previous = write("previous");
        var head = write("current");
        var damaged = new PromptTemplateVersion(head.versionId(), id, head.promptVersion(), "changed",
                null, null, "editor", TIME, head.checksum(), previous.promptVersion(), false);
        catalog.restoreCatalogEntry(catalog.getTemplate(id), List.of(previous, damaged));
        conflict(() -> catalog.getCurrentVersion(id));
        conflict(() -> catalog.validateTemplate(id));
        conflict(() -> catalog.render(id, null, Map.of(), true));
        conflict(() -> write("unsafe"));
        assertEquals("previous", catalog.render(id, previous.promptVersion(), Map.of(), true).renderedPrompt());
    }
}
