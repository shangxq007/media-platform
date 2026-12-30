@org.springframework.modulith.ApplicationModule(
        displayName = "Ingest",
        allowedDependencies = {
            "testsupport", "shared :: postgres",
            // Translate scope denial without provider detail.
            "identity :: authorization", "identity :: projects", "shared :: web",
            "typedschema :: records"
        ,
            "media :: assets",
            "render :: API",
            "sandbox :: API",
            "storage :: contract",
            "storage :: domain",
            "typedschema :: jooq-tables"
        }
)
package com.example.platform.ingest;
