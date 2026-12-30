@org.springframework.modulith.ApplicationModule(
        displayName = "Commerce",
        allowedDependencies = {
            "shared",
            "billing :: app",
            "billing :: domain",
            "entitlement :: app",
            "entitlement :: domain"
        ,
            "typedschema :: jooq-tables", "typedschema :: records"
        ,
            "shared :: web"
        })
package com.example.platform.commerce;
