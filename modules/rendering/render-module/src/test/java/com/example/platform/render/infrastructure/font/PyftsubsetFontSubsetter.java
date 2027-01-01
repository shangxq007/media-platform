package com.example.platform.render.infrastructure.font;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The old disabled result cannot be cached or resolved as a font. */
final class PyftsubsetFontSubsetter implements FontSubsetter {
    @Override public String subsetterName() { return "PyftsubsetFontSubsetter"; }
    @Override public boolean enabled() { return false; }

    @Override
    public FontSubsetResult subset(Path fontFile, Set<Integer> codePoints, SubsetOptions options) {
        return new FontSubsetResult("pyftsubset", false, null, null, "ttf", 0, 0, 0, List.of(), Map.of());
    }
}
