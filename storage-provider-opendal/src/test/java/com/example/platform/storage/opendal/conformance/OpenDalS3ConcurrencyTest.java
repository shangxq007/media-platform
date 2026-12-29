package com.example.platform.storage.opendal.conformance;

import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import com.example.platform.storage.contract.namespace.DataClassification;
import com.example.platform.storage.contract.namespace.NamespaceClass;
import com.example.platform.storage.contract.namespace.RegionPolicy;
import com.example.platform.storage.contract.namespace.StorageNamespace;
import com.example.platform.storage.contract.provider.*;
import com.example.platform.storage.contract.read.*;
import com.example.platform.storage.contract.write.*;
import com.example.platform.storage.opendal.OpenDalStorageException;
import com.example.platform.storage.opendal.OpenDalProviderConfiguration;
import com.example.platform.storage.opendal.OpenDalStorageProvider;
import com.example.platform.storage.opendal.testutil.EmbeddedS3Server;
import org.junit.jupiter.api.*;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S3 concurrency and idempotency tests.
 * Uses embedded S3 server — no skip mechanism, FAIL if server unavailable.
 */
class OpenDalS3ConcurrencyTest {

    private static final String REGION = "us-east-1";
    private static final String BUCKET = "opendal-concurrency-test-bucket";

    private static EmbeddedS3Server s3Server;
    private static StorageProvider provider;
    private static StorageNamespace testNamespace;

    @BeforeAll
    static void setup() {
        // Disable AWS EC2 metadata service (prevent OpenDAL from trying IMDS)
        System.setProperty("aws.ec2.metadata.disabled", "true");
        s3Server = new EmbeddedS3Server(0);
        try {
            s3Server.start();
            String endpoint = s3Server.getEndpoint();

            StorageProviderId providerId = new StorageProviderId("opendal-s3-concurrency");
            OpenDalProviderConfiguration config = new OpenDalProviderConfiguration(
                    providerId,
                    "s3",
                    null,
                    REGION,
                    endpoint,
                    BUCKET,
                    null,
                    null,
                    30000L,
                    0
            );
            provider = OpenDalStorageProvider.create(config);

            testNamespace = new StorageNamespace(
                    "test-tenant", "test-project", NamespaceClass.SOURCE,
                    RegionPolicy.SINGLE_REGION, DataClassification.INTERNAL
            );

            provider.health();
        } catch (Exception e) {
            if (s3Server != null) try { s3Server.stop(); } catch (Exception ignored) {}
            fail("S3 concurrency test setup failed: " + e.getMessage());
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        try {
            if (provider != null) ((AutoCloseable) provider).close();
        } finally {
            if (s3Server != null) {
                s3Server.stop();
                assertFalse(s3Server.isRunning());
            }
        }
    }

    @Test
    @DisplayName("Same idempotency key concurrent complete: exactly one commit wins")
    void sameIdempotencyKeyConcurrentComplete_singleCommit() throws Exception {
        String content = "ConcurrentCommitS3Test";
        ContentDigest digest = computeSha256(content);

        StorageWriteSession session = provider.beginWrite("s3-concurrent-key-1", testNamespace, digest, content.length());
        provider.write(session, content.getBytes(), 0, content.length());

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger commitsSucceeded = new AtomicInteger(0);
        AtomicInteger alreadyCommittedCount = new AtomicInteger(0);
        AtomicInteger errors = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    WriteSessionResult result = provider.completeWrite(session, digest);
                    if (result.alreadyCommitted()) {
                        alreadyCommittedCount.incrementAndGet();
                    } else {
                        commitsSucceeded.incrementAndGet();
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean done = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(done);

        assertEquals(1, commitsSucceeded.get(), "Exactly one commit should succeed");
        assertEquals(threadCount - 1, alreadyCommittedCount.get(), "Rest should be already-committed");
        assertEquals(0, errors.get(), "No errors expected");
        assertEquals(1, s3Server.writes("objects/obj-s3-concurrent-key-1"));
    }

    @Test
    @DisplayName("Same locator with conflicting bytes: immutability violation rejected")
    void sameLocatorConflictingBytes_rejected() {
        String content1 = "FirstS3Content";
        ContentDigest digest1 = computeSha256(content1);
        StorageWriteSession session1 = provider.beginWrite("s3-imm-loc-1", testNamespace, digest1, content1.length());
        provider.write(session1, content1.getBytes(), 0, content1.length());
        provider.completeWrite(session1, digest1);

        String content2 = "DifferentS3Content";
        ContentDigest digest2 = computeSha256(content2);
        StorageWriteSession session2 = provider.beginWrite("s3-imm-loc-1", testNamespace, digest2, content2.length());
        provider.write(session2, content2.getBytes(), 0, content2.length());

        var failure = assertThrows(OpenDalStorageException.class, () -> provider.completeWrite(session2, digest2));
        assertEquals(com.example.platform.storage.contract.error.StorageError.ErrorCode.STORAGE_IMMUTABILITY_VIOLATION,
                failure.platformErrorCode());
        var exact = assertDoesNotThrow(() -> provider.completeWrite(session1, digest1));
        assertTrue(exact.alreadyCommitted());
        assertEquals(digest1, provider.stat(exact.objectId()).orElseThrow().digest());
    }

    @Test
    @DisplayName("Abort racing with complete: one wins, no partial state")
    void abortCompleteRace_oneWins() throws Exception {
        int threadCount = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger abortsSucceeded = new AtomicInteger(0);
        AtomicInteger commitsSucceeded = new AtomicInteger(0);

        for (int idx = 0; idx < threadCount; idx++) {
            final int i = idx;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    String content = "RaceContent";
                    ContentDigest digest = computeSha256(content);
                    // Each thread uses unique session ID to avoid shared staging state
                    String sessionId = "s3-race-key-" + i;
                    StorageWriteSession session = provider.beginWrite(sessionId, testNamespace, digest, content.length());
                    provider.write(session, content.getBytes(), 0, content.length());
                    if (i % 2 == 0) {
                        provider.abortWrite(session);
                        abortsSucceeded.incrementAndGet();
                    } else {
                        provider.completeWrite(session, digest);
                        commitsSucceeded.incrementAndGet();
                    }
                } catch (Exception e) {
                    throw new AssertionError(e);
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean done = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(done);

        assertEquals(2, commitsSucceeded.get());
        assertEquals(2, abortsSucceeded.get());
        for (int i = 0; i < threadCount; i++)
            assertEquals(i % 2 != 0, provider.stat(new StorageObjectId("obj-s3-race-key-" + i)).isPresent());

        var digest = computeSha256("RaceContent");
        var same = provider.beginWrite("same-race", testNamespace, digest, 11);
        provider.write(same, "RaceContent".getBytes(), 0, 11);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var abort = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); provider.abortWrite(same); return true; });
            var complete = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    return !provider.completeWrite(same, digest).alreadyCommitted();
                } catch (OpenDalStorageException failure) {
                    assertEquals(com.example.platform.storage.contract.error.StorageError.ErrorCode.STORAGE_WRITE_SESSION_NOT_FOUND,
                            failure.platformErrorCode());
                    return false;
                }
            });
            assertTrue(abort.get(10, TimeUnit.SECONDS));
            boolean committed = complete.get(10, TimeUnit.SECONDS);
            var observed = provider.stat(new StorageObjectId("obj-same-race"));
            assertEquals(committed, observed.isPresent());
            if (committed) assertEquals(digest, observed.orElseThrow().digest());
        }
    }

    @Test
    @DisplayName("Parallel full reads: all succeed")
    void parallelReads_allSucceed() throws Exception {
        String content = "ParallelReadS3Content";
        ContentDigest digest = computeSha256(content);

        StorageWriteSession session = provider.beginWrite("s3-parallel-read-src", testNamespace, digest, content.length());
        provider.write(session, content.getBytes(), 0, content.length());
        provider.completeWrite(session, digest);

        StorageObjectId objId = new StorageObjectId("obj-s3-parallel-read-src");

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger readsSucceeded = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    Optional<InputStream> stream = provider.openRead(
                            new StorageReadRequest(objId, Optional.empty(), IntegrityRequirement.NONE)
                    );
                    if (stream.isPresent()) {
                        byte[] data = stream.get().readAllBytes();
                        if (content.equals(new String(data))) {
                            readsSucceeded.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    // Fail
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        boolean done = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(done);

        assertEquals(threadCount, readsSucceeded.get(), "All parallel reads should succeed");
    }

    @Test
    @DisplayName("Parallel range reads: all succeed")
    void parallelRangeReads_allSucceed() throws Exception {
        String content = "0123456789ABCDEF";
        ContentDigest digest = computeSha256(content);

        StorageWriteSession session = provider.beginWrite("s3-parallel-range-src", testNamespace, digest, content.length());
        provider.write(session, content.getBytes(), 0, content.length());
        provider.completeWrite(session, digest);

        StorageObjectId objId = new StorageObjectId("obj-s3-parallel-range-src");

        int threadCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger readsSucceeded = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    int start = idx;
                    int end = idx + 3;
                    if (end >= content.length()) end = content.length() - 1;
                    ByteRange range = new ByteRange(start, end);
                    Optional<InputStream> stream = provider.openRead(
                            new StorageReadRequest(objId, Optional.of(range), IntegrityRequirement.NONE)
                    );
                    if (stream.isPresent()) {
                        byte[] data = stream.get().readAllBytes();
                        String expected = content.substring(start, end + 1);
                        if (expected.equals(new String(data))) {
                            readsSucceeded.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    // Fail
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        boolean done = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(done);

        assertEquals(threadCount, readsSucceeded.get(), "All parallel range reads should succeed");
    }

    @Test
    @DisplayName("Duplicate delete: idempotent, no error")
    void duplicateDelete_idempotent() {
        String content = "DeleteOnceS3";
        ContentDigest digest = computeSha256(content);

        StorageWriteSession session = provider.beginWrite("s3-delete-key", testNamespace, digest, content.length());
        provider.write(session, content.getBytes(), 0, content.length());
        provider.completeWrite(session, digest);

        StorageObjectId objId = new StorageObjectId("obj-s3-delete-key");

        StorageDeletionResult r1 = provider.delete(new StorageDeletionRequest(objId, false));
        StorageDeletionResult r2 = provider.delete(new StorageDeletionRequest(objId, false));
        StorageDeletionResult r3 = provider.delete(new StorageDeletionRequest(objId, false));

        assertTrue(r1.deleted(), "First delete should succeed");
        assertFalse(r2.deleted(), "Second delete should be idempotent");
        assertFalse(r3.deleted(), "Third delete should be idempotent");
    }

    @Test
    @DisplayName("Parallel stat/read: consistent results")
    void parallelStatRead_consistent() throws Exception {
        String content = "StatReadS3Consistent";
        ContentDigest digest = computeSha256(content);

        StorageWriteSession session = provider.beginWrite("s3-stat-read-src", testNamespace, digest, content.length());
        provider.write(session, content.getBytes(), 0, content.length());
        provider.completeWrite(session, digest);

        StorageObjectId objId = new StorageObjectId("obj-s3-stat-read-src");

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger successes = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    Optional<StorageObjectMetadata> meta = provider.stat(objId);
                    Optional<InputStream> stream = provider.openRead(
                            new StorageReadRequest(objId, Optional.empty(), IntegrityRequirement.NONE)
                    );
                    if (meta.isPresent() && stream.isPresent()) {
                        byte[] data = stream.get().readAllBytes();
                        if (meta.get().length() == data.length) {
                            successes.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    // Fail
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        boolean done = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(done);

        assertEquals(threadCount, successes.get(), "All parallel stat/read should be consistent");
    }

    @Test
    @DisplayName("Guarantee level: IN_PROCESS")
    void guaranteeLevel_isInProcess() {
        StorageProviderCapabilities caps = provider.capabilities();
        assertNotNull(caps);
        assertFalse(caps.supports(ProviderCapability.CONDITIONAL_CREATE));
        assertFalse(caps.supports(ProviderCapability.CONDITIONAL_WRITE));
    }

    private static ContentDigest computeSha256(String content) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes());
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return ContentDigest.sha256(hex.toString());
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 computation failed", e);
        }
    }
}
