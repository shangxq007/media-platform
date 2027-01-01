plugins {
    id("java-library")
    id("java-test-fixtures")
}

dependencies {
    // Production only uses the Modulith package annotations supplied by the root build.
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Database and launcher dependencies stay on the test fixture classpath.
    testFixturesImplementation("org.springframework.boot:spring-boot-starter-test")
    testFixturesImplementation("org.postgresql:postgresql")
    testFixturesImplementation("org.flywaydb:flyway-core")
    testFixturesImplementation("com.zaxxer:HikariCP")
    testFixturesImplementation("org.junit.platform:junit-platform-launcher")
    testFixturesImplementation("org.jooq:jooq")
    testImplementation("org.jooq:jooq")
    testImplementation("com.zaxxer:HikariCP")
}
