plugins { id("java-library") }

dependencies {
    api(project(":media-capability-contracts"))
    implementation(project(":audit-contract-module")) // owner-published audit ports
    api(project(":usage-contract-module")) // owner-published observation/ingestion contracts
    // `api`: the published CapabilityContractDescriptor references the shared
    // provider-neutral capability parameter contract in its public signature.
    api(project(":shared-kernel"))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.springframework.boot:spring-boot-starter-web")
    // ExtensionAuditJson registers the Java time module directly.
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(project(":timeline-module")) // GCR-1: plugin tests exercise Timeline contract types
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
