plugins {
    id("java-library")
}

// Generated jOOQ tables, their handwritten bindings and the Modulith package markers.
// Source analysis belongs to the guard tests and is not a runtime dependency.

// Q1-MA1: the Modulith named-interface marker (@NamedInterface("jooq-tables") on the
// generated tables package) must NOT live inside the jOOQ generation target
// (src/main/java) — GenerationTool deletes non-generated files there ("Removing
// excess files"). It is therefore declared from a separate, generator-immune source
// root that compiles into the same package (JOOQ_REGENERATION_MUST_PRESERVE_TYPED_SCHEMA_NAMED_INTERFACE_AUTHORITY_V1).
sourceSets {
    main {
        java {
            srcDir("src/main/modulith/java")
        }
    }
}

dependencies {
    // jOOQ core — the sole runtime dependency
    api("org.jooq:jooq:${property("jooq.codegen.version")}")

    testImplementation("com.github.javaparser:javaparser-core:3.25.10")
    testImplementation("org.junit.jupiter:junit-jupiter:6.0.3")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.3")
}

java {
    withJavadocJar()
    withSourcesJar()
}

tasks.withType<Test> {
    systemProperty("project.root.dir", rootProject.projectDir.absolutePath)
}
