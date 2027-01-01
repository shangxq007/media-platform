package com.example.platform.render.infrastructure.font;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

/** Historical rejection fixture. The configured production pipeline uses OtsFontSanitizer. */
final class OTSFontSecurityScanner implements FontSecurityScanner {
    private boolean requested;

    OTSFontSecurityScanner enabled(boolean enabled) {
        requested = enabled;
        return this;
    }

    @Override public String scannerName() { return "OTSFontSecurityScanner"; }
    @Override public boolean productionSafe() { return !requested; }

    @Override
    public FontSecurityResult scan(Path fontFile) {
        return FontSecurityResult.rejected(scannerName(), List.of(requested ? "unavailable" : "disabled"));
    }

    @Override
    public FontSecurityResult scan(InputStream data, String name) {
        return scan(Path.of(name));
    }
}
