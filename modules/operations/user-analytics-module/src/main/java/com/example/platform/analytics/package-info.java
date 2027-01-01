@ApplicationModule(
        displayName = "Reports and natural language queries",
        allowedDependencies = {
            "shared :: postgres",
                "shared",
                "identity",
                "identity :: authorization",
                "identity :: workspace",
                "ai :: API",
                "ai :: domain",
                "audit-ports :: api",
                "policy :: feature-flags",
                "shared :: authorization",
                "observability",
                "outbox",
                "audit"
        ,
            "shared :: web"
        }
)
package com.example.platform.analytics;

import org.springframework.modulith.ApplicationModule;
