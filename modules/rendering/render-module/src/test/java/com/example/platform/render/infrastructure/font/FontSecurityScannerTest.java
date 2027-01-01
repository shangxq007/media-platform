package com.example.platform.render.infrastructure.font;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FontSecurityScannerTest {

    private final BasicFontSecurityScanner basicScanner = new BasicFontSecurityScanner();
    private final NoopFontSecurityScanner noopScanner = new NoopFontSecurityScanner();

    @Test
    void basicScannerIsProductionSafe() {
        assertTrue(basicScanner.productionSafe());
    }

    @Test
    void noopScannerIsNotProductionSafe() {
        assertFalse(noopScanner.productionSafe());
    }

    @Test
    void basicScannerAcceptsTtf() throws Exception {
        Path tempFile = createTempFileWithContent(".ttf", new byte[]{0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("PASSED", result.scanStatus());
            assertTrue(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerAcceptsOtf() throws Exception {
        Path tempFile = createTempFileWithContent(".otf", new byte[]{'O', 'T', 'T', 'O', 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("PASSED", result.scanStatus());
            assertTrue(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerAcceptsWoff2() throws Exception {
        Path tempFile = createTempFileWithContent(".woff2", new byte[]{'w', 'O', 'F', '2', 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("PASSED", result.scanStatus());
            assertTrue(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerRejectsExe() throws Exception {
        Path tempFile = createTempFileWithContent(".exe", new byte[]{0x4D, 0x5A, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("REJECTED", result.scanStatus());
            assertFalse(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerRejectsZip() throws Exception {
        Path tempFile = createTempFileWithContent(".zip", new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("REJECTED", result.scanStatus());
            assertFalse(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerRejectsSvg() throws Exception {
        Path tempFile = createTempFileWithContent(".svg", new byte[]{'<', 's', 'v', 'g', 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("REJECTED", result.scanStatus());
            assertFalse(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerRejectsEot() throws Exception {
        Path tempFile = createTempFileWithContent(".eot", new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertEquals("REJECTED", result.scanStatus());
            assertFalse(result.extensionWhitelisted());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void basicScannerRejectsLargeFile(@TempDir Path temp) throws Exception {
        Path large = temp.resolve("large.ttf");
        try (var file = new java.io.RandomAccessFile(large.toFile(), "rw")) {
            file.writeInt(0x00010000);
            file.setLength(50L * 1024 * 1024);
        }
        assertEquals("PASSED", basicScanner.scan(large).scanStatus());
        Files.write(large, new byte[]{1}, java.nio.file.StandardOpenOption.APPEND);
        FontSecurityResult result = basicScanner.scan(large);
        assertEquals("REJECTED", result.scanStatus());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("too large")));
        try (var input = Files.newInputStream(large)) {
            assertRejected(basicScanner.scan(input, "large.ttf"));
        }
    }

    @Test
    void fileAndStreamRejectTruncatedWrongAndLegacyHeaders(@TempDir Path temp) throws Exception {
        for (byte[] header : List.of(new byte[0], new byte[]{'w','O','F'}, new byte[6],
                new byte[]{'w','O','F','F'}, new byte[]{'O','T','T','O'})) {
            Path file = Files.write(temp.resolve("sample.woff2"), header);
            assertRejected(basicScanner.scan(file));
            assertRejected(basicScanner.scan(new ByteArrayInputStream(header), "sample.woff2"));
        }
        Path good = Files.write(temp.resolve("sample.otf"), new byte[]{'O','T','T','O'});
        assertRejected(basicScanner.scan(Files.createSymbolicLink(temp.resolve("alias.otf"), good)));
        assertRejected(basicScanner.scan(temp));
    }

    @Test
    void originalNameCheckedBeforeReadAndIoErrorsDoNotExposeDetails() {
        InputStream unreadable = new InputStream() {
            @Override public int read() { throw new AssertionError("Unexpected read"); }
        };
        for (String name : List.of("../a.ttf", "a\\b.ttf", "a%2fb.ttf", "a%255cb.ttf", "a\0.ttf",
                "a:bad.ttf", "a.woff", "a", "a.zip")) {
            assertRejected(basicScanner.scan(unreadable, name));
        }
        InputStream broken = new InputStream() {
            int offset;
            @Override public int read() throws IOException {
                if (offset < 4) return "OTTO".charAt(offset++);
                throw new IOException("private detail");
            }
        };
        var result = basicScanner.scan(broken, "a.otf");
        assertRejected(result);
        assertFalse(result.warnings().toString().contains("private detail"));
    }

    @Test
    void streamRemainsOwnedByCallerAndDigestIncludesHeaderAndPayload() throws Exception {
        byte[] data = new byte[16399];
        data[1] = 1;
        data[data.length - 1] = 17;
        var input = new ByteArrayInputStream(data) {
            @Override public void close() { fail("caller owns stream"); }
        };
        var result = basicScanner.scan(input, "a.TTF");
        assertEquals("PASSED", result.scanStatus());
        assertTrue(result.magicBytesValid());
        assertEquals("font/ttf", result.mimeType());
        assertEquals(java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(data)), result.sha256());
    }

    private static void assertRejected(FontSecurityResult result) {
        assertEquals("REJECTED", result.scanStatus());
        assertFalse(result.productionSafe());
        assertFalse(result.magicBytesValid());
        assertNull(result.sha256());
        assertNull(result.mimeType());
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    void basicScannerComputesSha256() throws Exception {
        Path tempFile = createTempFileWithContent(".ttf", new byte[]{0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        try {
            FontSecurityResult result = basicScanner.scan(tempFile);
            assertNotNull(result.sha256());
            assertFalse(result.sha256().isEmpty());
            assertEquals(64, result.sha256().length());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void noopScannerDoesNotSilentPass() {
        FontSecurityResult result = noopScanner.scan(new ByteArrayInputStream(new byte[0]), "test.ttf");
        assertFalse(result.productionSafe());
        assertEquals("WARNING_PASS", result.scanStatus());
        assertFalse(result.warnings().isEmpty());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("NOT production-safe") || w.contains("does not perform real security checks")));
    }

    private Path createTempFileWithContent(String extension, byte[] content) throws Exception {
        Path tempFile = Files.createTempFile("font-test-", extension);
        Files.write(tempFile, content);
        return tempFile;
    }
}
