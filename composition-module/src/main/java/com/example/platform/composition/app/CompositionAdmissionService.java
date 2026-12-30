package com.example.platform.composition.app;

import com.example.platform.execution.admission.PlatformExecutionAdmissionPort;
import com.example.platform.execution.planning.PlatformExecutionPlan;
import com.example.platform.execution.admission.ProviderBoundExecutionPlan;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import org.springframework.stereotype.Service;
import com.example.platform.composition.app.CompositionAdmissionRepository.AdmissionRecord;

/** Durable Composition admission facade over the one platform admission contract. */
@Service
public class CompositionAdmissionService implements PlatformExecutionAdmissionPort {
    private final CompositionAdmissionRepository repository;
    private final CompositionQuotaChargePort quota;
    private final CompositionResultRepository results;
    private final CompositionAccess access;
    private final CompositionPublishedRevisionAuthority revisions;
    private final CompositionProviderBoundCapabilityAuthority capabilities;
    private final CompositionResourceResolver resources;
    private final CompositionEntitlementQuotaResolver entitlements;

    public CompositionAdmissionService(CompositionAdmissionRepository repository,
            CompositionQuotaChargePort quota, CompositionResultRepository results,
            CompositionAccess access, CompositionPublishedRevisionAuthority revisions,
            CompositionProviderBoundCapabilityAuthority capabilities,
            CompositionResourceResolver resources, CompositionEntitlementQuotaResolver entitlements) {
        this.repository = Objects.requireNonNull(repository);
        this.quota = Objects.requireNonNull(quota);
        this.results = Objects.requireNonNull(results);
        this.access = Objects.requireNonNull(access); this.revisions = Objects.requireNonNull(revisions);
        this.capabilities = Objects.requireNonNull(capabilities); this.resources = Objects.requireNonNull(resources);
        this.entitlements = Objects.requireNonNull(entitlements);
    }

    /** Production Composition entry: only selectors and request intent cross this boundary. */
    @Transactional
    public AdmissionDecision admit(CompositionAdmissionRequest request) {
        var authenticated = access.resolve(request.workspaceSelection());
        var scope = new ProviderBoundExecutionPlan.Scope(authenticated.tenantId(), authenticated.workspaceId(), authenticated.actorId());
        ProviderBoundExecutionPlan plan = CompositionProviderBoundExecutionPlanAdapter.lower(revisions, capabilities, resources, entitlements, scope,
                request.compositionId(), request.publishedVersion(), request.idempotencyKey(), null,
                request.cancellationPolicy(), request.retryPolicy(), request.parameters());
        return admitResolved(plan);
    }

    private AdmissionDecision admitResolved(ProviderBoundExecutionPlan plan) {
        var existing = repository.find(plan.scope().tenantId(), plan.scope().workspaceId(), plan.idempotency().key());
        if (existing.isPresent()) return confirmed(existing.get(), plan, false);

        // Current membership, grants and intent are resolved even for replay. Only new
        // admissions need free quota: the last unit may have paid for this exact key.
        var amount = plan.entitlementQuota().quotaUnits();
        if (plan.entitlementQuota().quotaRemaining().compareTo(amount) < 0)
            throw new IllegalArgumentException("published Composition estimate exceeds remaining quota");

        var record = repository.admit(plan);
        // A concurrent INSERT may have won after find() returned empty.
        if (record.quotaCharged()) return confirmed(record, plan, false);
        requireSameRequest(record, plan);
        String id = record.executionId();
        if (!repository.claimQuotaCharge(id))
            return confirmed(repository.findByExecutionId(id).orElseThrow(), plan, false);
        try {
            quota.charge(plan, id);
            repository.markQuotaCharged(id, amount);
            return confirmed(repository.findByExecutionId(id).orElseThrow(), plan, true);
        } catch (RuntimeException failure) {
            repository.deleteUncharged(id);
            throw failure;
        }
    }

    public static final class AdmissionConflict extends IllegalArgumentException {
        private AdmissionConflict() {
            super("idempotency key conflicts with an accepted Composition request");
        }
    }

    private static void requireSameRequest(AdmissionRecord record, ProviderBoundExecutionPlan plan) {
        var saved = record.plan();
        if (saved == null || !plan.scope().equals(saved.scope())
                || !plan.scope().actorId().equals(record.actorId())
                || !plan.scope().tenantId().equals(record.tenantId())
                || !plan.scope().workspaceId().equals(record.workspaceId())
                || !plan.publishedRevision().equals(saved.publishedRevision())
                || !plan.publishedRevision().subjectId().equals(record.compositionId())
                || plan.publishedRevision().revision() != record.compositionRevision()
                || !plan.idempotency().equals(saved.idempotency())
                || !plan.idempotency().key().equals(record.idempotencyKey())
                || !plan.idempotency().requestHash().equals(record.requestHash())
                || !plan.planFingerprint().equals(saved.planFingerprint())
                || !plan.planFingerprint().value().equals(record.planFingerprint())
                || plan.entitlementQuota().quotaUnits().compareTo(saved.entitlementQuota().quotaUnits()) != 0)
            throw new AdmissionConflict();
    }

    @Override public AdmissionDecision admit(PlatformExecutionPlan plan) { throw new IllegalArgumentException("caller-constructed Composition plans are not accepted"); }
    @Override public boolean cancel(String executionId, long generation) { return repository.transition(executionId, generation, "ADMITTED", "CANCELLED"); }
    @Override public boolean retry(String executionId, long generation) { return repository.transition(executionId, generation, "FAILED", "RETRYING"); }
    @Override public Optional<com.example.platform.execution.result.PlatformCompletionReference> completed(String tenant, String key, String hash) { return results.findByIdempotency(tenant, key, hash); }
    private static AdmissionDecision confirmed(AdmissionRecord record, ProviderBoundExecutionPlan plan,
                                               boolean newlyAdmitted) {
        requireSameRequest(record, plan);
        if (!record.quotaCharged() || record.quotaChargedUnits() == null
                || plan.entitlementQuota().quotaUnits().compareTo(record.quotaChargedUnits()) != 0)
            throw new IllegalStateException("Composition quota charge is unconfirmed");
        return new AdmissionDecision(record.executionId(), record.ownershipGeneration(), newlyAdmitted,
                record.state(), record.quotaCharged(), record.plan());
    }
}
