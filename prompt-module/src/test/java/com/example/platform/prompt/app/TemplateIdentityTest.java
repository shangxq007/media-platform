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
                other.templateId(), "intro one", null, "demo", null, "editor", catalog.snapshot(other.templateId()).revision()));
        var restored = new PromptTemplateService(null);
        restored.hydrateTemplate(one);
        assertEquals(one, restored.findTemplateByCode("intro-one").orElseThrow());
        var legacy = new PromptTemplate("pt-123", "旧 demo", null, null, List.of(), "editor",
                one.status(), "1", null, one.createdAt(), one.updatedAt());
        restored.hydrateTemplate(legacy);
        assertEquals(legacy, restored.findTemplateByCode("demo").orElseThrow());
        catalog.updateTemplate(other.templateId(), "Renamed", null, "demo", null, "editor", catalog.snapshot(other.templateId()).revision());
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

    @Test
    void literalAndEscapedSeparatorsAreDataInsideJsonStrings() {
        for (String hex : List.of("0085", "2028", "2029")) {
            String literal = Character.toString(Integer.parseInt(hex, 16));
            for (String input : List.of(literal, "\\u" + hex)) {
                String name = "Tag " + hex + (input.equals(literal) ? " literal" : " escaped");
                String file = "---\nname: " + name + "\ntags: [\"花展,开幕\",\"甲" + input + "乙\"]\n---\ninert";
                var imported = catalog.importPromptFile(file, "synthetic.md", "editor");
                assertEquals(List.of("花展,开幕", "甲" + literal + "乙"), imported.tags());
            }
        }
    }

    @Test
    void onlyClosingLinesEndFrontmatter() {
        for (String nl : List.of("\n", "\r\n")) {
            String name = nl.length() == 1 ? "前---后" : "片头---镜头";
            String body = "Body---inside" + nl + "---" + nl + "Keep me";
            String file = String.join(nl, "---", "name: " + name, "tags: [\"---\",\"a---b\", \"\", \"a\", \"a\"]", "---", body);
            var result = catalog.scanPromptFiles(List.of(file), List.of("a.md"));
            assertEquals(1, result.imported());
            assertTrue(catalog.findTemplateByCode(PromptTemplate.businessCode(name)).isEmpty());
            var imported = catalog.importPromptFile(file, "a.md", "editor");
            assertEquals(name, imported.name());
            assertEquals(imported, catalog.findTemplateByCode(PromptTemplate.businessCode(name)).orElseThrow());
            assertEquals(List.of("---", "a---b", "", "a", "a"), imported.tags());
            assertEquals(body, catalog.getCurrentVersion(imported.templateId()).templateBody());
            assertThrows(PlatformException.class, () -> catalog.importPromptFile(file, "a.md", "editor"));
        }
        add("前");
    }

    @Test
    void malformedQuotedArraysAreNotLegacyLists() {
        for (String value : List.of("[\"a\"] [\"b\"]", "[\"a\"] trailing", "[\"a\"", "[\"a\",1]",
                "[\"a\",null]", "[\"a\",false]", "[\"a\",{}]", "[\"a\",[]]", "[1,\"b\"]")) {
            String file = "---\nname: Bad\ntags: " + value + "\n---\ninert";
            var result = catalog.scanPromptFiles(List.of(file), List.of("bad.md"));
            assertEquals(0, result.imported(), value);
            assertEquals(1, result.errors().size());
            assertThrows(IllegalArgumentException.class, () -> catalog.importPromptFile(file, "bad.md", "editor"));
            assertTrue(catalog.listTemplates().isEmpty());
        }
        for (String tags : List.of("alpha, beta", "[alpha, beta]")) {
            var file = "---\ntags: " + tags + "\n---\ninert";
            assertEquals(List.of("alpha", "beta"), catalog.importPromptFile(file,
                    "ordinary" + tags.length() + ".md", "editor").tags());
        }
    }
}
