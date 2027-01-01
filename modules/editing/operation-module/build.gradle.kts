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
    implementation(project(":artifact-module"))
    implementation(project(":identity-access-module"))
    implementation(project(":media-module"))
    implementation(project(":observability-module"))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation(project(":timeline-module"))
    implementation(project(":shared-kernel"))
    implementation(project(":audio-module"))
    implementation(project(":font-text-module"))

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
}

// Publish the shared editorial contract under its canonical classpath name.
tasks.processResources { from(rootProject.file("contracts/editor")) { include("editorial-templates/**") } }
