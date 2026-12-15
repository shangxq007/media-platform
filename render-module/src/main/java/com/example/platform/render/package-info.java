@org.springframework.modulith.ApplicationModule(
        displayName = "Render",
        allowedDependencies = {
            "shared :: postgres", // Controlled PG18 tests for mutation scope and startup recovery.
            "usage :: observations",
            "marketplace :: events", "marketplace :: api",
            "timeline :: reviews", "timeline :: revision", "timeline :: composition", "timeline :: serialization",
            "ai",
            "ai :: API",
            "ai :: domain",
            "ai :: video",
            "billing :: app",
            "billing :: domain",
            "billing :: usage",
            "entitlement",
            "entitlement :: domain",
            "entitlement :: commercial",
            "shared",
            "identity :: authorization", "identity :: projects", "identity :: workspace",
            "storage",
            "storage :: API",
            "storage :: domain", "storage :: contract", "artifact :: events", "artifact :: app", "artifact :: domain",
            "outbox :: coordination", "outbox :: app", "outbox :: events",
            "workflow",
            "extension",
            "extension :: contracts",
            "extension :: domain",
            "media", "media :: assets", "media :: identity", "media :: model",
            "audio",
            "operation :: invocation",
            "operation :: batch",
            "operation :: operation",
            "sandbox :: API", "sandbox :: Execution"
        ,
            "fontpipeline"
        ,
            "fonttext :: manifest",
            "fonttext :: resource",
            "fonttext :: security",
            "fonttext :: typography",
            "media :: stream",
            "timeline :: canonical",
            "timeline :: effect",
            "timeline :: version"
        ,
            "fontpipeline :: manifest",
            "fontpipeline :: sanitize"
        ,
            "extension :: runtime",
            "typedschema :: jooq-tables"
        ,
            "shared :: digest",
            "shared :: identity",
            "shared :: time",
            "shared :: web"
        ,
            "audio :: mix",
            "colorimage",
            "fonttext :: resolution",
            "fonttext :: text",
            "operation :: plan",
            "timeline :: canonicalmodel",
            "timeline :: clip",
            "timeline :: diff",
            "timeline :: relationship",
            "timeline :: revisioncommand",
            "timeline :: selection",
            "timeline :: temporal"
        ,
            "shared :: authorization",
            "shared :: capability"
,
            "graph :: api",
            "graph :: result"
        }
)
package com.example.platform.render;
