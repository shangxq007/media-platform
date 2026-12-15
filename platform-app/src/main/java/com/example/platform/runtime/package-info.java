@org.springframework.modulith.ApplicationModule(
        displayName = "Runtime",
        allowedDependencies = {
            "shared :: postgres",
            "execution :: declaration",
            // Native inventory and bound task demand use versioned contracts.
            "shared :: capability", "execution :: composition", "extension :: domain",
            // Workflow worker installation and verification of admitted media.
            "workflow", "config :: mediaexecution", "render :: renderplan",
            "persistence :: binding",
            "bmfprovider",
            "workerfabric :: admission",
            "workerfabric :: domain",
            "workerfabric :: providernative",
            "workerfabric :: reuse",
            "workflow :: mediatask"
        ,
            "config",
            "datasource",
            "lifecycle",
            "production",
            "providerplugin",
            "shared"
        ,
            "artifact :: app",
            "artifact :: domain",
            "execution :: admission",
            "execution :: binding",
            "execution :: compatibility",
            "execution :: planning",
            "execution :: provider",
            "execution :: taskgraph",
            "extension :: contracts",
            "render :: API",
            "sandbox :: API",
            "storage :: API",
            "storage :: contract",
            "storage :: infrastructure",
            "workflow :: temporal"
        ,
            "shared :: digest",
            "shared :: identity",
            "shared :: web"
        }
)
package com.example.platform.runtime;
