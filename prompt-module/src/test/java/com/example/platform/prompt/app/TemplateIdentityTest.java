package com.example.platform.prompt.app;

import com.example.platform.prompt.domain.PromptTemplate;
import com.example.platform.prompt.infrastructure.PromptJdbcRepository;
import com.example.platform.shared.web.PlatformException;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TemplateIdentityTest {
    private final PromptTemplateService catalog = new PromptTemplateService(null);

    private PromptTemplate add(String name) {
        return catalog.createTemplate(name, null, "剪辑", List.of("花展,开幕"), "editor", null);
    }

    @Test
    void unicodeIsDistinctButRealDuplicatesStayConflicts() {
        for (String name : List.of("花展开场", "采访提要", "片头1", "片尾1", "花🌻", "花🍃", "Été", "Été", "u:e88ab1", "花")) {
            var created = add(name);
            String code = PromptJdbcRepository.derivedCode(name);
            assertFalse(code.isEmpty());
            assertEquals(created, catalog.findTemplateByCode(code).orElseThrow());
            assertThrows(PlatformException.class, () -> add(name));
        }
        assertEquals(10, catalog.listTemplates().size());
    }

    @Test
    void asciiSlugsAndLegacyLinksSurviveHydrationAndFailedRename() {
        var one = add("Intro one");
        var other = add("Other");
        assertThrows(PlatformException.class, () -> add("INTRO-ONE"));
        assertThrows(PlatformException.class, () -> catalog.updateTemplate(
                other.templateId(), "intro one", null, "demo", null));
        var restored = new PromptTemplateService(null);
        restored.hydrateTemplate(one);
        assertEquals(one, restored.findTemplateByCode("intro-one").orElseThrow());
        var legacy = new PromptTemplate("pt-123", "旧 demo", null, null, List.of(), "editor",
                one.status(), "1", null, one.createdAt(), one.updatedAt());
        restored.hydrateTemplate(legacy);
        assertEquals(legacy, restored.findTemplateByCode("demo").orElseThrow());
        catalog.updateTemplate(other.templateId(), "Renamed", null, "demo", null);
        assertTrue(catalog.findTemplateByCode("other").isEmpty());
        assertEquals(other.templateId(), catalog.findTemplateByCode("renamed").orElseThrow().templateId());
    }

    @Test
    @org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.LOCALE)
    void slugIsIndependentOfJvmLocale() {
        Locale prior = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("intro", PromptJdbcRepository.derivedCode("INTRO"));
            assertEquals(add("INTRO"), catalog.findTemplateByCode("intro").orElseThrow());
        } finally {
            Locale.setDefault(prior);
        }
    }

    @Test
    void storageLimitsCountCharactersInsteadOfUtf16Units() {
        assertEquals("🌻".repeat(255), add("🌻".repeat(255)).name());
        assertThrows(IllegalArgumentException.class, () -> add("花".repeat(256)));
    }
}
