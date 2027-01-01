package com.example.platform.storage.contract.memory;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import com.example.platform.storage.contract.namespace.StorageNamespace;
import com.example.platform.storage.contract.provider.*;
import com.example.platform.storage.contract.read.*;
import com.example.platform.storage.contract.write.StorageWriteSession;
import com.example.platform.storage.contract.write.WriteSessionResult;
import com.example.platform.storage.contract.write.WriteSessionState;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.*;
import java.io.ByteArrayOutputStream;
/**
 * In-memory storage provider for contract testing only. NOT for production use.
 */
public final class InMemoryStorageProvider implements StorageProvider {
    private final StorageProviderId providerId;
    private final StorageProviderCapabilities capabilities;
    private record Stored(byte[] data, ContentDigest digest, StorageNamespace namespace) {}

    private final Map<StorageObjectId, Stored> store = new HashMap<>();
    private final Map<StorageWriteSession, ByteArrayOutputStream> staging = new HashMap<>();
    private final Set<StorageObjectId> deleted = new HashSet<>();

    public InMemoryStorageProvider(StorageProviderId providerId, StorageProviderCapabilities capabilities) {
        this.providerId = providerId;
        this.capabilities = capabilities;
    }
    @Override public StorageProviderId providerId() { return providerId; }
    @Override public StorageProviderCapabilities capabilities() { return capabilities; }
    @Override
    public synchronized StorageWriteSession beginWrite(String writeSessionId, StorageNamespace namespace,
                                                        ContentDigest expectedDigest, long expectedLength) {
        var session = new StorageWriteSession(UUID.randomUUID().toString(), writeSessionId, namespace,
                expectedDigest, expectedLength, providerId, WriteSessionState.PENDING);
        staging.put(session, new ByteArrayOutputStream());
        return session;
    }

    @Override
    public synchronized void write(StorageWriteSession session, byte[] data, int offset, int length) {
        var out = staging.get(session);
        if (out == null) throw new IllegalStateException("inactive session");
        if (length > session.expectedLength() - out.size()) throw new IllegalArgumentException("content too long");
        out.write(data, offset, length);
    }

    @Override
    public synchronized WriteSessionResult completeWrite(StorageWriteSession session, ContentDigest actualDigest) {
        String key = session.idempotencyKey();
        var id = new StorageObjectId("obj-" + key);
        if (!providerId.equals(session.providerSelection()) || !session.expectedDigest().matches(actualDigest))
            throw new IllegalStateException("unexpected provider or digest");
        Stored current = store.get(id);
        if (current == null) {
            var pending = staging.get(session);
            if (deleted.contains(id) || pending == null || pending.size() != session.expectedLength())
                throw new IllegalStateException("content unavailable or wrong length");
            byte[] data = pending.toByteArray();
            try {
                byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
                if (!actualDigest.matches(ContentDigest.sha256(HexFormat.of().formatHex(digest))))
                    throw new IllegalStateException("staged content differs from intent");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
            store.put(id, new Stored(data, actualDigest, session.namespace()));
        } else if (!current.namespace().equals(session.namespace()) || current.data().length != session.expectedLength()
                || !current.digest().matches(actualDigest)) {
            throw new IllegalStateException("existing object differs from intent");
        }
        staging.remove(session);
        return new WriteSessionResult(id, new StorageReplicaId(key), current != null, key);
    }

    @Override
    public synchronized void abortWrite(StorageWriteSession session) {
        staging.remove(session);
    }

    @Override
    public synchronized Optional<InputStream> openRead(StorageReadRequest request) {
        var stored = store.get(request.objectId());
        if (stored == null) return Optional.empty();
        byte[] data = stored.data();
        if (request.byteRange().isEmpty()) return Optional.of(new ByteArrayInputStream(data));
        var range = request.byteRange().orElseThrow();
        int start = (int) Math.min(data.length, range.startInclusive());
        int end = (int) Math.min(data.length - 1L, range.endInclusive());
        return Optional.of(new ByteArrayInputStream(data, start, end - start + 1));
    }

    @Override
    public synchronized Optional<StorageObjectMetadata> stat(StorageObjectId id) {
        return Optional.ofNullable(store.get(id)).map(item ->
                new StorageObjectMetadata(id, item.digest(), item.data().length));
    }

    @Override
    public synchronized StorageReplicaId copy(StorageObjectId source, StorageObjectId target, StorageNamespace targetNamespace) {
        var value = store.get(source);
        if (value == null || deleted.contains(target)) throw new IllegalStateException("object unavailable");
        var existing = store.get(target);
        if (existing != null && (!existing.namespace().equals(targetNamespace) || !existing.digest().matches(value.digest())))
            throw new IllegalStateException("different copy already exists");
        store.put(target, new Stored(value.data(), value.digest(), Objects.requireNonNull(targetNamespace)));
        return new StorageReplicaId("replica-" + target.value());
    }

    @Override
    public synchronized StorageDeletionResult delete(StorageDeletionRequest request) {
        boolean existed = store.remove(request.objectId()) != null;
        return new StorageDeletionResult(request.objectId(), existed, !deleted.add(request.objectId()));
    }

    @Override public HealthStatus health() { return new HealthStatus(true, "healthy"); }
}
