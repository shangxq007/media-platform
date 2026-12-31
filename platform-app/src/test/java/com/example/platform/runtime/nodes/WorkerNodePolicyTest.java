package com.example.platform.runtime.nodes;

import com.example.platform.runtime.admin.WorkerNodePolicy;

import com.example.platform.runtime.admin.WorkerNodePolicy.Enrollment;
import com.example.platform.runtime.admin.WorkerNodePolicy.Inventory;
import com.example.platform.runtime.admin.WorkerNodePolicy.Node;
import com.example.platform.runtime.admin.WorkerNodePolicy.Offer;
import com.example.platform.runtime.admin.WorkerNodePolicy.Reserved;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerNodePolicyTest {
    @Test void onlyTheSelectedProcessOnTheMediaQueueMayAttemptAdmission() {
        String media = com.example.platform.workflow.temporal.RenderTaskQueue.NAME;
        NativeWorkerDispatch.requireSelectedProcess(media, "current", "current");
        for (String selected : new String[]{null, "", "superseded"}) {
            var failure = org.junit.jupiter.api.Assertions.assertThrows(io.temporal.failure.ApplicationFailure.class,
                    () -> NativeWorkerDispatch.requireSelectedProcess(media, selected, "current"));
            assertThat(failure.getType()).isEqualTo("NATIVE_ROUTE_CHANGED");
            assertThat(failure.getOriginalMessage()).isEqualTo(selected == null ? "MISSING_SELECTION" : "SUPERSEDED_PROCESS");
            assertThat(failure.isNonRetryable()).isTrue();
        }
        assertThatThrownBy(() -> NativeWorkerDispatch.requireSelectedProcess("current", "current", "current"))
                .isInstanceOf(io.temporal.failure.ApplicationFailure.class).hasMessageContaining("WRONG_ACTIVITY_QUEUE");
    }

    private static final String KEY="media.thumbnail@reviewed-pin";
    private static final Enrollment ENROLLMENT=new Enrollment("a","studio","t","w","Worker",null);
    private static final Offer VERIFIED=new Offer(KEY,"media.thumbnail","1.0","cpu","reviewed-pin",true,true,"VERIFIED",500,200,300,List.of(),java.util.Map.of());
    private static final WorkerNodePolicy ENABLED=new WorkerNodePolicy(Set.of(KEY),Set.of(),2,false,null,null,null);
    private static final Reserved IDLE=new Reserved(0,0,0);
    private static Node observed(WorkerNodePolicy desired, long version, long ack, boolean online,
                                 List<Offer> visible, int sharedOccupancy, Reserved reserved) {
        var facts=new Inventory(visible,List.of(),2,false,1000,1024,2048,900,1400,"allowlist","CPU","test",640,480,null);
        return new Node(ENROLLMENT,version,desired,ack,5,"incarnation","observed",online,0,sharedOccupancy,1,reserved,reserved,facts);
    }
    @Test void admissionRequiresCurrentObservationApprovalAndExactQualifiedBinding() {
        assertThat(observed(ENABLED,1,1,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isNull();
        assertThat(observed(ENABLED,0,0,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("PENDING_ACKNOWLEDGEMENT");
        assertThat(observed(ENABLED,2,1,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("PENDING_ACKNOWLEDGEMENT");
        assertThat(observed(ENABLED,1,1,false,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("OFFLINE");
        assertThat(observed(ENABLED,1,1,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of("media.thumbnail@different"))).isEqualTo("UNSUPPORTED");
        assertThat(observed(ENABLED,1,1,true,List.of(),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("UNSUPPORTED");
        var disabled=new WorkerNodePolicy(Set.of(),Set.of(),1,false,null,null,null);
        assertThat(observed(disabled,2,2,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("PROHIBITED");
    }
    @Test void capacityDistinguishesTransientContentionFromPermanentCeilings() {
        assertThat(observed(ENABLED,1,1,true,List.of(VERIFIED),1,IDLE).unavailable(Set.of(KEY))).isEqualTo("BUSY");
        assertThat(observed(ENABLED,1,1,true,List.of(VERIFIED),0,new Reserved(501,0,0)).unavailable(Set.of(KEY))).isEqualTo("BUSY");
        var limited=new WorkerNodePolicy(Set.of(KEY),Set.of(),2,false,499L,null,null);
        assertThat(observed(limited,1,1,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("RESOURCE_LIMIT");
        var drain=new WorkerNodePolicy(Set.of(KEY),Set.of(),2,true,null,null,null);
        assertThat(observed(drain,2,1,true,List.of(VERIFIED),0,IDLE).unavailable(Set.of(KEY))).isEqualTo("DRAINING");
    }
    @Test void fullGraphPermanentlyMissingAnOfferDoesNotWaitForCapacity() {
        var node=observed(ENABLED,1,1,true,List.of(VERIFIED),0,new Reserved(800,0,0));
        assertThat(node.getStatus()).isEqualTo("BUSY");
        assertThat(node.getOfferStatus()).containsEntry(KEY,"BUSY");
        assertThat(node.unavailable(new java.util.LinkedHashSet<>(List.of(KEY,"unbound")))).isEqualTo("UNSUPPORTED");
        for (var resources : List.of(new Reserved(0,900,0),new Reserved(0,0,1900))) {
            assertThat(observed(ENABLED,1,1,true,List.of(VERIFIED),0,resources).getStatus()).isEqualTo("BUSY");
        }
        assertThat(observed(ENABLED,1,1,true,List.of(VERIFIED),0,IDLE).getStatus()).isEqualTo("AVAILABLE");
    }
    @Test void withdrawalPermitsRetainingOrRemovingSavedDeviceDuringRestriction() {
        var selected=new WorkerNodePolicy(Set.of(KEY),Set.of("device-a"),2,false,null,null,null);
        var paused=new WorkerNodePolicy(Set.of(KEY),Set.of("device-a"),2,true,null,null,null);
        var disabled=new WorkerNodePolicy(Set.of(),Set.of("device-a"),2,false,null,null,null);
        for(boolean online : List.of(true,false)) {
            var withdrawn=observed(selected,2,2,online,List.of(VERIFIED),0,IDLE);
            WorkerNodeStore.validateDevices(withdrawn,paused);
            WorkerNodeStore.validateDevices(withdrawn,disabled);
            WorkerNodeStore.validateDevices(withdrawn,ENABLED);
            assertThatThrownBy(()->WorkerNodeStore.validateDevices(observed(ENABLED,3,3,online,List.of(VERIFIED),0,IDLE),selected))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void localExplicitEmptyAndInvalidSettingsHaveDistinctMeanings() throws Exception {
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var hidden=json.readValue("{\"mode\":\"allowlist\",\"allow\":[],\"disclose\":[]}",NativeWorkerInventory.Local.class);
        var automatic=json.readValue("{}",NativeWorkerInventory.Local.class);
        assertThat(hidden.allow()).isEmpty();assertThat(hidden.disclose()).isEmpty();
        assertThat(automatic.mode()).isEqualTo("automatic");assertThat(automatic.disclose()).isNull();
        assertThatThrownBy(()->json.readValue("{\"slots\":0}",NativeWorkerInventory.Local.class)).hasRootCauseInstanceOf(IllegalArgumentException.class);
    }
}
