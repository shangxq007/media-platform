@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
            "ingest :: report-tests", "shared :: postgres","audit-ports :: api",
            "shared",
            "identity :: authorization",
            "identity :: account",
            "observability :: context",
            "identity :: app",
            "identity :: domain",
            "entitlement :: app"
        ,
            "shared :: web"
        ,
            "shared :: authorization"
        })
package com.example.platform.security;
