package com.example.platform.prompt.domain;

import com.example.platform.shared.web.ConfigurableErrorCode;
import com.example.platform.shared.web.PlatformException;
import java.util.Map;

/** A read and its opaque edit precondition. A revision never conveys authority. */
public record TemplateSnapshot(PromptTemplate template, String revision) {
    public static final String HEADER = "X-Template-Revision";

    public static void checkFormat(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    "Missing or invalid X-Template-Revision. Read the template and confirm your edit.");
        }
    }

    public void require(String expected) {
        checkFormat(expected);
        if (!revision.equals(expected)) {
            throw new PlatformException(new ConfigurableErrorCode("PROMPT-409-002", 409602,
                    Map.of("en", "Template changed. Review the current template and confirm your edit.",
                            "zh", "模板已变更，请核对当前内容后重新确认。"), "prompt", 409),
                    "Template revision changed", Map.of(), "en");
        }
    }
}
