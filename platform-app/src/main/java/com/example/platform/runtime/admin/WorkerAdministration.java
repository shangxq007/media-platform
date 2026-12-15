package com.example.platform.runtime.admin;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Internal OD-030 administration. Tenant and workspace come from the authenticated request. */
public interface WorkerAdministration {
    List<WorkerNodePolicy.Node> list(String tenant, String workspace);
    Optional<WorkerNodePolicy.Node> find(String tenant, String workspace, String id);
    List<ActiveWork> activeWork(String tenant, String workspace, String id);
    Write change(String tenant, String workspace, String id, String actor, long expected,
                 UUID request, WorkerNodePolicy desired);

    public record ActiveWork(String workId,long policyVersion,String admittedAt,boolean currentProcess) {}
    public record Write(long version,boolean replayed) {}
    public static class Conflict extends RuntimeException { public Conflict(String message) { super(message); } }
}
