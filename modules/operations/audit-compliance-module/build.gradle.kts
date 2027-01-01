plugins { id("java-library") }

dependencies {
    implementation(project(":usage-contract-module")) // ProviderRef in the render binding event
    implementation(project(":audit-contract-module")) // owner-published audit ports
    implementation(project(":timeline-module"))
    implementation(project(":outbox-event-module"))
    implementation(project(":artifact-module"))
    implementation(project(":render-module")) // defining-domain lifecycle contract
    api(project(":shared-kernel"))
    implementation(project(":typed-schema-module"))
    implementation(project(":observability-module")) // TraceKeys rehomed to observability (K2)
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-web")
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.boot:spring-boot-starter-jooq")
    // Direct Jackson 2.x usage (AuditService, AuditQueryService,
    // WebhookSecurityAlertAdapter); previously obtained transitively via
    // shared-kernel's removed exports — K2-03
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
