package com.example.platform.prompt.app;

import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.prompt.domain.PromptTemplateVersion;
import com.example.platform.prompt.infrastructure.PromptJdbcRepository;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.authorization.CanonicalActor;
import java.util.Set;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PromptContentTest {
    @Test
    void selectionBeforeExecutionAndBothValidatorsUseOnlyThePinnedBody() {
        var head = service.createVersion(id, "approved", null, "", "one", service.snapshot(id).revision());
        var pinned = service.getTemplate(id);
        var other = service.createVersion(id, "secret: marker", null, "", "two", service.snapshot(id).revision());
        service.hydrateTemplate(pinned);
        assertEquals(head, service.selectVersion(id, null));
        assertEquals(other, service.selectVersion(id, other.promptVersion()));
        assertEquals("approved", service.render(id, null, java.util.Map.of(), true).renderedPrompt());
        assertTrue(service.validateTemplate(id).valid());
        assertEquals("ALLOW", evaluate(service));
        verify(policy).evaluate("approved", "tenant", "actor", "production", "example");
        service.hydrateTemplate(pinned.withCurrentVersion(other.promptVersion()));
        assertFalse(service.validateTemplate(id).valid());
        assertTrue(service.listExecutions(CanonicalActor.user("one", "tenant", Set.of(), "test"), id).isEmpty());
    }

    @Test
    void foreignCurrentRowCannotSupplyContentOrAParent() {
        var v = service.createVersion(id, "same text", null, "", "one", service.snapshot(id).revision());
        var foreign = new PromptTemplateVersion(v.versionId(), "other", v.promptVersion(), v.templateBody(),
                null, null, v.createdBy(), v.createdAt(), v.checksum(), null, false);
        var repo = mock(PromptJdbcRepository.class);
        when(repo.appendConfirmed(anyString(), anyString(), any())).thenAnswer(invocation -> {
            java.util.function.Supplier<PromptTemplateVersion> edit = invocation.getArgument(2);
            return edit.get();
        });
        var reader = new PromptTemplateService(Optional.of(repo), null);
        reader.restoreCatalogEntry(service.getTemplate(id), List.of(v));
        when(repo.findTemplateById(id)).thenReturn(Optional.of(service.getTemplate(id)));
        when(repo.currentVersions(id, v.promptVersion())).thenReturn(List.of(foreign));
        assertThrows(PlatformException.class, () -> reader.selectVersion(id, null));
        assertThrows(PlatformException.class, () -> reader.createVersion(id, "blocked", null, "", "one", service.snapshot(id).revision()));
        verify(repo, never()).appendVersion(any(), any(), anyBoolean(), any(), any());
    }

    @Test
    void appendFailureNeverPublishesAnUncommittedVersionOrPointer() {
        var repo = mock(PromptJdbcRepository.class);
        when(repo.appendConfirmed(anyString(), anyString(), any())).thenAnswer(invocation -> {
            java.util.function.Supplier<PromptTemplateVersion> edit = invocation.getArgument(2);
            return edit.get();
        });
        var audit = mock(AuditPort.class);
        var writer = new PromptTemplateService(Optional.of(repo), audit);
        writer.hydrateTemplate(service.getTemplate(id));
        when(repo.loadAllTemplates()).thenReturn(List.of(service.getTemplate(id)));
        when(repo.findTemplateById(id)).thenReturn(Optional.of(service.getTemplate(id)));
        doThrow(new IllegalStateException("save failure")).when(repo)
                .appendVersion(any(), any(), anyBoolean(), any(), any());
        assertThrows(IllegalStateException.class, () -> writer.createVersion(id, "one", "{}", "", "author", service.snapshot(id).revision()));
        assertNull(writer.getTemplate(id).currentPromptVersion());
        assertTrue(writer.listVersions(id).isEmpty());
        assertThrows(PlatformException.class, () -> writer.getVersion("pv-1"));
        assertThrows(IllegalStateException.class, () -> writer.importPromptFile("text", "import.md", "author"));
        assertEquals(1, writer.listTemplates().size());
        verifyNoInteractions(audit);
    }

    @Test
    void rollbackCopiesContentWithoutChangingAuthorshipOrPriorSnapshots() {
        assertThrows(IllegalArgumentException.class, () -> service.createVersion(id, "  ", null, "", "one", service.snapshot(id).revision()));
        var first = service.createVersion(id, "first", "opaque", "", "one", service.snapshot(id).revision());
        var snapshot = service.listVersions(id);
        var second = service.createVersion(id, "second", null, "", "two", service.snapshot(id).revision());
        var restored = service.rollbackToVersion(id, first.promptVersion(), "three", service.snapshot(id).revision());
        assertEquals("three", restored.createdBy());
        assertEquals(first.checksum(), restored.checksum());
        assertEquals(second.promptVersion(), restored.previousVersion());
        assertEquals(List.of(first), snapshot);
        assertEquals(List.of(first, second, restored), service.listVersions(id));
    }

    private final PromptTemplateService service = new PromptTemplateService(null);
    private final PromptSafetyPolicyService policy = spy(new PromptSafetyPolicyService());
    private final String id = service.createTemplate("Local", null, "example", List.of(), "actor", "1").templateId();

    private String evaluate(PromptTemplateService subject) {
        return subject.evaluateCurrentContent(id, "tenant", "actor", policy).action().name();
    }

    @Test
    void bindsTheStoredBodyToTheSelectedVersionEvenAfterRollback() {
        assertThrows(PlatformException.class, () -> evaluate(service));
        verifyNoInteractions(policy);
        var first = service.createVersion(id, "  Local sample  ", "{}", "", "actor", service.snapshot(id).revision());
        assertEquals("ALLOW", evaluate(service));
        verify(policy).evaluate("  Local sample  ", "tenant", "actor", "production", "example");
        service.createVersion(id, "Remove test notes in the sample", "{}", "", "actor", service.snapshot(id).revision());
        assertEquals("WARN", evaluate(service));
        service.hydrateTemplate(service.getTemplate(id).withCurrentVersion(first.promptVersion()));
        assertEquals("ALLOW", evaluate(service));
        verify(policy, times(2)).evaluate(first.templateBody(), "tenant", "actor", "production", "example");
    }

    @Test
    void neverFallsBackToACachedOrLatestBody() {
        var v = service.createVersion(id, "sample", "{}", "", "actor", service.snapshot(id).revision());
        var template = service.getTemplate(id);
        var repo = mock(PromptJdbcRepository.class);
        var audit = mock(AuditPort.class);
        var reader = new PromptTemplateService(Optional.of(repo), audit);
        reader.hydrateTemplate(template);
        reader.hydrateVersion(v);
        when(repo.findTemplateById(id)).thenReturn(Optional.of(template));
        when(repo.currentVersions(id, v.promptVersion())).thenReturn(List.of());
        assertThrows(PlatformException.class, () -> evaluate(reader));
        for (String body : new String[]{null, "  ", "substituted"}) {
            var bad = new PromptTemplateVersion(v.versionId(), id, v.promptVersion(), body,
                    "{}", "", "actor", v.createdAt(), v.checksum(), null, false);
            when(repo.currentVersions(id, v.promptVersion())).thenReturn(List.of(bad));
            assertThrows(PlatformException.class, () -> evaluate(reader));
        }
        when(repo.currentVersions(id, v.promptVersion())).thenReturn(List.of(v, v));
        assertThrows(PlatformException.class, () -> evaluate(reader));
        verifyNoInteractions(policy, audit);
        when(repo.currentVersions(id, v.promptVersion())).thenReturn(List.of(v));
        when(repo.findTemplateById(id)).thenReturn(Optional.of(template))
                .thenReturn(Optional.of(template.withCurrentVersion("changed")));
        assertThrows(PlatformException.class, () -> evaluate(reader));
        verify(policy).evaluate("sample", "tenant", "actor", "production", "example");
        verifyNoInteractions(audit);
    }

    @Test
    void persistenceFailurePublishesNeitherSuccessNorCachedOwner() {
        var repo = mock(PromptJdbcRepository.class);
        var audit = mock(AuditPort.class);
        var writer = new PromptTemplateService(Optional.of(repo), audit);
        doThrow(new IllegalStateException("local failure")).when(repo).insertTemplate(any());
        assertThrows(IllegalStateException.class, () ->
                writer.createTemplate("Local", null, null, List.of(), "actor", null));
        assertTrue(writer.listTemplates().isEmpty());
        verifyNoInteractions(audit);
    }
}
