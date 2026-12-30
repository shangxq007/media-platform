package com.example.platform.runtime.mediatask;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import com.example.platform.execution.taskgraph.ProviderBoundExecutableTaskGraph;
import com.example.platform.providerplugin.ProviderPluginContribution;
import com.example.platform.workerfabric.domain.*;
import com.example.platform.workerfabric.reuse.TaskRuntimeExecutionConstructionException;
import java.util.Optional;
import com.example.platform.workerfabric.reuse.AdmissionCapacityRetryableException;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class MediaTaskGrantOwnershipTest {
    final ExecutableTaskId task=new ExecutableTaskId("a".repeat(64));
    AssignmentGrant grant(String job,long attempt) {
        var grant = mock(AssignmentGrant.class);
        when(grant.requestWorkId()).thenReturn(MediaTaskGrantMinter.requestWorkId(job,task,attempt));
        when(grant.executableTaskId()).thenReturn(task);
        return grant;
    }
    @Test void activeGrantBelongsToItsExactJobRequest() {
        assertDoesNotThrow(()->MediaTaskGrantMinter.requireOwnedGrant(grant("job-a",1),"job-a",task,1));
        assertThrows(AdmissionCapacityRetryableException.class,()->MediaTaskGrantMinter.requireOwnedGrant(grant("job-a",1),"job-b",task,1));
    }
    @Test void changedActivityAttemptCannotReclaimOldLiveGrant() {
        assertThrows(AdmissionCapacityRetryableException.class,()->MediaTaskGrantMinter.requireOwnedGrant(grant("job-a",1),"job-a",task,2));
    }
    private final AtomicAssignmentGrantBoundary boundary = mock(AtomicAssignmentGrantBoundary.class);
    private final MediaTaskGrantMinter minter = spy(new MediaTaskGrantMinter(
            mock(WorkerFabricRegistrationBoundary.class), boundary, mock(NativePullAdmissionPort.class),
            mock(AdmissionEvidenceProducer.class), mock(ReservationFeasibilityQuery.class),
            java.time.Clock.systemUTC(), WorkerRuntimeIncarnationId.of("local-test")));
    private final ProviderBoundExecutableTaskGraph graph = mock(ProviderBoundExecutableTaskGraph.class);
    private final ProviderPluginContribution contribution = mock(ProviderPluginContribution.class);

    @Test void postMintRereadRejectsOwnershipTakenByAnotherJob() {
        var catalog=mock(com.example.platform.providerplugin.ProviderPluginCatalog.class);
        var executable=mock(com.example.platform.execution.taskgraph.ExecutableTask.class);
        when(catalog.find(executable.providerBindingPin())).thenReturn(java.util.Optional.of(contribution));
        var ownGrant=grant("job-a",1);var foreignGrant=grant("job-b",1);
        when(boundary.findCurrentGrant(task)).thenReturn(java.util.Optional.empty(),java.util.Optional.of(foreignGrant));
        doReturn(new MediaTaskGrantMinter.Result.Minted(MediaTaskGrantMinter.requestWorkId("job-a",task,1),ownGrant))
                .when(minter).mint("job-a",task,graph,contribution,1L);
        var activity=new MediaTaskActivity(mock(com.example.platform.execution.binding.BoundGraphInputStore.class),boundary,
                mock(com.example.platform.workerfabric.reuse.RuntimeClosedLoopOrchestrator.class),mock(MediaTaskPublicationSettings.class),minter,catalog);
        assertThrows(AdmissionCapacityRetryableException.class,
                () -> activity.currentGrantOrMint("job-a", task, graph, executable, 1L));
        verify(minter).mint("job-a", task, graph, contribution, 1L);
        verify(minter,never()).requireLocalGrant(any());
    }

    @Test void anotherDeliveryOfTheSameCapabilityCannotReuseItsPredecessorsGrant() {
        var owner = MediaTaskGrantMinter.scheduledAdmissionOwner("exec:epoch:1", "run", "activity");
        var grant = grant(owner, 1);
        when(boundary.findCurrentGrant(task)).thenReturn(Optional.of(grant));
        for (var other : java.util.List.of(
                MediaTaskGrantMinter.scheduledAdmissionOwner("exec:epoch:2", "run", "activity"),
                MediaTaskGrantMinter.scheduledAdmissionOwner("exec:epoch:1", "other", "activity"),
                MediaTaskGrantMinter.scheduledAdmissionOwner("exec:epoch:1", "run", "retry"))) {
            assertThrows(AdmissionCapacityRetryableException.class,
                    () -> minter.currentGrantOrMint(other, task, graph, () -> fail("unexpected mint"), 1));
        }
        verify(minter, never()).requireLocalGrant(any());
        doNothing().when(minter).requireLocalGrant(grant);
        assertSame(grant, minter.currentGrantOrMint(owner, task, graph, () -> fail("unexpected mint"), 1));
        verify(minter).requireLocalGrant(grant);
    }

    @Test void rejectionOrMissingEvidenceCannotFallThroughToAnotherWorkersGrant() {
        var work = MediaTaskGrantMinter.requestWorkId("job",task,1);
        var other = grant("other", 1);
        when(boundary.findCurrentGrant(task)).thenReturn(Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.of(other));
        doReturn(new MediaTaskGrantMinter.Result.Rejected(work,"ADMISSION_REJECTED: RESERVATION_CONFLICT"),
                new MediaTaskGrantMinter.Result.Rejected(work,"REGISTRATION_STALE"),
                new MediaTaskGrantMinter.Result.Unavailable(work,java.util.List.of("host")))
                .when(minter).mint("job", task, graph, contribution, 1L);
        assertThrows(AdmissionCapacityRetryableException.class,
                () -> minter.currentGrantOrMint("job", task, graph, () -> contribution, 1));
        for (String expected : java.util.List.of("GRANT_MINT_REJECTED", "GRANT_ABSENT")) {
            var failure = assertThrows(TaskRuntimeExecutionConstructionException.class,
                    () -> minter.currentGrantOrMint("job", task, graph, () -> contribution, 1));
            assertTrue(failure.getMessage().startsWith(expected));
        }
        verify(boundary, times(3)).findCurrentGrant(task);
        verify(minter, never()).requireLocalGrant(any());
    }
}
