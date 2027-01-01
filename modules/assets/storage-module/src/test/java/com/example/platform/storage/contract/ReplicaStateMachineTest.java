package com.example.platform.storage.contract;
import com.example.platform.storage.contract.replica.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplicaStateMachineTest {
    @Test void pendingToUploading_isValid() {
        assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.PENDING, ReplicaState.UPLOADING));
    }
    @Test void pendingToVerifying_isIllegal() {
        assertFalse(StorageReplicaStateMachine.canTransition(ReplicaState.PENDING, ReplicaState.VERIFYING));
    }
    @Test void verifyingToAvailable_isValid() {
        assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.VERIFYING, ReplicaState.AVAILABLE));
    }
    @Test void deletedToAvailable_isIllegal() {
        assertFalse(StorageReplicaStateMachine.canTransition(ReplicaState.DELETED, ReplicaState.AVAILABLE));
    }
    @Test void availableToUploadingOverwrite_isIllegal() {
        assertFalse(StorageReplicaStateMachine.canTransition(ReplicaState.AVAILABLE, ReplicaState.UPLOADING));
    }
    @Test void failedToAvailableWithoutNewAttempt_isIllegal() {
        assertFalse(StorageReplicaStateMachine.canTransition(ReplicaState.FAILED, ReplicaState.AVAILABLE));
    }
    @Test void failedToUploading_isValid() {
        assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.FAILED, ReplicaState.UPLOADING));
    }
    @Test void deletingToDeleted_isValid() {
        assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.DELETING, ReplicaState.DELETED));
    }
    @Test void failedRetriesMustUploadAndVerifyAgain() {
        for (var failure : java.util.List.of(ReplicaState.UPLOADING, ReplicaState.VERIFYING, ReplicaState.DELETING)) {
            assertTrue(StorageReplicaStateMachine.canTransition(failure, ReplicaState.FAILED));
            assertFalse(StorageReplicaStateMachine.canTransition(ReplicaState.FAILED, ReplicaState.VERIFYING));
            assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.FAILED, ReplicaState.UPLOADING));
            assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.UPLOADING, ReplicaState.VERIFYING));
            assertTrue(StorageReplicaStateMachine.canTransition(ReplicaState.VERIFYING, ReplicaState.AVAILABLE));
            assertFalse(StorageReplicaStateMachine.canTransition(ReplicaState.DELETED, ReplicaState.AVAILABLE));
        }
    }
}
