package com.example.platform.storage.opendal;

import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.storage.contract.error.StorageError;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import com.example.platform.storage.contract.namespace.StorageNamespace;
import com.example.platform.storage.contract.provider.*;
import com.example.platform.storage.contract.read.*;
import com.example.platform.storage.contract.write.StorageWriteSession;
import com.example.platform.storage.contract.write.WriteSessionResult;
import com.example.platform.storage.contract.write.WriteSessionState;
import org.apache.opendal.Operator;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.*;

/**
 * OpenDAL adapter for filesystem and S3-compatible operators. The platform SPI owns the contract.
 * The mutation lock coordinates this instance only. The backend has no conditional-create guarantee.
 */
public final class OpenDalStorageProvider implements StorageProvider, AutoCloseable {
    private final Operator operator;
    private final StorageProviderId providerId;
    private final StorageProviderCapabilities capabilities;
    private final String serviceType;
    private final Map<StorageWriteSession, ByteArrayOutputStream> staging = new HashMap<>();
    private final Set<StorageObjectId> deleted = new HashSet<>();

    OpenDalStorageProvider(OpenDalProviderConfiguration configuration, Operator operator) {
        providerId = configuration.providerId();
        serviceType = configuration.serviceType();
        this.operator = operator;
        try {
            capabilities = new StorageProviderCapabilities(providerId,
                    OpenDalCapabilityMapper.mapCapability(operator.info.getNativeCapability()));
        } catch (RuntimeException failure) {
            operator.close();
            throw failure;
        }
    }

    /**
     * Creates a StorageProvider from the given configuration.
     *
     * @param configuration the OpenDAL provider configuration
     * @return a platform StorageProvider backed by OpenDAL
     * @throws IllegalArgumentException if configuration is invalid
     * @throws OpenDalStorageException if the OpenDAL operator cannot be created
     */
    public static StorageProvider create(OpenDalProviderConfiguration configuration) {
        if (!configuration.isFilesystem()) {
            // There is no production S3 credential resolver. Never fall back to SDK discovery.
            throw new OpenDalStorageException(StorageError.ErrorCode.STORAGE_PROVIDER_UNAVAILABLE,
                    "S3 credential binding unavailable");
        }
        String timeout = Long.toString(configuration.operationTimeoutMs());
        Operator operator;
        try {
            operator = Operator.of("fs", Map.of("root", configuration.root(),
                    "timeout", timeout, "connect_timeout", timeout));
        } catch (RuntimeException | LinkageError failure) {
            throw new OpenDalStorageException(StorageError.ErrorCode.STORAGE_PROVIDER_UNAVAILABLE,
                    "Filesystem operator unavailable");
        }
        return new OpenDalStorageProvider(configuration, operator);
    }

    /**
     * Creates a filesystem-backed storage provider with explicit parameters.
     */
    public static StorageProvider createFilesystem(StorageProviderId providerId, String root) {
        OpenDalProviderConfiguration config = new OpenDalProviderConfiguration(
                providerId, "fs", root, null, null, null, null, null
        );
        return create(config);
    }

    @Override
    public StorageProviderId providerId() {
        return providerId;
    }

    @Override
    public StorageProviderCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public synchronized StorageWriteSession beginWrite(String writeSessionId, StorageNamespace namespace,
                                                        ContentDigest expectedDigest, long expectedLength) {
        var session = new StorageWriteSession(UUID.randomUUID().toString(), writeSessionId, namespace,
                expectedDigest, expectedLength, providerId, WriteSessionState.PENDING);
        OpenDalLocationCodec.pathForObjectId(objectId(session));
        staging.put(session, new ByteArrayOutputStream());
        return session;
    }

    private static StorageObjectId objectId(StorageWriteSession session) {
        // The caller's original key remains the durable identity across attempts and provider restarts.
        return new StorageObjectId("obj-" + session.idempotencyKey());
    }

    @Override
    public synchronized void write(StorageWriteSession session, byte[] data, int offset, int length) {
        Objects.checkFromIndexSize(offset, length, data.length);
        var buffer = staging.get(session);
        if (buffer == null) throw new IllegalStateException("Inactive write session");
        if (length > session.expectedLength() - buffer.size()) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_CONTENT_LENGTH_MISMATCH, "Write exceeds declared length");
        buffer.write(data, offset, length);
    }

    @Override
    public synchronized WriteSessionResult completeWrite(StorageWriteSession session, ContentDigest actualDigest) {
        var id = objectId(session);
        var buffer = staging.remove(session);
        if (!providerId.equals(session.providerSelection()) || session.state() != WriteSessionState.PENDING
                || deleted.contains(id)) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_WRITE_SESSION_STATE_INVALID, "Invalid write session");
        if (!session.expectedDigest().matches(actualDigest)) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_CONTENT_DIGEST_MISMATCH, "Reported digest differs from intent");
        byte[] data = null;
        if (buffer != null) {
            if (buffer.size() != session.expectedLength()) throw new OpenDalStorageException(
                    StorageError.ErrorCode.STORAGE_CONTENT_LENGTH_MISMATCH, "Unexpected staged length");
            data = buffer.toByteArray();
            if (!digest(data).matches(actualDigest)) throw new OpenDalStorageException(
                    StorageError.ErrorCode.STORAGE_CONTENT_DIGEST_MISMATCH, "Unexpected staged digest");
        }
        boolean replay = publish(id, data, actualDigest, session.expectedLength());
        return new WriteSessionResult(id, new StorageReplicaId(session.idempotencyKey()), replay, session.idempotencyKey());
    }

    // Check before writing and verify a new publication before returning a receipt.
    // A lost acknowledgement is resolved by rereading the original object on retry.
    private boolean publish(StorageObjectId id, byte[] data, ContentDigest expected, long length) {
        var existing = stat(id);
        if (existing.isPresent()) {
            var previous = existing.orElseThrow();
            if (previous.length() != length || !previous.digest().matches(expected))
                throw new OpenDalStorageException(StorageError.ErrorCode.STORAGE_IMMUTABILITY_VIOLATION,
                        "Stored object differs from intent");
            return true;
        }
        if (data == null) throw new OpenDalStorageException(StorageError.ErrorCode.STORAGE_WRITE_SESSION_NOT_FOUND,
                "No staged or committed content");
        try {
            if (serviceType.equals("fs")) operator.createDir("objects/");
            operator.write(OpenDalLocationCodec.pathForObjectId(id), data);
        } catch (RuntimeException error) {
            throw new OpenDalStorageException(OpenDalErrorMapper.map(error), "Publication outcome unconfirmed");
        }
        var metadata = stat(id).orElseThrow(() -> new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_PROVIDER_UNAVAILABLE, "Publication not observable"));
        if (metadata.length() != length) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_CONTENT_LENGTH_MISMATCH, "Published length mismatch");
        if (!metadata.digest().matches(expected)) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_CONTENT_DIGEST_MISMATCH, "Published digest mismatch");
        return false;
    }

    @Override
    public synchronized void abortWrite(StorageWriteSession session) {
        staging.remove(session);
    }

    @Override
    public Optional<InputStream> openRead(StorageReadRequest request) {
        var content = readObject(request.objectId());
        if (content.isEmpty()) return Optional.empty();
        byte[] data = content.orElseThrow();
        if (request.byteRange().isEmpty()) return Optional.of(new ByteArrayInputStream(data));
        var range = request.byteRange().orElseThrow();
        int start = (int) Math.min(range.startInclusive(), data.length);
        int end = (int) Math.min(range.endInclusive(), data.length - 1L);
        return Optional.of(new ByteArrayInputStream(data, start, end - start + 1));
    }

    private Optional<byte[]> readObject(StorageObjectId id) {
        String path = OpenDalLocationCodec.pathForObjectId(id);
        try {
            return Optional.of(operator.read(path));
        } catch (RuntimeException error) {
            var code = OpenDalErrorMapper.map(error);
            if (code == StorageError.ErrorCode.STORAGE_OBJECT_NOT_FOUND) return Optional.empty();
            throw new OpenDalStorageException(code, "Object read failed");
        }
    }

    @Override
    public Optional<StorageObjectMetadata> stat(StorageObjectId id) {
        String path = OpenDalLocationCodec.pathForObjectId(id);
        long length;
        try {
            length = operator.stat(path).getContentLength();
        } catch (RuntimeException error) {
            var code = OpenDalErrorMapper.map(error);
            if (code == StorageError.ErrorCode.STORAGE_OBJECT_NOT_FOUND) return Optional.empty();
            throw new OpenDalStorageException(code, "Object metadata unavailable");
        }
        byte[] data = readObject(id).orElseThrow(() -> new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_PROVIDER_UNAVAILABLE, "Object disappeared during verification"));
        if (length != data.length) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_CONTENT_LENGTH_MISMATCH, "Object changed during verification");
        return Optional.of(new StorageObjectMetadata(id, digest(data), length));
    }

    @Override
    public synchronized StorageReplicaId copy(StorageObjectId source, StorageObjectId target, StorageNamespace targetNamespace) {
        Objects.requireNonNull(targetNamespace, "targetNamespace");
        OpenDalLocationCodec.pathForObjectId(target);
        if (deleted.contains(target)) throw new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_IMMUTABILITY_VIOLATION, "Target was deleted");
        byte[] data = readObject(source).orElseThrow(() -> new OpenDalStorageException(
                StorageError.ErrorCode.STORAGE_OBJECT_NOT_FOUND, "Source unavailable"));
        publish(target, data, digest(data), data.length);
        return new StorageReplicaId("replica-" + target.value());
    }

    @Override
    public synchronized StorageDeletionResult delete(StorageDeletionRequest request) {
        var id = request.objectId();
        if (deleted.contains(id)) return new StorageDeletionResult(id, false, true);
        String path = OpenDalLocationCodec.pathForObjectId(id);
        try {
            operator.stat(path);
            operator.delete(path);
            deleted.add(id);
            return new StorageDeletionResult(id, true, false);
        } catch (RuntimeException error) {
            var code = OpenDalErrorMapper.map(error);
            if (code == StorageError.ErrorCode.STORAGE_OBJECT_NOT_FOUND) return new StorageDeletionResult(id, false, false);
            throw new OpenDalStorageException(code, "Deletion outcome unconfirmed");
        }
    }

    @Override
    public HealthStatus health() {
        try {
            operator.stat("");
            return new HealthStatus(true, "Storage operator ready");
        } catch (RuntimeException failure) {
            return new HealthStatus(false, "Storage operator unavailable");
        }
    }

    private static ContentDigest digest(byte[] data) {
        try {
            return ContentDigest.sha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    @Override
    public synchronized void close() {
        staging.clear();
        operator.close();
    }
}
