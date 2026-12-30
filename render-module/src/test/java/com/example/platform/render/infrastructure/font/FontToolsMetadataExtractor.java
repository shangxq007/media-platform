package com.example.platform.render.infrastructure.font;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** The retired adapter's disabled contract. No tool or input is opened. */
final class FontToolsMetadataExtractor implements FontMetadataExtractor {
    @Override public String extractorName() { return "FontToolsMetadataExtractor"; }
    @Override public boolean enabled() { return false; }

    @Override
    public FontMetadata extract(Path fontFile) {
        return new FontMetadata(null, null, null, null, null, null, 0, null,
                false, false, false, false, false, false, false, false, Set.of(), Map.of(), Map.of());
    }

    @Override
    public FontMetadata extract(InputStream data, String name) {
        return extract(Path.of(name));
    }
}
