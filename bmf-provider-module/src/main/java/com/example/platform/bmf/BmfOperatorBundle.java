package com.example.platform.bmf;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Private read-only Worker inputs, verified before the process is admitted and released with its attempt. */
final class BmfOperatorBundle {
    private static final String ROOT = "/bmf/operators-v1/";
    private final Map<String, byte[]> files;
    private final String identity;

    private BmfOperatorBundle(Map<String, byte[]> files, String identity) {
        this.files = Map.copyOf(files);
        this.identity = identity;
    }

    static BmfOperatorBundle load() throws IOException {
        byte[] manifest = resource("manifest.sha256");
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (String line : new String(manifest, StandardCharsets.UTF_8).lines().toList()) {
            if (!line.matches("[0-9a-f]{64}  (gbmf_v1/[a-z_]+\\.py|picture-sampling\\.so)")) {
                throw new IOException("Malformed BMF operator manifest");
            }
            String name = line.substring(66);
            byte[] data = resource(name);
            if (!digest(data).equals(line.substring(0, 64)) || files.put(name, data) != null) {
                throw new IOException("BMF operator manifest mismatch: " + name);
            }
        }
        for (var entry : BmfGraphEntry.values()) {
            if (!files.containsKey(entry.module().replace('.', '/') + ".py")) {
                throw new IOException("Missing BMF graph entry: " + entry.module());
            }
        }
        return new BmfOperatorBundle(files, digest(manifest));
    }

    boolean hasNativeSampler() {
        return files.containsKey("picture-sampling.so");
    }

    String identity() {
        return identity;
    }

    void materialize(Path root, List<Path> cleanup) throws IOException {
        Path modules = Files.createDirectory(root.resolve("gbmf_v1"));
        cleanup.add(modules);
        for (var file : files.entrySet()) {
            Path target = root.resolve(file.getKey());
            cleanup.add(target);
            Files.write(target, file.getValue(), java.nio.file.StandardOpenOption.CREATE_NEW);
        }
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream stream = BmfOperatorBundle.class.getResourceAsStream(ROOT + name)) {
            if (stream == null) throw new IOException("Missing packaged BMF operator: " + name);
            return stream.readAllBytes();
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
