package com.example.platform.storage.infrastructure;

import com.example.platform.storage.domain.BlobStorage;
import com.example.platform.storage.domain.PutObjectCommand;
import com.example.platform.storage.domain.StorageObjectRef;
import com.example.platform.storage.domain.StoredObject;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * S3-compatible {@link BlobStorage} for render cache and artifact persistence.
 *
 * <p>S3Client and S3Presigner are initialized lazily on first use to avoid
 * network calls (DNS resolution, HTTP client init) during Spring startup.
 * This prevents startup hangs when the S3/R2 endpoint is slow or unreachable
 * at boot time.</p>
 */
@Component
@Primary
@ConditionalOnProperty(prefix = "storage.s3", name = "enabled", havingValue = "true")
public class S3BlobStorageProvider implements BlobStorage, AutoCloseable {
    private final StorageS3Properties properties;
    private S3Client s3Client;
    private S3Presigner presigner;
    private boolean closed;

    public S3BlobStorageProvider(StorageS3Properties properties) {
        this.properties = properties;
    }

    boolean hasConfiguredEndpoint() {
        return properties.isEnabled() && S3ClientSettingsResolver.resolve(properties).endpoint() != null;
    }

    private synchronized S3Client getClient() {
        if (closed) throw new IllegalStateException("Storage provider closed");
        if (s3Client == null) s3Client = buildClient(properties);
        return s3Client;
    }

    private synchronized S3Presigner getPresigner() {
        if (closed) throw new IllegalStateException("Storage provider closed");
        if (presigner == null) presigner = buildPresigner(properties);
        return presigner;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try (var client = s3Client; var signer = presigner) {
            // Close only resources that were actually initialized.
        }
    }

    @Override
    public String code() {
        return "s3StorageProvider";
    }

    @Override
    public StorageObjectRef put(PutObjectCommand command) {
        String bucket = command.bucket() != null ? command.bucket() : properties.getDefaultBucket();
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(command.objectKey())
                .contentType(command.contentType())
                .build();
        RequestBody body = command.isFileBased()
                ? RequestBody.fromFile(command.contentPath())
                : RequestBody.fromBytes(command.content());
        getClient().putObject(request, body);
        return new StorageObjectRef(code(), bucket, command.objectKey());
    }

    @Override
    public boolean delete(String bucket, String objectKey) {
        String resolvedBucket = bucket != null && !bucket.isBlank() ? bucket : properties.getDefaultBucket();
        getClient().deleteObject(DeleteObjectRequest.builder()
                .bucket(resolvedBucket)
                .key(objectKey)
                .build());
        return true;
    }

    @Override
    public List<StoredObject> listObjects(String bucket, String prefix, int maxKeys) {
        String resolvedBucket = bucket != null && !bucket.isBlank() ? bucket : properties.getDefaultBucket();
        int limit = Math.max(1, maxKeys);
        List<StoredObject> objects = new ArrayList<>();
        String continuationToken = null;
        do {
            ListObjectsV2Request.Builder builder = ListObjectsV2Request.builder()
                    .bucket(resolvedBucket)
                    .maxKeys(Math.min(1000, limit - objects.size()));
            if (prefix != null && !prefix.isBlank()) {
                builder.prefix(prefix);
            }
            if (continuationToken != null) {
                builder.continuationToken(continuationToken);
            }
            ListObjectsV2Response response = getClient().listObjectsV2(builder.build());
            for (S3Object obj : response.contents()) {
                if (obj.key() == null || obj.key().endsWith("/")) {
                    continue;
                }
                objects.add(new StoredObject(resolvedBucket, obj.key(), obj.size()));
                if (objects.size() >= limit) {
                    return objects;
                }
            }
            continuationToken = response.isTruncated() ? response.nextContinuationToken() : null;
        } while (continuationToken != null && objects.size() < limit);
        return objects;
    }

    @Override
    public Optional<byte[]> get(String bucket, String objectKey) {
        try {
            var response = openObject(bucket, objectKey);
            if (response.isEmpty()) return Optional.empty();
            try (var input = response.get()) {
                return Optional.of(input.readAllBytes());
            }
        } catch (java.io.IOException | S3Exception failure) {
            throw new IllegalStateException("S3 read failed", failure);
        }
    }

    @Override
    public Optional<InputStream> open(String bucket, String objectKey) {
        return openObject(bucket, objectKey).map(input -> input);
    }

    Optional<ResponseInputStream<GetObjectResponse>> openObject(String bucket, String objectKey) {
        String resolvedBucket = bucket != null && !bucket.isBlank() ? bucket : properties.getDefaultBucket();
        try {
            return Optional.of(getClient().getObject(GetObjectRequest.builder()
                    .bucket(resolvedBucket).key(objectKey).build()));
        } catch (S3Exception failure) {
            if (isObjectNotFound(failure)) return Optional.empty();
            throw failure;
        }
    }

    /**
     * A missing bucket or an unknown error must remain a failure.
     * Returns true for 404 NoSuchKey/NotFound, false for other errors (403, 500, etc.).
     */
    static boolean isObjectNotFound(S3Exception e) {
        if (e.statusCode() != 404) {
            return false;
        }
        String errorCode = e.awsErrorDetails() != null ? e.awsErrorDetails().errorCode() : null;
        return "NoSuchKey".equals(errorCode) || "NotFound".equals(errorCode);
    }

    @Override
    public String presign(String objectKey) {
        return presign(properties.getDefaultBucket(), objectKey);
    }

    @Override
    public String presign(String bucket, String objectKey) {
        String resolvedBucket = bucket != null && !bucket.isBlank() ? bucket : properties.getDefaultBucket();
        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(java.time.Duration.ofHours(1))
                .getObjectRequest(b -> b.bucket(resolvedBucket).key(objectKey))
                .build();
        return getPresigner().presignGetObject(presignRequest).url().toString();
    }

    private static S3Client buildClient(StorageS3Properties properties) {
        S3ClientSettingsResolver.Resolved resolved = S3ClientSettingsResolver.resolve(properties);
        var builder = S3Client.builder()
                .region(Region.of(resolved.region()))
                .serviceConfiguration(buildServiceConfiguration(resolved));
        if (resolved.endpointUri() != null) {
            builder.endpointOverride(resolved.endpointUri());
        }
        credentials(properties).ifPresent(builder::credentialsProvider);
        return builder.build();
    }

    private static S3Presigner buildPresigner(StorageS3Properties properties) {
        S3ClientSettingsResolver.Resolved resolved = S3ClientSettingsResolver.resolve(properties);
        var builder = S3Presigner.builder()
                .region(Region.of(resolved.region()))
                .serviceConfiguration(buildServiceConfiguration(resolved));
        if (resolved.endpointUri() != null) {
            builder.endpointOverride(resolved.endpointUri());
        }
        credentials(properties).ifPresent(builder::credentialsProvider);
        return builder.build();
    }

    private static Optional<StaticCredentialsProvider> credentials(StorageS3Properties properties) {
        String key = properties.getAccessKey();
        String secret = properties.getSecretKey();
        if (key == null || key.isBlank() || secret == null || secret.isBlank()) return Optional.empty();
        return Optional.of(StaticCredentialsProvider.create(AwsBasicCredentials.create(key, secret)));
    }

    private static S3Configuration buildServiceConfiguration(S3ClientSettingsResolver.Resolved resolved) {
        return S3Configuration.builder()
                .pathStyleAccessEnabled(resolved.pathStyleAccess())
                .chunkedEncodingEnabled(resolved.chunkedEncodingEnabled())
                .build();
    }
}
