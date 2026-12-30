package com.example.platform.identity.app;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;


class ApiKeyRepositoryTest extends IdentityPostgresFixture {

    private ApiKeyRepository repository;

    @BeforeEach
    void setUp() {
        repository = new ApiKeyRepository(dsl);
    }

    @Test
    void saveAndFindByHashedKey() {
        ApiKeyRecord record = new ApiKeyRecord("ak_1", "tenant-1", "abc12345", "hash1", "service-a",
                Instant.now(), null, null);
        repository.save(record);

        Optional<ApiKeyRecord> found = repository.findByHashedKey("hash1");
        assertTrue(found.isPresent());
        assertEquals("ak_1", found.get().id());
        assertEquals("service-a", found.get().principal());
    }

    @Test
    void findByHashedKeyReturnsEmptyForUnknown() {
        Optional<ApiKeyRecord> found = repository.findByHashedKey("nonexistent");
        assertTrue(found.isEmpty());
    }

    @Test
    void findAllReturnsAllRecords() {
        repository.save(new ApiKeyRecord("ak_1", "t1", "fp1", "hash1", "p1", Instant.now(), null, null));
        repository.save(new ApiKeyRecord("ak_2", "t1", "fp2", "hash2", "p2", Instant.now(), null, null));

        repository.save(new ApiKeyRecord("ak_3", "t2", "fp3", "hash3", "p3", Instant.now(), null, null));
        List<ApiKeyRecord> all = repository.findByTenant("t1");
        assertEquals(List.of("ak_3"), repository.findByTenant("t2").stream().map(ApiKeyRecord::id).toList());
        assertTrue(all.stream().allMatch(row -> row.tenantId().equals("t1")));
        assertEquals(2, all.size());
    }

    @Test
    void findByFingerprintReturnsCorrectRecord() {
        repository.save(new ApiKeyRecord("ak_1", "t1", "fp1", "hash1", "p1", Instant.now(), null, null));
        repository.save(new ApiKeyRecord("ak_2", "t1", "fp2", "hash2", "p2", Instant.now(), null, null));

        Optional<ApiKeyRecord> found = repository.findByFingerprint("fp1");
        assertTrue(found.isPresent());
        assertEquals("ak_1", found.get().id());
    }

    @Test
    void ambiguousShortFingerprintsDoNotIdentifyEitherBinding() {
        for (String id : List.of("first", "second")) {
            repository.save(new ApiKeyRecord(id, id, "same", id, id, Instant.EPOCH, null, null));
            assertEquals(id, repository.findByHashedKey(id).orElseThrow().id());
        }
        assertTrue(repository.findByFingerprint("same").isEmpty());
    }

    @Test
    void updateLastUsedAtPersists() {
        repository.save(new ApiKeyRecord("ak_1", "t1", "fp1", "hash1", "p1", Instant.now(), null, null));

        OffsetDateTime now = OffsetDateTime.parse("2025-12-31T23:50:10.123456-06:00");
        repository.updateLastUsedAt("hash1", now);

        Optional<ApiKeyRecord> found = repository.findByHashedKey("hash1");
        assertTrue(found.isPresent());
        assertNotNull(found.get().lastUsedAt());
        assertEquals(now.toInstant(), found.get().lastUsedAt());
    }

    @Test
    void updateRevokedAtMarksAsRevoked() {
        repository.save(new ApiKeyRecord("ak_1", "t1", "fp1", "hash1", "p1", Instant.now(), null, null));

        OffsetDateTime now = OffsetDateTime.parse("2026-01-01T01:02:03.456789+08:00");
        assertTrue(repository.updateRevokedAt("hash1", now));
        assertFalse(repository.updateRevokedAt("hash1", now.plusDays(1)));
        repository.updateLastUsedAt("hash1", now.plusDays(1));

        Optional<ApiKeyRecord> found = repository.findByHashedKey("hash1");
        assertTrue(found.isPresent());
        assertNotNull(found.get().revokedAt());
        assertEquals(now.toInstant(), found.get().revokedAt());
        assertNull(found.get().lastUsedAt());
    }
}
