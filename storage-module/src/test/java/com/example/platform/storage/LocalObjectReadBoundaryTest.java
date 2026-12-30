package com.example.platform.storage;

import com.example.platform.storage.infrastructure.LocalObjectStoreStorageProvider;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.read.*;
import java.nio.file.*;
import java.util.Optional;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.storage.contract.namespace.*;
import com.example.platform.storage.contract.write.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalObjectReadBoundaryTest {
    @TempDir Path dir;
    private static final StorageNamespace SCOPE = new StorageNamespace("tenant", "project",
            NamespaceClass.DERIVED, RegionPolicy.SINGLE_REGION, DataClassification.INTERNAL);
    private static final byte[] BYTES = {1, 2, 3};

    private LocalObjectStoreStorageProvider store() {
        return new LocalObjectStoreStorageProvider("local", dir.resolve("store").toString());
    }

    private static ContentDigest digest(byte[] bytes) throws Exception {
        return ContentDigest.sha256(java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
    }

    @Test void independentRangeReadersIncludeTheEndAndDistinguishEmptyFromMissing() throws Exception {
        var p = store();
        var session = p.beginWrite("ranges", SCOPE, digest(BYTES), BYTES.length);
        p.write(session, BYTES, 0, BYTES.length);
        var id = p.completeWrite(session, digest(BYTES)).objectId();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var ready = new CyclicBarrier(2);
            var left = pool.submit(() -> range(p, id, 0, 1, ready));
            var right = pool.submit(() -> range(p, id, 1, Long.MAX_VALUE, ready));
            assertArrayEquals(new byte[]{1,2}, left.get(10, TimeUnit.SECONDS));
            assertArrayEquals(new byte[]{2,3}, right.get(10, TimeUnit.SECONDS));
        }
        assertEquals(0, range(p, id, 3, 5, new CyclicBarrier(1)).length);
        var emptyDigest = digest(new byte[0]);
        var empty = p.completeWrite(p.beginWrite("empty", SCOPE, emptyDigest, 0), emptyDigest);
        assertEquals(0, range(p, empty.objectId(), 0, 1, new CyclicBarrier(1)).length);
        assertTrue(p.openRead(new StorageReadRequest(new StorageObjectId("missing"),
                Optional.of(new ByteRange(0, 1)), IntegrityRequirement.VERIFY_DIGEST)).isEmpty());
    }

    private byte[] range(LocalObjectStoreStorageProvider p, StorageObjectId id, long start, long end,
                         CyclicBarrier ready) throws Exception {
        var request = new StorageReadRequest(id, Optional.of(new ByteRange(start, end)), IntegrityRequirement.VERIFY_DIGEST);
        try (var in = p.openRead(request).orElseThrow()) {
            ready.await(5, TimeUnit.SECONDS);
            return in.readAllBytes();
        }
    }

    @Test void firstCommitValidatesLengthReportedAndExpectedDigestsBeforePublication() throws Exception {
        var p = store();
        var actual = digest(BYTES);
        var wrong = digest(new byte[]{3, 2, 1});
        for (var session : java.util.List.of(p.beginWrite("same", SCOPE, actual, 4),
                p.beginWrite("same", SCOPE, wrong, 3), p.beginWrite("same", SCOPE, actual, 3))) {
            p.write(session, BYTES, 0, 3);
            var report = session.expectedLength() == 3 && session.expectedDigest().equals(actual) ? wrong : actual;
            assertThrows(IllegalStateException.class, () -> p.completeWrite(session, report));
            p.abortWrite(session);
        }
        var lied = p.beginWrite("same", SCOPE, wrong, 3);
        p.write(lied, BYTES, 0, 3);
        assertThrows(IllegalStateException.class, () -> p.completeWrite(lied, wrong));
        p.abortWrite(lied);
        var shortIntent = p.beginWrite("same", SCOPE, actual, 2);
        assertThrows(IllegalArgumentException.class, () -> p.write(shortIntent, BYTES, 0, 3));
        p.abortWrite(shortIntent);
        try (var objects = Files.list(dir.resolve("store/objects"))) { assertEquals(0, objects.count()); }
        try (var staging = Files.list(dir.resolve("store/staging"))) { assertEquals(0, staging.count()); }
    }

    @Test void twoConcurrentFirstWritersAndLostReplyReuseOneVerifiedObjectAfterRestart() throws Exception {
        var first = store();
        var second = store();
        var digest = digest(BYTES);
        var a = first.beginWrite("task-output-1", SCOPE, digest, 3);
        var b = second.beginWrite("task-output-1", SCOPE, digest, 3);
        assertNotEquals(a.writeSessionId(), b.writeSessionId());
        assertEquals("task-output-1", a.idempotencyKey());
        first.write(a, BYTES, 0, 1);
        second.write(b, BYTES, 0, 3);
        first.write(a, BYTES, 1, 2);
        var barrier = new CyclicBarrier(2);
        WriteSessionResult left, right;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var l = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return first.completeWrite(a, digest); });
            var r = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return second.completeWrite(b, digest); });
            left = l.get(10, TimeUnit.SECONDS);
            right = r.get(10, TimeUnit.SECONDS);
        }
        assertNotEquals(left.alreadyCommitted(), right.alreadyCommitted());
        assertEquals(left.objectId(), right.objectId());
        assertEquals(left.replicaId(), right.replicaId());
        var restarted = store();
        var replay = restarted.completeWrite(a, digest);
        assertTrue(replay.alreadyCommitted());
        assertEquals(left.objectId(), replay.objectId());
        assertEquals(3, restarted.stat(left.objectId()).orElseThrow().length());
        assertEquals(digest, restarted.stat(left.objectId()).orElseThrow().digest());
        try (var objects = Files.list(dir.resolve("store/objects"))) { assertEquals(1, objects.count()); }
        try (var staging = Files.list(dir.resolve("store/staging"))) { assertEquals(0, staging.count()); }
    }

    @Test void conflictingRetryCannotOverwriteOrAbortTheWinner() throws Exception {
        var p = store();
        var digest = digest(BYTES);
        byte[] other = {3, 2, 1};
        var different = digest(other);
        var first = p.beginWrite("key", SCOPE, digest, 3);
        var second = p.beginWrite("key", SCOPE, different, 3);
        p.write(first, BYTES, 0, 3);
        p.write(second, other, 0, 3);
        var published = p.completeWrite(first, digest);
        assertThrows(IllegalStateException.class, () -> p.completeWrite(second, different));
        p.abortWrite(second);
        assertEquals(digest, store().stat(published.objectId()).orElseThrow().digest());
    }

    @Test void retiredProviderCannotBecomeALocalAlias() {
        Path root = dir.resolve("retired");
        for (var id : java.util.List.of("opendal", "OpenDAL-s3", "lab-opendal-fs-internal")) {
            assertThrows(IllegalArgumentException.class, () -> new LocalObjectStoreStorageProvider(id, root.toString()));
        }
        assertFalse(Files.exists(root));
    }

    @Test void copyIsImmutableAcrossConcurrentAttemptsConflictsAndRestart() throws Exception {
        var first = store();
        var second = store();
        var source = new StorageObjectId("source");
        var target = new StorageObjectId("target");
        var other = new StorageObjectId("other");
        Path objects = dir.resolve("store/objects");
        Files.write(objects.resolve("source"), BYTES);
        Files.write(objects.resolve("other"), new byte[] {3, 2, 1});
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return first.copy(source, target, SCOPE); });
            var b = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return second.copy(source, target, SCOPE); });
            assertEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertEquals(a.get(), store().copy(source, target, SCOPE));
        }
        assertThrows(IllegalStateException.class, () -> second.copy(other, target, SCOPE));
        assertThrows(IllegalArgumentException.class, () -> first.copy(new StorageObjectId("missing"), target, SCOPE));
        assertArrayEquals(BYTES, Files.readAllBytes(objects.resolve("target")));
        assertArrayEquals(BYTES, Files.readAllBytes(objects.resolve("source")));
        try (var staging = Files.list(dir.resolve("store/staging"))) { assertEquals(0, staging.count()); }
    }

    @Test void stagingAndCopyNeverFollowAnUnrelatedPath() throws Exception {
        var p = store();
        Path outside = Files.writeString(dir.resolve("outside"), "untouched");
        var digest = digest(BYTES);
        var forged = new StorageWriteSession(outside.toString(), "legit-key", SCOPE, digest, 3, p.providerId(),
                WriteSessionState.PENDING);
        assertThrows(IllegalArgumentException.class, () -> p.abortWrite(forged));
        assertThrows(IllegalArgumentException.class, () -> p.write(forged, BYTES, 0, 3));
        var pending = p.beginWrite("legit-key", SCOPE, digest, 3);
        Path file = dir.resolve("store/staging").resolve(pending.writeSessionId());
        Files.delete(file);
        Files.createSymbolicLink(file, outside);
        assertThrows(IllegalStateException.class, () -> p.write(pending, BYTES, 0, 3));
        assertThrows(IllegalStateException.class, () -> p.completeWrite(pending, digest));
        assertThrows(IllegalStateException.class, () -> p.abortWrite(pending));
        assertThrows(IllegalArgumentException.class,
                () -> p.copy(new StorageObjectId("a"), new StorageObjectId(outside.toString()), SCOPE));
        assertEquals("untouched", Files.readString(outside));
    }

    @Test void objectsDirectoryCannotBeReplacedByAnEscapingSymlink() throws Exception {
        var provider=new LocalObjectStoreStorageProvider("local",dir.resolve("store").toString());
        Path outside=dir.resolve("outside");Files.createDirectory(outside);Files.writeString(outside.resolve("object"),"private synthetic bytes");
        Files.delete(dir.resolve("store/objects"));Files.createSymbolicLink(dir.resolve("store/objects"),outside);
        assertThrows(IllegalStateException.class,()->provider.openRead(new StorageReadRequest(new StorageObjectId("object"),Optional.empty(),IntegrityRequirement.VERIFY_DIGEST)));
        assertEquals("private synthetic bytes",Files.readString(outside.resolve("object")));
    }
    @Test void traversalAbsoluteIdentityAndSymlinkAreRejectedBeforeRead() throws Exception {
        var provider=new LocalObjectStoreStorageProvider("local",dir.resolve("store").toString());
        Path secret=dir.resolve("unrelated");Files.writeString(secret,"synthetic-unrelated-bytes");
        for(String invalid:new String[]{"../unrelated",secret.toString(),"objects/other",".."})assertThrows(IllegalArgumentException.class,()->provider.openRead(new StorageReadRequest(new StorageObjectId(invalid),Optional.empty(),IntegrityRequirement.VERIFY_DIGEST)));
        Files.createSymbolicLink(dir.resolve("store/objects/escape"),secret);
        assertThrows(IllegalStateException.class,()->provider.openRead(new StorageReadRequest(new StorageObjectId("escape"),Optional.empty(),IntegrityRequirement.VERIFY_DIGEST)));
        assertThrows(IllegalStateException.class,()->provider.stat(new StorageObjectId("escape")));
        assertEquals("synthetic-unrelated-bytes",Files.readString(secret));
    }
}
