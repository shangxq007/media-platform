import com.example.platform.storage.contract.memory.*;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import com.example.platform.storage.contract.namespace.*;
import com.example.platform.storage.contract.provider.*;
import com.example.platform.storage.contract.read.*;
import com.example.platform.storage.contract.write.*;
import com.example.platform.shared.digest.ContentDigest;
import org.junit.jupiter.api.Test;
import java.io.InputStream;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class InMemoryProviderTest {
    private final StorageNamespace ns = new StorageNamespace("t1", "p1", NamespaceClass.SOURCE,
            RegionPolicy.SINGLE_REGION, DataClassification.INTERNAL);
    private final ContentDigest digest = ContentDigest.sha256("872e4e50ce9990d8b041330c47c9ddd11bec6b503ae9386a99da8584e9bb12c4");

    private InMemoryStorageProvider createProvider() {
        StorageProviderId pid = new StorageProviderId("mem");
        Map<ProviderCapability, CapabilitySupport> caps = Map.of(
            ProviderCapability.RANGE_READ, CapabilitySupport.SUPPORTED,
            ProviderCapability.STREAMING_READ, CapabilitySupport.SUPPORTED
        );
        StorageProviderCapabilities sc = new StorageProviderCapabilities(pid, caps);
        return new InMemoryStorageProvider(pid, sc);
    }
    @Test void beginAndCompleteWrite() {
        InMemoryStorageProvider provider = createProvider();
        StorageWriteSession session = provider.beginWrite("ws-1", ns, digest, 10);
        provider.write(session, "HelloWorld".getBytes(), 0, 10);
        WriteSessionResult result = provider.completeWrite(session, digest);
        assertNotNull(result);
        assertEquals(new StorageObjectId("obj-ws-1"), result.objectId());
        assertFalse(result.alreadyCommitted());
    }
    @Test void duplicateCommit_returnsSame() {
        InMemoryStorageProvider provider = createProvider();
        StorageWriteSession session = provider.beginWrite("ws-1", ns, digest, 10);
        provider.write(session, "HelloWorld".getBytes(), 0, 10);
        WriteSessionResult r1 = provider.completeWrite(session, digest);
        WriteSessionResult r2 = provider.completeWrite(session, digest);
        assertEquals(r1.objectId(), r2.objectId());
        assertEquals(r1.replicaId(), r2.replicaId());
        assertTrue(r2.alreadyCommitted());
    }
    @Test void openRead_returnsData() throws Exception {
        InMemoryStorageProvider provider = createProvider();
        StorageWriteSession session = provider.beginWrite("ws-1", ns, digest, 10);
        provider.write(session, "HelloWorld".getBytes(), 0, 10);
        provider.completeWrite(session, digest);
        StorageObjectId objId = new StorageObjectId("obj-ws-1");
        Optional<InputStream> in = provider.openRead(new StorageReadRequest(objId, Optional.empty(), IntegrityRequirement.NONE));
        assertTrue(in.isPresent());
        byte[] data = in.get().readAllBytes();
        assertEquals("HelloWorld", new String(data));
    }
    @Test void abortWrite_allowsNewAttempt() {
        InMemoryStorageProvider provider = createProvider();
        StorageWriteSession session = provider.beginWrite("ws-1", ns, digest, 10);
        provider.write(session, "HelloWorld".getBytes(), 0, 10);
        provider.abortWrite(session);
        StorageWriteSession session2 = provider.beginWrite("ws-2", ns, digest, 10);
        assertNotNull(session2);
        provider.abortWrite(session2);
        assertThrows(IllegalStateException.class, () -> provider.completeWrite(session, digest));
        var retry = provider.beginWrite("ws-1", ns, digest, 10);
        provider.write(retry, "HelloWorld".getBytes(), 0, 10);
        assertFalse(provider.completeWrite(retry, digest).alreadyCommitted());
    }
    @Test void delete_isIdempotent() {
        InMemoryStorageProvider provider = createProvider();
        StorageObjectId objId = new StorageObjectId("obj-1");
        StorageDeletionResult r1 = provider.delete(new StorageDeletionRequest(objId, false));
        assertFalse(r1.deleted());
        assertFalse(r1.alreadyDeleted());
        StorageDeletionResult r2 = provider.delete(new StorageDeletionRequest(objId, false));
        assertFalse(r2.deleted());
        assertTrue(r2.alreadyDeleted());
    }
    @Test void onlyExactContentCanBePublishedOrReplayed() {
        var provider = createProvider();
        var a = provider.beginWrite("ws-1", ns, digest, 10);
        var b = provider.beginWrite("ws-1", ns, digest, 10);
        var wrong = ContentDigest.sha256("b".repeat(64));
        provider.write(a, "WrongBytes".getBytes(), 0, 10);
        assertThrows(IllegalStateException.class, () -> provider.completeWrite(a, digest));
        provider.abortWrite(a);
        provider.write(b, "Hello".getBytes(), 0, 5);
        assertThrows(IllegalStateException.class, () -> provider.completeWrite(b, digest));
        assertTrue(provider.stat(new StorageObjectId("obj-ws-1")).isEmpty());
        provider.write(b, "World".getBytes(), 0, 5);
        assertThrows(IllegalStateException.class, () -> provider.completeWrite(b, wrong));
        var result = provider.completeWrite(b, digest);
        for (var conflict : List.of(provider.beginWrite("ws-1", ns, wrong, 10),
                provider.beginWrite("ws-1", ns, digest, 11),
                provider.beginWrite("ws-1", new StorageNamespace("other", "p1", ns.namespaceClass(),
                        ns.regionPolicy(), ns.dataClassification()), digest, 10))) {
            assertThrows(IllegalStateException.class, () -> provider.completeWrite(conflict, conflict.expectedDigest()));
            provider.abortWrite(conflict);
        }
        assertEquals(digest, provider.stat(result.objectId()).orElseThrow().digest());
    }

    @Test void copyAndInclusiveRangesSurviveSourceDeletionButDeletedKeysCannotBeReplayed() throws Exception {
        var provider = createProvider();
        var session = provider.beginWrite("ws-1", ns, digest, 10);
        var target = new StorageObjectId("copy");
        assertThrows(IllegalStateException.class, () -> provider.copy(new StorageObjectId("missing"), target, ns));
        provider.write(session, "HelloWorld".getBytes(), 0, 10);
        var id = provider.completeWrite(session, digest).objectId();
        provider.copy(id, target, ns);
        var delete = new StorageDeletionRequest(id, false);
        assertTrue(provider.delete(delete).deleted());
        assertTrue(provider.delete(delete).alreadyDeleted());
        assertTrue(provider.stat(id).isEmpty());
        assertThrows(IllegalStateException.class, () -> provider.completeWrite(session, digest));
        var expected = Map.of(new ByteRange(2, 4), "llo", new ByteRange(5, Long.MAX_VALUE), "World",
                new ByteRange(Long.MAX_VALUE, Long.MAX_VALUE), "");
        for (var sample : expected.entrySet()) {
            var request = new StorageReadRequest(target, Optional.of(sample.getKey()), IntegrityRequirement.NONE);
            try (var in = provider.openRead(request).orElseThrow()) {
                assertArrayEquals(sample.getValue().getBytes(), in.readAllBytes());
            }
        }
    }

    @Test void health_returnsHealthy() {
        InMemoryStorageProvider provider = createProvider();
        assertTrue(provider.health().healthy());
    }
    @Test void stat_returnsMetadata() {
        InMemoryStorageProvider provider = createProvider();
        StorageWriteSession session = provider.beginWrite("ws-1", ns, digest, 10);
        provider.write(session, "HelloWorld".getBytes(), 0, 10);
        provider.completeWrite(session, digest);
        StorageObjectId objId = new StorageObjectId("obj-ws-1");
        Optional<StorageObjectMetadata> stat = provider.stat(objId);
        assertTrue(stat.isPresent());
        assertEquals(10, stat.get().length());
        assertEquals(digest, stat.get().digest());
        assertEquals(objId, stat.get().objectId());
    }
}
