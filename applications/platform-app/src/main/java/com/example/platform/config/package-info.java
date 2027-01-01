@org.springframework.modulith.ApplicationModule(
        displayName = "Config",
        allowedDependencies = {
            "shared :: postgres",
            // Authenticated source operations and exact clip windows for frame/receipt projections.
            "security", "timeline :: clip", "timeline :: temporal", "artifact :: contract",
            "media :: probe", "contract :: media",
            "media :: stream",
            "bmfprovider",
            "render :: renderplan",
            "timeline :: app",
            "timeline :: canonical",
            "timeline :: effect",
            "timeline :: version",
            "workflow :: mediatask"
        ,
            "providerplugin",
            "providerplugin :: execution",
            "shared"
        ,
            "audio :: mix",
            "shared :: digest",
            "artifact :: app",
            "artifact :: domain",
            "composition :: app",
            "execution :: admission",
            "execution :: binding",
            "execution :: compatibility",
            "execution :: domain",
            "execution :: planning",
            "execution :: provider",
            "execution :: taskgraph",
            "extension :: contracts", "extension :: app",
            "extension :: domain",
            "identity :: authorization",
            "identity :: projects",
            "notification :: event",
            "notification :: events",
            "notification :: ingress",
            "outbox :: app",
            "outbox :: events",
            "providerplugin :: Execution",
            "render :: API",
            "render :: app",
            "render :: requests",
            "render :: timeline",
            "sandbox :: API",
            "sandbox :: Execution",
            "storage :: API",
            "timeline :: shotlabels", "timeline :: revision"
        ,
            "typedschema :: jooq-tables"
        ,
            "shared :: identity",
            "shared :: time",
            "shared :: web"
        ,
            "shared :: authorization"
        }
)
package com.example.platform.config;
