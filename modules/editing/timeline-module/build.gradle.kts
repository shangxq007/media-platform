plugins {
    `java-library`
}

group = "com.example.platform"
version = "0.2.0-SNAPSHOT"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}

dependencies {
    compileOnly("io.swagger.core.v3:swagger-annotations:3.0.0")
    implementation(project(":outbox-event-module"))
    implementation("org.springframework:spring-web")
    implementation(project(":identity-access-module")) // published authorization contract
    implementation(project(":shared-kernel"))
    implementation(project(":media-module"))
    implementation(project(":audio-module"))
    implementation(project(":font-text-module"))
    // GCR-2: ContentDigest moved to shared-kernel (shared.digest); timeline no longer
    // depends on storage-module (TIMELINE_TO_STORAGE_DEPENDENCY_FOR_CONTENT_DIGEST_ONLY = 0).
    // timeline -> artifact-module: allowed direction (Artifact is upstream of Timeline);
    // closes Roadmap #14 pin existence/tenant/digest validation.
    implementation(project(":artifact-module"))
    // Jackson: canonical serialization visibility (records with @JsonCreator/
    // @JsonValue/@JsonSerialize) + TimelineDocumentJsonSerializer (databind).
    implementation("com.fasterxml.jackson.core:jackson-annotations")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")

    // GCR-1 CORRECTION V1 (app/application services + adapter/persistence layer):
    // timeline-owned application services use Spring annotations (@Service/@Transactional);
    // adapter layer implements Timeline-owned persistence (jOOQ + generated typed-schema
    // tables). Adapter-layer dependency on typed-schema-module explicitly documented per
    // directive §9; domain packages remain free of Spring/jOOQ infrastructure.
    implementation("org.springframework.boot:spring-boot-starter-jooq")
    implementation(project(":typed-schema-module"))
    implementation("org.slf4j:slf4j-api")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.mockito:mockito-core")
    testImplementation(testFixtures(project(":shared-kernel"))) // FixturePath
    testImplementation("org.assertj:assertj-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
}

// Publish the shared editorial contract under its canonical classpath name.
tasks.processResources { from(rootProject.file("contracts/editor")) { include("editorial-vocabularies/**") } }
