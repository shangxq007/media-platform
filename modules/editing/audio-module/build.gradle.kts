plugins {
    id("java-library")
    id("org.springframework.boot") apply false
    id("io.spring.dependency-management") apply false
}

group = "com.example.platform"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// AudioMix owns the domain and its wire encoding. It has no project dependencies.
dependencies {
    // CHECKPOINT_A Round 4 (R4-A4): AudioMixCanonicalSemantics owns the
    // AudioMix canonical representation (deterministic JSON). jackson-databind
    // is a serialization library (not Spring/infra); the AudioMix wire shape is
    // Jackson-compatible and decode must accept the existing authored shape.
    implementation("com.fasterxml.jackson.core:jackson-databind")
    testImplementation(platform("org.junit:junit-bom:6.0.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
