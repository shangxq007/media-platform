package com.example.platform.storage.contract;

import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.error.StorageError;
import com.example.platform.storage.contract.provider.*;
import com.example.platform.storage.contract.replica.*;
import com.example.platform.storage.contract.validation.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PropertyBasedStorageTest {
    @Test void digestCanonicalization_idempotence() {
        String sha = "E3B0C44298FC1C149AFBF4C8996FB92427AE41E4649B934CA495991B7852B855";
        ContentDigest d1 = ContentDigest.sha256(sha);
        ContentDigest d2 = ContentDigest.sha256(d1.canonicalValue());
        ContentDigest d3 = ContentDigest.sha256(d2.canonicalValue());
        assertEquals(d1.canonicalValue(), d2.canonicalValue());
        assertEquals(d2.canonicalValue(), d3.canonicalValue());
    }
    @Test void allReplicaTransitionsAgreeWithTheLifecycle() {
        for (ReplicaState from : ReplicaState.values()) {
            var allowed = switch (from) {
                case PENDING, FAILED -> List.of(ReplicaState.UPLOADING, ReplicaState.DELETING);
                case UPLOADING -> List.of(ReplicaState.VERIFYING, ReplicaState.FAILED, ReplicaState.DELETING);
                case VERIFYING -> List.of(ReplicaState.AVAILABLE, ReplicaState.FAILED, ReplicaState.DELETING);
                case AVAILABLE -> List.of(ReplicaState.QUARANTINED, ReplicaState.DELETING);
                case QUARANTINED -> List.of(ReplicaState.DELETING, ReplicaState.DELETED);
                case DELETING -> List.of(ReplicaState.DELETED, ReplicaState.FAILED);
                case DELETED -> List.of();
            };
            for (ReplicaState to : ReplicaState.values()) {
                assertEquals(allowed.contains(to), StorageReplicaStateMachine.canTransition(from, to), from + " -> " + to);
            }
        }
    }
    @Test void validatorDeterminism_identicalErrors() {
        StorageObjectId id = new StorageObjectId("dup");
        StorageValidationModel model = new StorageValidationModel(List.of(id, id), List.of(), List.of(), List.of(), List.of(), "storage-semantics-v1");
        var r1 = UnifiedStorageSemanticsValidator.validate(model);
        var r2 = UnifiedStorageSemanticsValidator.validate(model);
        var r3 = UnifiedStorageSemanticsValidator.validate(model);
        assertEquals(1, r1.errorCount());
        assertEquals(StorageError.ErrorCode.STORAGE_OBJECT_ALREADY_EXISTS, r1.errors().getFirst().code());
        assertEquals("dup", r1.errors().getFirst().objectId());
        assertEquals(r1.errors(), r2.errors());
        assertEquals(r2.errors(), r3.errors());
    }
    @Test void differentDigestValuesDoNotMatch() {
        ContentDigest d1 = ContentDigest.sha256("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        ContentDigest d2 = ContentDigest.sha256("a3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertFalse(d1.matches(d2));
    }
    @Test void capabilityOrdering_doesNotAffectCanonicalForm() {
        StorageProviderId pid = new StorageProviderId("s3");
        var caps1 = new StorageProviderCapabilities(pid, Map.of(
            ProviderCapability.RANGE_READ, CapabilitySupport.SUPPORTED,
            ProviderCapability.RENAME, CapabilitySupport.UNSUPPORTED
        ));
        var caps2 = new StorageProviderCapabilities(pid, Map.of(
            ProviderCapability.RENAME, CapabilitySupport.UNSUPPORTED,
            ProviderCapability.RANGE_READ, CapabilitySupport.SUPPORTED
        ));
        assertTrue(caps1.supports(ProviderCapability.RANGE_READ));
        assertTrue(caps2.supports(ProviderCapability.RANGE_READ));
        assertFalse(caps1.supportsOrEmulated(ProviderCapability.RENAME));
        assertEquals(caps1, caps2);
    }
}
