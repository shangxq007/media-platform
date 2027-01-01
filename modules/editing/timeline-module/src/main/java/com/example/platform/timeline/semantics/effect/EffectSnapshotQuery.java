package com.example.platform.timeline.semantics.effect;

import java.util.Optional;

/** Read-only, immutable revision evidence for an authorized scope. */
public interface EffectSnapshotQuery {
    /**
     * Ownership-scoped exact historical lookup
     * (AUTHORITATIVE_SNAPSHOT_LOOKUP_IS_OWNERSHIP_SCOPED_V1): the snapshot is
     * resolved only if it belongs to (projectId, tenantId). A globally
     * guessable id WITHOUT matching ownership resolves to empty / FAIL CLOSED.
     */
    Optional<EffectSemanticSnapshot> findById(String projectId, String tenantId,
                                              EffectSemanticSnapshotId id);
}
