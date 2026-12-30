plugins {
    id("java-library")
    id("jacoco")
}

group = "com.example.platform"
version = "0.2.0-SNAPSHOT"

repositories {
    mavenCentral()
}

// Java toolchain must match project standard (Java 25 via foojay convention)
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

// Retain parameter names for Spring MVC binding compatibility
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}

dependencies {
    implementation(project(":storage-module"))
    // GCR-2: ContentDigest moved to shared-kernel (shared.digest) — direct dependency required
    // (storage-module exposes shared-kernel as implementation, not api).
    implementation(project(":shared-kernel"))

    // Apache OpenDAL — fixed version, no SNAPSHOT, no dynamic versions
    // Uses 'implementation' (not 'api') to prevent transitive leakage to consumers
    implementation("org.apache.opendal:opendal-java:0.46.4")
    // Platform-specific native library for Linux x86_64
    implementation("org.apache.opendal:opendal-java:0.46.4:linux-x86_64")

    // Logging (SLFJ4 — provided by render-module transitively)
    compileOnly("org.slf4j:slf4j-api")

    // Test dependencies
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testImplementation("org.assertj:assertj-core:3.26.3")
    testImplementation("org.slf4j:slf4j-simple")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-Xmx2g", "-XX:+HeapDumpOnOutOfMemoryError", "--enable-native-access=ALL-UNNAMED")
    // Disable metadata discovery. Only the loopback fixture supplies test credentials.
    systemProperty("aws.ec2.metadata.disabled", "true")
    systemProperty("http.nonProxyHosts", "localhost|127.0.0.1")
    systemProperty("http.proxyHost", "")
    systemProperty("https.proxyHost", "")
    environment("AWS_EC2_METADATA_DISABLED", "true")
    environment("NO_PROXY", "localhost,127.0.0.1")
}

tasks.withType<JacocoReport> {
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
    }
}
