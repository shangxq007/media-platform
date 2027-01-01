package com.example.platform.operation.batch;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Reviewed, caller-declared editorial evidence for one ordered operation.
 * It is not an authorization, a new Timeline document, or a substitute for the saved-label fence.
 */
@org.springframework.modulith.NamedInterface("batch")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProposalBasis(
        int stepIndex,
        Source source,
        LabelOrigin labelOrigin,
        Integer savedLabelVersion,
        String observationDigest,
        VersionedReference template,
        VersionedReference policy,
        DetectedSplitFramePair framePair) {

    public ProposalBasis(int stepIndex, Source source, LabelOrigin labelOrigin, Integer savedLabelVersion,
                         String observationDigest, VersionedReference template, VersionedReference policy) {
        this(stepIndex, source, labelOrigin, savedLabelVersion, observationDigest, template, policy, null);
    }

    public static final String ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,79}";
    public static final String DIGEST_PATTERN = "[0-9a-f]{64}";

    public enum Source { GENERATED, TEMPLATE, IMPORTED_PACKET, DETECTED_SPLIT }
    public enum LabelOrigin { SAVED, DRAFT, IMPORTED, EXPLICIT, UNKNOWN, NOT_APPLICABLE }

    public record VersionedReference(String id, int version, String digest) {
        public VersionedReference {
            if (id == null || !id.matches(ID_PATTERN) || version < 1 || !validDigest(digest)) {
                throw new IllegalArgumentException("Invalid versioned editorial reference");
            }
        }
    }

    public ProposalBasis {
        if (stepIndex < 0 || stepIndex >= OperationBatchRequest.MAX_STEPS || source == null || labelOrigin == null) {
            throw new IllegalArgumentException("Invalid proposal step or origin");
        }
        if ((labelOrigin == LabelOrigin.SAVED) != (savedLabelVersion != null)
                || savedLabelVersion != null && savedLabelVersion < 1) {
            throw new IllegalArgumentException("Only saved labels carry a positive saved-label version");
        }
        if (observationDigest != null && !validDigest(observationDigest)) {
            throw new IllegalArgumentException("An observation reference must be a SHA-256 digest");
        }
        if (source != Source.DETECTED_SPLIT && (framePair != null || labelOrigin == LabelOrigin.NOT_APPLICABLE)) {
            throw new IllegalArgumentException("Only a detected split can cite reviewed frames");
        }
        switch (source) {
            case DETECTED_SPLIT -> {
                if (labelOrigin != LabelOrigin.NOT_APPLICABLE || framePair == null || template != null || policy != null
                        || !framePair.referenceDigest().equals(observationDigest)) {
                    throw new IllegalArgumentException("Detected splits require their exact reviewed frame reference");
                }
            }
            case GENERATED -> {
                if (template != null || policy == null || labelOrigin == LabelOrigin.EXPLICIT
                        || labelOrigin == LabelOrigin.UNKNOWN || (labelOrigin != LabelOrigin.SAVED && observationDigest == null)) {
                    throw new IllegalArgumentException("Generated proposals require their policy and label evidence");
                }
            }
            case TEMPLATE -> {
                if (template == null || (labelOrigin != LabelOrigin.SAVED && labelOrigin != LabelOrigin.EXPLICIT)
                        || observationDigest != null) {
                    throw new IllegalArgumentException("Template proposals require a template and reviewed bindings");
                }
            }
            case IMPORTED_PACKET -> {
                if (template != null || policy != null || labelOrigin != LabelOrigin.UNKNOWN || observationDigest == null) {
                    throw new IllegalArgumentException("An imported packet cannot claim saved labels or policy");
                }
            }
        }
    }

    private static boolean validDigest(String value) { return value != null && value.matches(DIGEST_PATTERN); }
}
