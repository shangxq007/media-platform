@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
            "shared :: postgres",
            "shared",
            "secrets :: API",
            "identity :: app",
            "ai :: domain"
        ,
            "typedschema :: jooq-tables"
        ,
            "shared :: web"
        })
package com.example.platform.app;
