plugins { id("java-library") }

dependencies {
    implementation(project(":audit-contract-module"))
    implementation(project(":ai-module"))
    implementation(project(":policy-governance-module"))
    testImplementation(testFixtures(project(":shared-kernel")))
    api(project(":shared-kernel"))
    api(project(":identity-access-module"))
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-web")
    api("org.springframework.boot:spring-boot-starter-actuator")
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("io.micrometer:micrometer-registry-prometheus")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
