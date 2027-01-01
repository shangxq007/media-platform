package com.example.platform.render.infrastructure.font;

import java.util.List;
import java.util.Set;

/** Empty observations while disabled do not establish glyph coverage. */
final class FontToolsMissingGlyphDetector implements MissingGlyphDetector {
    @Override public String detectorName() { return "FontToolsMissingGlyphDetector"; }
    @Override public boolean enabled() { return false; }
    @Override public List<MissingGlyph> detectMissingGlyphs(String fontId, Set<Integer> required) {
        return List.of();
    }
}
