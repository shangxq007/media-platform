/**
 * Project authoring, pinned production review and adoption. This module owns the V9 creative
 * catalog and proposal transactions. Timeline writes remain canonical Operation batches.
 */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {
        "security", "identity :: authorization", "identity :: projects", "render :: project-sources", "shared :: authorization",
        "artifact :: app", "artifact :: contract", "shared :: digest", "shared :: identity", "shared :: time",
        "operation :: application", "operation :: batch", "operation :: operation",
        // Proposal adjustments carry typed keyframes and transforms. Operation still owns writes.
        "timeline :: effect", "timeline :: canonicalmodel",
        "timeline :: canonical", "timeline :: revision", "timeline :: clip", "timeline :: temporal",
        "prompt", "workflow", "workflow :: authorization", "sandbox :: API",
        "operation :: invocation", "timeline :: version",
        "typedschema :: jooq-tables", "typedschema :: records"
})
package com.example.platform.creative;
