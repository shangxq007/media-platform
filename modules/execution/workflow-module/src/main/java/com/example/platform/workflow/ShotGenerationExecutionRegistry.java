package com.example.platform.workflow;

import java.util.Optional;
import java.util.UUID;

/**
 * Admission and delivery transitions for a reviewed generation. The caller must first
 * authorize project or internal worker access. Contact reservations never grant approval.
 */
public interface ShotGenerationExecutionRegistry {
    public record Admission(String tenant, String project, UUID resultId, String runId,
                            String requestDigest, String profileDigest, String dispatchDomainDigest,
                            String budgetDigest, int maximumAttempts, long maxOutputBytes,
                            Generation.Modality modality) {
        public Admission {
            requireDigest(requestDigest, "request");
            requireDigest(profileDigest, "profile");
            requireDigest(dispatchDomainDigest, "execution domain");
            requireDigest(budgetDigest, "budget");
            if (tenant == null || project == null || resultId == null || runId == null || maximumAttempts < 1
                    || maxOutputBytes < 1 || maxOutputBytes>1_073_741_824L/maximumAttempts || modality == null)
                throw new IllegalArgumentException("Complete generation admission required");
        }
    }
    public record PublicStatus(UUID resultId, String runId, String requestDigest, String capabilityVersion,
                               String state, boolean cancellationRequested, String deliveryDigest) {}
    public record WorkerStatus(UUID resultId, String runId, String requestDigest, String profileDigest,
                               String dispatchDomainDigest, UUID providerJobId, String modality,
                               String state, boolean cancellationRequested,boolean providerContactMayHaveStarted) {}
    public record Dispatch(UUID providerJobId, String state, boolean submitAllowed, boolean cancellationWon,
                          boolean providerContactMayHaveStarted) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record PublishedDelivery(String artifactId,String contentDigest,String mediaStreamId,long deliveryBytes) {}

    public enum Refusal { BUDGET, AUTHORIZATION, INPUT, CANCELLED }

    static void requireDigest(String value, String name) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid " + name + " digest");
    }

    PublicStatus admit(Admission a, String capabilityVersion);

    Optional<WorkerStatus> forWorker(String tenant, String project, UUID resultId);

    Dispatch reserveDispatch(String tenant, String project, UUID resultId,
                                    String requestDigest, String profileDigest, String domainDigest);

    WorkerStatus accepted(String tenant, String project, UUID resultId, String profileDigest,
                                 String domainDigest, UUID providerJobId);

    Dispatch reserveProviderContact(String tenant, String project, UUID resultId,
                                           String requestDigest, String profileDigest, String domainDigest,
                                           String ownerDigest);

    WorkerStatus refuseContact(String tenant, String project, UUID resultId, String requestDigest,
            String profileDigest, String domainDigest, UUID providerJobId, String proof, Refusal reason);

    WorkerStatus outcome(String tenant, String project, UUID resultId, String profileDigest,
                                String domainDigest, UUID providerJobId, String next);

    boolean requestCancellation(String tenant, String project, UUID resultId);

    boolean reservePublication(String tenant, String project, UUID resultId,
                                      String profileDigest, String domainDigest, String deliveryDigest,long deliveryBytes);

    WorkerStatus published(String tenant, String project, UUID resultId, String profileDigest,
                                  String domainDigest, String deliveryDigest,long deliveryBytes,String artifactId,String mediaStreamId);

    PublishedDelivery publishedDelivery(String tenant,String project,UUID resultId);

    PublicStatus status(String tenant, String project, UUID resultId, String capabilityVersion);

    Optional<String> runId(String tenant, String project, UUID resultId);
}
