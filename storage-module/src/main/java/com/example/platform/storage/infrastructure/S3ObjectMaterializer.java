package com.example.platform.storage.infrastructure;

import com.example.platform.storage.contract.ChecksummingInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;

/** Streams a single object version to a temporary file owned by the successful caller. */
@Component
@ConditionalOnProperty(prefix = "storage.s3", name = "enabled", havingValue = "true")
public class S3ObjectMaterializer {
    private final S3BlobStorageProvider storage;

    public S3ObjectMaterializer(S3BlobStorageProvider storage) {
        this.storage = storage;
    }

    public boolean isEnabled() {
        return storage.hasConfiguredEndpoint();
    }

    public Optional<MaterializedObject> materialize(String bucket, String objectKey, String expectedChecksum) {
        if (bucket == null || bucket.isBlank() || objectKey == null || objectKey.isBlank()) {
            return Optional.empty();
        }

        Path temp = null;
        try {
            var response = storage.openObject(bucket, objectKey);
            if (response.isEmpty()) return Optional.empty();

            MaterializedObject result;
            try (var body = response.get()) {
                temp = Files.createTempFile("s3-materialize-", ".tmp");
                var input = new ChecksummingInputStream(body);
                try (var output = Files.newOutputStream(temp)) {
                    input.transferTo(output);
                }
                Long length = body.response().contentLength();
                if (length != null && length != input.sizeBytes()) {
                    throw new IllegalStateException("Incomplete storage response");
                }
                String hex = input.checksum().substring("sha256:".length());
                if (input.sizeBytes() == 0 || (expectedChecksum != null && !expectedChecksum.isBlank()
                        && !hex.equalsIgnoreCase(expectedChecksum))) {
                    return Optional.empty();
                }
                result = new MaterializedObject(temp, input.sizeBytes(), hex, body.response().contentType());
            }
            // Transfer ownership only after both streams have closed successfully.
            temp = null;
            return Optional.of(result);
        } catch (IOException | SdkException failure) {
            throw new IllegalStateException("Storage materialization failed", failure);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException failure) {
                    throw new IllegalStateException("Could not remove unverified storage input", failure);
                }
            }
        }
    }

    public record MaterializedObject(Path localPath, long sizeBytes, String checksum, String contentType) {}
}
