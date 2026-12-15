@org.springframework.modulith.ApplicationModule(
        displayName = "Persistence",
        allowedDependencies = {
            "shared :: postgres", "execution :: planning",
            "typedschema :: records"
        ,
            "execution :: binding",
            "execution :: compatibility",
            "execution :: taskgraph",
            "typedschema :: jooq-tables"
        }
)
package com.example.platform.persistence;
