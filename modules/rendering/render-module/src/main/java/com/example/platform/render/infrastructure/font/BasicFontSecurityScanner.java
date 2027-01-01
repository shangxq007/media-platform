package com.example.platform.render.infrastructure.font;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Bounded intake checks. Parsing still requires the isolated font pipeline. */
public class BasicFontSecurityScanner implements FontSecurityScanner {
    private static final int MAX_FILE_SIZE = 50 * 1024 * 1024;
    private static final Set<String> ALLOWED = Set.of("ttf", "otf", "woff2");

    @Override
    public String scannerName() {
        return "BasicFontSecurityScanner";
    }

    @Override
    public boolean productionSafe() {
        return true;
    }

    @Override
    public FontSecurityResult scan(Path fontFile) {
        if (fontFile == null || !fontFile.equals(fontFile.normalize())
                || !Files.isRegularFile(fontFile, NOFOLLOW_LINKS)) {
            return reject("Expected a regular font file");
        }
        try (InputStream data = Files.newInputStream(fontFile, NOFOLLOW_LINKS)) {
            return scan(data, fontFile.getFileName().toString());
        } catch (IOException e) {
            return reject("Cannot read font file");
        }
    }

    @Override
    public FontSecurityResult scan(InputStream data, String fileName) {
        if (isPathTraversal(fileName)) return reject("Expected a plain file name");
        if (data == null) return reject("Missing font data");
        int dot = fileName.lastIndexOf('.');
        String format = dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED.contains(format)) return reject("Unsupported font extension");

        try {
            byte[] header = data.readNBytes(4);
            if (!format.equals(FontSignature.format(header))) return reject("Invalid font signature");

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(header);
            byte[] buffer = new byte[8192];
            int remaining = MAX_FILE_SIZE - header.length;
            while (true) {
                int count = data.read(buffer, 0, Math.min(buffer.length, remaining + 1));
                if (count == -1) break;
                if (count == 0) return reject("Cannot read font data");
                if (count > remaining) return reject("File too large");
                digest.update(buffer, 0, count);
                remaining -= count;
            }
            return FontSecurityResult.passed(scannerName(), HexFormat.of().formatHex(digest.digest()), "font/" + format);
        } catch (IOException | NoSuchAlgorithmException e) {
            return reject("Cannot verify font data");
        }
    }

    private FontSecurityResult reject(String reason) {
        return FontSecurityResult.rejected(scannerName(), List.of(reason));
    }

    private static boolean isPathTraversal(String name) {
        if (name == null || name.contains("/") || name.contains("\\") || name.contains("\0")
                || name.contains(":") || name.contains("..")) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")
                || lower.contains("%252e") || lower.contains("%252f") || lower.contains("%255c");
    }
}
