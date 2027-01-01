package com.example.platform.render.infrastructure.font;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

final class FontToolsMetadataValidator implements FontValidator {
    @Override public String validatorName() { return "FontToolsMetadataValidator"; }
    @Override public boolean enabled() { return false; }

    @Override
    public FontValidationResult validate(Path fontFile) {
        return new FontValidationResult(validatorName(), "DISABLED", List.of(),
                List.of(validatorName() + " is disabled"), null, null, null, null,
                false, false, false, false, false, false, false, false);
    }

    @Override
    public FontValidationResult validate(InputStream data, String name) {
        return validate(Path.of(name));
    }
}
