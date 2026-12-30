package com.example.platform.storage.opendal.conformance;

import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.error.StorageError;
import com.example.platform.storage.opendal.OpenDalProviderConfiguration;
import com.example.platform.storage.opendal.OpenDalStorageException;
import com.example.platform.storage.opendal.OpenDalStorageProvider;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Minimal native smoke test — proves OpenDAL Java binding can initialize
 * before running full conformance suite.
 */
class OpenDalNativeSmokeTest {

    @Test void unresolvedS3NeverFallsBackToAmbientCredentialsOrLocalStorage() {
        for (String reference : new String[] {null, "", "private-reference"}) {
            var config = new OpenDalProviderConfiguration(new StorageProviderId("unresolved"),
                    "s3", null, "local", "http://127.0.0.1:1", "fixture", reference, null);
            var error = assertThrows(OpenDalStorageException.class, () -> OpenDalStorageProvider.create(config));
            assertEquals(StorageError.ErrorCode.STORAGE_PROVIDER_UNAVAILABLE, error.platformErrorCode());
            assertEquals("S3 credential binding unavailable", error.getMessage());
            assertNull(error.getCause());
            assertFalse(config.toString().contains("private-reference"));
        }
    }

    @Test void unknownBackendIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new OpenDalProviderConfiguration(
                new StorageProviderId("invalid"), "unknown", null, null, null, null, null, null));
    }

    @Test void nativeLibraryLoads() {
        // This will throw if native library cannot be loaded
        assertDoesNotThrow(() -> {
            org.apache.opendal.NativeLibrary.loadLibrary();
        });
    }

    @Test void memoryOperatorCanBeCreated() {
        assertDoesNotThrow(() -> {
            var operator = org.apache.opendal.Operator.of("memory", java.util.Map.of());
            assertNotNull(operator);
            operator.close();
        });
    }
}
