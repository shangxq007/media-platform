package com.example.platform.ffmpeg;

import java.nio.file.*;
import java.util.*;

/** Read-only assets of the configured runtime distribution; never selected from request data. */
final class FfmpegRuntimeFiles {
    private static final String MANIFEST = "0ca0f89789b21fa8f3173cd2afa922781ccc49fc633e44703a27680bd37d61aa";
    static final String DISTRIBUTION_ID = "jammy-ffmpeg-4.4.2-linux-amd64-v2-" + MANIFEST;
    private static final Map<String, String> DISTRIBUTION = loadManifest();

    private FfmpegRuntimeFiles() {}

    private static Map<String, String> loadManifest() {
        try (var in = FfmpegRuntimeFiles.class.getResourceAsStream("/ffmpeg-runtime-v2.sha256")) {
            if (in == null) throw new IllegalStateException("Missing runtime manifest");
            var bytes = in.readAllBytes();
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            if (!MANIFEST.equals(HexFormat.of().formatHex(sha.digest(bytes)))) {
                throw new IllegalStateException("Wrong runtime manifest digest");
            }
            return new String(bytes, java.nio.charset.StandardCharsets.US_ASCII).lines()
                    .collect(java.util.stream.Collectors.toUnmodifiableMap(line -> line.substring(66), line -> line.substring(0, 64)));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot verify runtime manifest", e);
        }
    }

    static boolean matchesDistribution(Path executable, Path font) {
        if (!executable.isAbsolute() || executable.getParent() == null
                || !executable.getFileName().toString().equals("ffmpeg")) return false;
        Path root = executable.getParent();
        if (font != null && !font.equals(root.resolve("font.otf"))) return false;
        if (!Set.of("amd64", "x86_64").contains(System.getProperty("os.arch"))
                || !"Linux".equals(System.getProperty("os.name"))) return false;
        try {
            if (!root.toRealPath().equals(root) || !Files.isDirectory(root.resolve("lib"), LinkOption.NOFOLLOW_LINKS))
                return false;
            try (var paths = Files.walk(root)) {
                if (paths.anyMatch(p -> Files.isSymbolicLink(p) || !(p.equals(root) || p.equals(root.resolve("lib"))
                        || DISTRIBUTION.containsKey(root.relativize(p).toString())))) return false;
            }
        } catch (java.io.IOException | java.io.UncheckedIOException unavailable) {
            return false;
        }
        for (String name : List.of("ffmpeg", "ffprobe", "lib/ld-linux-x86-64.so.2", "lib/ffmpeg.bin", "lib/ffprobe.bin")) {
            if (!Files.isExecutable(root.resolve(name))) return false;
        }
        return DISTRIBUTION.entrySet().stream().allMatch(e -> matches(root.resolve(e.getKey()), e.getValue()));
    }

    private static boolean matches(Path file, String expected) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
        try (var data = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            data.transferTo(new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest));
            return expected.equals(HexFormat.of().formatHex(digest.digest()));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException unavailable) {
            return false;
        }
    }
    static Set<Path> inputs(Path executable, Path... mediaInputs) {
        Set<Path> inputs = new HashSet<>(List.of(mediaInputs));
        Path root = executable.getParent();
        if (root != null && Files.isRegularFile(root.resolve("lib/ffmpeg.bin"), LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(root)) throw new IllegalArgumentException("Runtime directory symlink refused");
            inputs.remove(root.resolve("font.otf"));
            inputs.add(root);
        } else {
            inputs.add(executable);
        }
        return Set.copyOf(inputs);
    }
}
