package com.example.platform.storage.infrastructure;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.example.platform.storage.domain.PutObjectCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Opt-in against a dedicated local RustFS fixture with its own empty bucket. */
class S3ObjectMaterializerIntegrationTest {
    private static S3BlobStorageProvider storage;
    private static S3ObjectMaterializer materializer;
    private static String bucket;

    @BeforeAll
    static void requireS3Endpoint() {
        String endpointPort = System.getenv("TEST_RUSTFS_PORT");
        assumeTrue(endpointPort != null, "No dedicated RustFS fixture configured");
        int port = Integer.parseInt(endpointPort);
        assertTrue(port > 1023 && port <= 65535);
        bucket = "r10a-" + UUID.fromString(required("TEST_RUSTFS_RUN_ID"));
        var props = new StorageS3Properties();
        props.setEnabled(true);
        props.setEndpoint("http://127.0.0.1:" + port);
        props.setAccessKey(required("TEST_RUSTFS_ACCESS_KEY"));
        props.setSecretKey(required("TEST_RUSTFS_SECRET_KEY"));
        props.setDefaultBucket(bucket);
        storage = new S3BlobStorageProvider(props);
        materializer = new S3ObjectMaterializer(storage);
        assertTrue(materializer.isEnabled());
        assertTrue(storage.listObjects(bucket, "", 1).isEmpty(), "Expected a new empty test bucket");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + name);
        return value;
    }

    @AfterAll
    static void closeStorage() {
        if (storage != null) storage.close();
    }

    @Test
    void materializesS3ObjectToLocalFile() throws Exception {
        roundTrip("hello rustfs r10a smoke", true);
    }

    @Test
    void returnsEmptyForNonExistentObject() {
        assertTrue(materializer.materialize(bucket, "missing/" + UUID.randomUUID(), null).isEmpty());
    }

    @Test
    void returnsEmptyForChecksumMismatch() throws Exception {
        String key = "mismatch/" + UUID.randomUUID();
        var data = "checksum mismatch test".getBytes(StandardCharsets.UTF_8);
        storage.put(new PutObjectCommand(bucket, key, data, "text/plain"));
        try {
            assertArrayEquals(data, storage.get(bucket, key).orElseThrow());
            var result = materializer.materialize(bucket, key, "0".repeat(64));
            try {
                assertTrue(result.isEmpty());
            } finally {
                if (result.isPresent()) Files.delete(result.get().localPath());
            }
        } finally {
            removeFixture(key);
        }
    }

    @Test
    void materializesWithoutChecksumVerification() throws Exception {
        roundTrip("no checksum verification", false);
    }

    private static void roundTrip(String content, boolean verify) throws Exception {
        byte[] data = content.getBytes(StandardCharsets.UTF_8);
        String key = "round-trip/" + UUID.randomUUID();
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        storage.put(new PutObjectCommand(bucket, key, data, "text/plain"));
        try {
            var obj = materializer.materialize(bucket, key, verify ? checksum : null).orElseThrow();
            try {
                assertTrue(Files.exists(obj.localPath()));
                assertEquals(data.length, obj.sizeBytes());
                assertEquals(checksum, obj.checksum());
                assertEquals("text/plain", obj.contentType());
                assertArrayEquals(data, Files.readAllBytes(obj.localPath()));
            } finally {
                Files.delete(obj.localPath());
            }
        } finally {
            removeFixture(key);
        }
    }

    private static void removeFixture(String key) {
        assertTrue(storage.delete(bucket, key));
        assertTrue(storage.get(bucket, key).isEmpty());
    }
}
