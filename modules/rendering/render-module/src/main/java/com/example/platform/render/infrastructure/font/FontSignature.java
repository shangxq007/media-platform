package com.example.platform.render.infrastructure.font;

import java.nio.charset.StandardCharsets;

/** Detection is shared. The intake scanner decides which formats are allowed. */
final class FontSignature {
    private FontSignature() {}

    static String format(byte[] header) {
        if (header.length < 4) return null;
        return switch (new String(header, 0, 4, StandardCharsets.ISO_8859_1)) {
            case "\000\001\000\000" -> "ttf";
            case "OTTO" -> "otf";
            case "wOFF" -> "woff";
            case "wOF2" -> "woff2";
            case "ttcf" -> "ttc";
            default -> null;
        };
    }
}
