package com.example.platform.storage.infrastructure;

import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import com.example.platform.storage.contract.namespace.StorageNamespace;
import com.example.platform.storage.contract.provider.CapabilitySupport;
import com.example.platform.storage.contract.provider.ProviderCapability;
import com.example.platform.storage.contract.provider.StorageObjectMetadata;
import com.example.platform.storage.contract.provider.StorageProvider;
import com.example.platform.storage.contract.provider.StorageProviderCapabilities;
import com.example.platform.storage.contract.read.ByteRange;
import com.example.platform.storage.contract.read.IntegrityRequirement;
import com.example.platform.storage.contract.read.StorageDeletionRequest;
import com.example.platform.storage.contract.read.StorageDeletionResult;
import com.example.platform.storage.contract.read.StorageReadRequest;
import com.example.platform.storage.contract.write.StorageWriteSession;
import com.example.platform.storage.contract.write.WriteSessionResult;
import com.example.platform.storage.contract.write.WriteSessionState;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Minimal <em>production</em> {@link StorageProvider} for the worker role (COVER-PROVIDER-001 defect 1).
 *
 * <p>Bytes live in a local object store: {@code <root>/objects/<objectId>} with staging under
 * {@code <root>/staging}. Reads return the stored bytes (optionally byte-ranged); {@code stat}
 * reports the object's real SHA-256 digest and length; writes stage, verify the digest and atomically
 * publish under an idempotency-key-derived object identity (so a re-run returns the same object —
 * {@code alreadyCommitted=true}). Mutations that this minimal provider does not implement fail closed.
 *
 * <p>This Storage-owned local implementation is shared by API reads and worker execution. The platform's {@code BlobStorage} write path used by
 * {@code StorageOutputPort} remains separate. This provider never mints Artifact identity. A platform-level
 * StorageProvider implementation (S3/OpenDAL-backed, shared by every worker role) remains backlog.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${platform.runtime.role:}' == 'WORKER' or '${app.storage.local-object-store.enabled:false}' == 'true'")
public final class LocalObjectStoreStorageProvider implements StorageProvider {

    private final StorageProviderId providerId;
    private final Path root;
    private final Path objects;
    private final Path staging;
    private final StorageProviderCapabilities capabilities;

    public LocalObjectStoreStorageProvider(
            @Value("${app.cover-image.storage.provider-id:local-object-store}") String providerId,
            @Value("${app.cover-image.storage.root:./.data/cover-image-object-store}") String root) {
        if (providerId != null && providerId.toLowerCase(java.util.Locale.ROOT).contains("opendal")) {
            throw new IllegalArgumentException("Retired storage provider");
        }
        this.providerId = new StorageProviderId(providerId);
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.objects = this.root.resolve("objects");
        this.staging = this.root.resolve("staging");
        this.capabilities = new StorageProviderCapabilities(this.providerId, capabilityMap());
        try {
            checkDirectories();
            Files.createDirectories(objects);
            Files.createDirectories(staging);
        } catch (IOException failure) {
            throw new IllegalStateException("cannot initialize local object store", failure);
        }
    }

    private Map<ProviderCapability, CapabilitySupport> capabilityMap() {
        Map<ProviderCapability, CapabilitySupport> map = new EnumMap<>(ProviderCapability.class);
        for (ProviderCapability capability : ProviderCapability.values()) {
            map.put(capability, CapabilitySupport.UNSUPPORTED);
        }
        for (ProviderCapability capability : new ProviderCapability[] {
                ProviderCapability.STREAMING_READ,
                ProviderCapability.RANGE_READ,
                ProviderCapability.STREAMING_WRITE,
                ProviderCapability.OBJECT_METADATA,
                ProviderCapability.COPY,
                ProviderCapability.DELETE}) {
            map.put(capability, CapabilitySupport.SUPPORTED);
        }
        return map;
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
    public StorageWriteSession beginWrite(
            String writeSessionId, StorageNamespace namespace, ContentDigest expectedDigest,
            long expectedLength) {
        // The logical key stays stable. Concurrent attempts never append to or abort one another's bytes.
        var session = new StorageWriteSession("stage-" + UUID.randomUUID(), writeSessionId, namespace,
                expectedDigest, expectedLength, providerId, WriteSessionState.PENDING);
        try {
            Files.createFile(stage(session));
            return session;
        } catch (IOException failure) {
            throw new IllegalStateException("cannot open local staging object", failure);
        }
    }

    private void checkDirectories() {
        for (Path part = root; part != null; part = part.getParent()) {
            if (Files.isSymbolicLink(part)) throw new IllegalStateException("storage root unavailable");
        }
        if (Files.isSymbolicLink(objects) || Files.isSymbolicLink(staging))
            throw new IllegalStateException("storage directory unavailable");
    }

    private Path stage(StorageWriteSession session) {
        if (!providerId.equals(session.providerSelection()) || session.state() != WriteSessionState.PENDING
                || !session.writeSessionId().matches("stage-[0-9a-f-]{36}"))
            throw new IllegalArgumentException("invalid local write session");
        checkDirectories();
        Path file = staging.resolve(session.writeSessionId());
        if (Files.isSymbolicLink(file)) throw new IllegalStateException("staging object unavailable");
        return file;
    }

    @Override
    public void write(StorageWriteSession session, byte[] data, int offset, int length) {
        Path staged = stage(session);
        Path published = safeObject(objectIdFor(session.idempotencyKey()).value());
        try (var out = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = out.tryLock()) {
            if (lock == null || !Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS)
                    || (Files.exists(published, LinkOption.NOFOLLOW_LINKS) && Files.isSameFile(staged, published)))
                throw new IllegalStateException("write session no longer available");
            long size = out.size();
            if (length > session.expectedLength() - size) throw new IllegalArgumentException("content exceeds declared length");
            var chunk = ByteBuffer.wrap(data, offset, length);
            out.position(size);
            while (chunk.hasRemaining()) out.write(chunk);
        } catch (IOException failure) {
            throw new IllegalStateException("cannot write local staging object", failure);
        }
    }

    @Override
    public WriteSessionResult completeWrite(StorageWriteSession session, ContentDigest actualDigest) {
        Path staged = stage(session);
        if (!session.expectedDigest().matches(actualDigest))
            throw new IllegalStateException("reported digest differs from publication intent");
        StorageObjectId id = objectIdFor(session.idempotencyKey());
        Path published = safeObject(id.value());
        boolean replay = Files.exists(published, LinkOption.NOFOLLOW_LINKS);
        try {
            if (!replay) {
                try (var file = FileChannel.open(staged, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                     var lock = file.tryLock()) {
                    if (lock == null || file.size() != session.expectedLength() || !digest(file).matches(actualDigest))
                        throw new IllegalStateException("staged content differs from publication intent");
                    file.force(true);
                    // A competing publication may win after our check. Link creation never replaces its object.
                    try {
                        Files.createLink(published, staged);
                    } catch (java.nio.file.FileAlreadyExistsException wonElsewhere) {
                        replay = true;
                    }
                    if (!replay) Files.delete(staged);
                }
            }
            if (replay) {
                var stored = stat(id).orElseThrow(() -> new IllegalStateException("publication unavailable"));
                if (stored.length() != session.expectedLength() || !stored.digest().matches(actualDigest))
                    throw new IllegalStateException("existing object differs from exact publication intent");
                Files.deleteIfExists(staged);
            }
            return new WriteSessionResult(id, new StorageReplicaId("rep-" + id.value()), replay, session.idempotencyKey());
        } catch (IOException failure) {
            throw new IllegalStateException("cannot publish local object", failure);
        }
    }

    @Override
    public void abortWrite(StorageWriteSession session) {
        try {
            Files.deleteIfExists(stage(session));
        } catch (IOException failure) {
            throw new IllegalStateException("cannot abort local staging object", failure);
        }
    }

    /**
     * Returns the stored bytes. Artifact content-digest verification is performed by the canonical
     * worker-local materialization cache against the Artifact pin, so this provider only resolves the
     * object and honours an optional byte range.
     */
    private Path safeObject(String id) {
        if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))throw new IllegalArgumentException("invalid storage identity");
        checkDirectories();
        Path result=objects.resolve(id);
        if(Files.isSymbolicLink(result))throw new IllegalStateException("storage object unavailable");
        return result;
    }

    @SuppressWarnings("unchecked")
    private java.nio.file.SecureDirectoryStream<Path> secureObjects() throws IOException {
        java.nio.file.DirectoryStream<Path> first=Files.newDirectoryStream(root.getRoot());
        if(!(first instanceof java.nio.file.SecureDirectoryStream<?>)){first.close();throw new IOException("secure directory access unavailable");}
        var current=(java.nio.file.SecureDirectoryStream<Path>)first;
        try {
            for(Path segment:root) {
                var next=current.newDirectoryStream(segment,java.nio.file.LinkOption.NOFOLLOW_LINKS);
                current.close();current=next;
            }
            var objectsDirectory=current.newDirectoryStream(Path.of("objects"),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            current.close();return objectsDirectory;
        } catch(IOException|RuntimeException e){current.close();throw e;}
    }

    @Override
    public Optional<InputStream> openRead(StorageReadRequest request) {
        safeObject(request.objectId().value()); // reject a path-shaped identity before opening anything
        try(var directory=secureObjects()) {
            var channel=directory.newByteChannel(Path.of(request.objectId().value()),java.util.Set.of(java.nio.file.StandardOpenOption.READ,java.nio.file.LinkOption.NOFOLLOW_LINKS));
            InputStream stream=java.nio.channels.Channels.newInputStream(channel);
            try {
                if(request.byteRange().isPresent()) {
                    ByteRange range=request.byteRange().orElseThrow();long size=channel.size();
                    long start=Math.min(range.startInclusive(),size),end=Math.min(range.endInclusive(),size-1);
                    if(end<start){stream.close();return Optional.of(InputStream.nullInputStream());}
                    stream.skipNBytes(start);return Optional.of(new BoundedInputStream(stream,end-start+1));
                }
                return Optional.of(stream);
            } catch(IOException|RuntimeException failure){stream.close();throw failure;}
        }catch(java.nio.file.NoSuchFileException missing){return Optional.empty();}
        catch(IOException failure){throw new UncheckedIOException("local object unavailable",failure);}
    }

    @Override
    public Optional<StorageObjectMetadata> stat(StorageObjectId objectId) {
        var request=new StorageReadRequest(objectId,Optional.empty(),IntegrityRequirement.VERIFY_DIGEST);
        var opened=openRead(request);if(opened.isEmpty())return Optional.empty();
        try(InputStream in=opened.orElseThrow()) {
            var digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[65536];long size=0;int n;
            while((n=in.read(buffer))!=-1){digest.update(buffer,0,n);size=Math.addExact(size,n);}
            return Optional.of(new StorageObjectMetadata(objectId,ContentDigest.sha256(HexFormat.of().formatHex(digest.digest())),size));
        }catch(IOException|NoSuchAlgorithmException failure){throw new IllegalStateException("local object unavailable");}
    }

    @Override
    public StorageReplicaId copy(
            StorageObjectId source, StorageObjectId target, StorageNamespace targetNamespace) {
        Path destination = safeObject(target.value());
        var expected = stat(source).orElseThrow(() -> new IllegalArgumentException("source object is unavailable"));
        var request = new StorageReadRequest(source, Optional.empty(), IntegrityRequirement.VERIFY_DIGEST);
        try (var in = openRead(request).orElseThrow(() -> new IllegalStateException("copy source disappeared"))) {
            Path staged = Files.createTempFile(staging, "copy-", ".tmp");
            try (var file = FileChannel.open(staged, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                long length = in.transferTo(java.nio.channels.Channels.newOutputStream(file));
                if (length != expected.length() || !digest(file.position(0)).matches(expected.digest())) {
                    throw new IllegalStateException("copy source changed");
                }
                file.force(true);
                try {
                    Files.createLink(destination, staged);
                } catch (java.nio.file.FileAlreadyExistsException existing) {
                    var winner = stat(target).orElseThrow(() -> new IllegalStateException("copy target unavailable"));
                    if (winner.length() != length || !winner.digest().matches(expected.digest())) {
                        throw new IllegalStateException("copy target contains different data");
                    }
                }
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("cannot copy local object", failure);
        }
        return new StorageReplicaId("rep-" + target.value());
    }

    @Override
    public StorageDeletionResult delete(StorageDeletionRequest request) {
        Path object = safeObject(request.objectId().value());
        boolean existed = Files.isRegularFile(object, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        try {
            Files.deleteIfExists(object);
        } catch (IOException failure) {
            throw new IllegalStateException("cannot delete local object", failure);
        }
        return new StorageDeletionResult(request.objectId(), existed, !existed);
    }

    @Override
    public HealthStatus health() {
        return new HealthStatus(Files.isWritable(root),
                Files.isWritable(root) ? "local object store writable" : "local object store not writable");
    }

    /** Deterministic object identity for one idempotency key (re-runs reuse the same object). */
    private static StorageObjectId objectIdFor(String idempotencyKey) {
        return new StorageObjectId("obj-" + UUID.nameUUIDFromBytes(
                idempotencyKey.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private static ContentDigest digest(FileChannel file) throws IOException {
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        var buffer = ByteBuffer.allocate(64 * 1024);
        while (file.read(buffer) != -1) {
            sha256.update(buffer.flip());
            buffer.clear();
        }
        return ContentDigest.sha256(HexFormat.of().formatHex(sha256.digest()));
    }

    /** Bounded view over an underlying stream; never reads past the requested range. */
    private static final class BoundedInputStream extends InputStream {

        private final InputStream delegate;
        private long remaining;

        BoundedInputStream(InputStream delegate, long remaining) {
            this.delegate = delegate;
            this.remaining = remaining;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int value = delegate.read();
            if (value >= 0) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int allowed = (int) Math.min(length, remaining);
            int read = delegate.read(buffer, offset, allowed);
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
