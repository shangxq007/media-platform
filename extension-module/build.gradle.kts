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
    // Direct Jackson 2.x usage (HttpSandboxWorkerAdapter); previously obtained
    // transitively via shared-kernel's removed databind export — K2-03
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("org.apache.commons:commons-exec:1.6.0")
    implementation("org.pf4j:pf4j:3.15.0")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(project(":timeline-module")) // GCR-1: plugin tests exercise Timeline contract types
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
