package com.example.platform.storage.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.storage.domain.PutObjectCommand;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.model.S3Exception;

class S3BlobStorageProviderTest {
    @Test
    @DisplayName("isEnabled returns false when S3 is disabled")
    void isEnabledReturnsFalseWhenDisabled() {
        StorageS3Properties props = new StorageS3Properties();
        props.setEnabled(false);
        assertFalse(new S3BlobStorageProvider(props).hasConfiguredEndpoint());
    }

    @Test
    @DisplayName("isEnabled returns false when endpoint is blank")
    void isEnabledReturnsFalseWhenEndpointBlank() {
        StorageS3Properties props = new StorageS3Properties();
        props.setEnabled(true);
        props.setEndpoint("");
        assertFalse(new S3BlobStorageProvider(props).hasConfiguredEndpoint());
    }

    @Test
    @DisplayName("isEnabled returns true when properly configured")
    void isEnabledReturnsTrueWhenConfigured() {
        StorageS3Properties props = new StorageS3Properties();
        props.setEnabled(true);
        props.setEndpoint("http://localhost:9000");
        assertTrue(new S3BlobStorageProvider(props).hasConfiguredEndpoint());
    }

    @Test
    @DisplayName("getDefaultBucket returns configured bucket")
    void getDefaultBucketReturnsConfiguredBucket() {
        StorageS3Properties props = new StorageS3Properties();
        props.setDefaultBucket("test-bucket");
        assertEquals("test-bucket", props.getDefaultBucket());
    }

    @Test
    @DisplayName("getDefaultBucket returns default when not set")
    void getDefaultBucketReturnsDefault() {
        StorageS3Properties props = new StorageS3Properties();
        assertEquals("render-cache", props.getDefaultBucket());
    }

    @Test
    void springWiresBothComponentsOnlyWhenEnabledAndClosesTheProvider() {
        var context = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(StorageS3Properties.class, () -> {
                    var properties = new StorageS3Properties();
                    properties.setEnabled(true);
                    properties.setEndpoint("http://127.0.0.1");
                    return properties;
                })
                .withUserConfiguration(S3BlobStorageProvider.class, S3ObjectMaterializer.class);
        context.run(off -> {
            assertTrue(off.getBeansOfType(S3BlobStorageProvider.class).isEmpty());
            assertTrue(off.getBeansOfType(S3ObjectMaterializer.class).isEmpty());
        });
        var bean = new java.util.concurrent.atomic.AtomicReference<S3BlobStorageProvider>();
        context.withPropertyValues("storage.s3.enabled=true").run(on -> {
            assertTrue(on.getBean(S3ObjectMaterializer.class).isEnabled());
            bean.set(on.getBean(S3BlobStorageProvider.class));
        });
        assertThrows(IllegalStateException.class, () -> bean.get().presign("closed"));
    }

    @Test
    void oneGetSuppliesContentMetadataAndDigestAndFailuresNeverDelete(@TempDir Path temp) throws Exception {
        byte[] bytes = new byte[131079];
        bytes[bytes.length - 1] = 7;
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var calls = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String method = exchange.getRequestMethod();
                calls.add(method + " " + path);
                exchange.getRequestBody().readAllBytes();
                String code = switch (path) {
                    case "/objects/missing" -> "NoSuchKey";
                    case "/absent/item" -> "NoSuchBucket";
                    case "/objects/denied" -> "AccessDenied";
                    default -> null;
                };
                if (code != null) {
                    byte[] xml = ("<Error><Code>" + code + "</Code></Error>")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/xml");
                    exchange.sendResponseHeaders(code.equals("AccessDenied") ? 403 : 404, xml.length);
                    exchange.getResponseBody().write(xml);
                } else if (path.equals("/objects/empty")) {
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    exchange.getResponseHeaders().set("Content-Type", "video/mp4");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            }
        });
        server.start();
        var props = new StorageS3Properties();
        props.setEnabled(true);
        props.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        props.setAccessKey("local-test");
        props.setSecretKey("local-only");
        props.setDefaultBucket("objects");
        props.setChunkedEncodingEnabled(false);
        var provider = new S3BlobStorageProvider(props);
        try (provider) {
            var materializer = new S3ObjectMaterializer(provider);
            var file = materializer.materialize("objects", "movie", checksum.toUpperCase()).orElseThrow();
            try {
                assertEquals(List.of("GET /objects/movie"), calls);
                assertEquals(bytes.length, file.sizeBytes());
                assertEquals(checksum, file.checksum());
                assertEquals("video/mp4", file.contentType());
                assertArrayEquals(bytes, Files.readAllBytes(file.localPath()));
            } finally {
                Files.delete(file.localPath());
            }
            assertArrayEquals(bytes, provider.get(null, "movie").orElseThrow());
            try (var body = provider.open("", "movie").orElseThrow()) {
                assertArrayEquals(bytes, body.readAllBytes());
            }
            assertTrue(materializer.materialize("objects", "movie", "0".repeat(64)).isEmpty());
            assertTrue(materializer.materialize("objects", "empty", null).isEmpty());
            assertTrue(materializer.materialize("objects", "missing", null).isEmpty());
            assertTrue(provider.get("objects", "missing").isEmpty());
            assertTrue(provider.open("objects", "missing").isEmpty());
            assertThrows(IllegalStateException.class, () -> materializer.materialize("absent", "item", null));
            assertThrows(IllegalStateException.class, () -> materializer.materialize("objects", "denied", null));
            assertThrows(IllegalStateException.class, () -> provider.get("objects", "denied"));
            assertThrows(S3Exception.class, () -> provider.open("objects", "denied"));

            Path source = Files.write(temp.resolve("source"), bytes);
            var upload = PutObjectCommand.fromPath(null, "denied", source, "video/mp4");
            var rejected = assertThrows(S3Exception.class, () -> provider.put(upload));
            assertEquals(403, rejected.statusCode());
            assertEquals("PUT /objects/denied", calls.getLast());
            assertFalse(calls.stream().anyMatch(call -> call.startsWith("DELETE ")));
            assertArrayEquals(bytes, Files.readAllBytes(source));
        } finally {
            server.stop(0);
        }
        provider.close();
        assertThrows(IllegalStateException.class, () -> provider.get(null, "movie"));
        assertThrows(IllegalStateException.class, () -> provider.presign("movie"));
    }
}
