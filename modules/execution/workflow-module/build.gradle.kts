plugins { id("java-library") }

dependencies {
    api(project(":artifact-module")) // immutable shot, camera and scene pins
    compileOnly("io.swagger.core.v3:swagger-annotations:3.0.0")
    implementation(project(":timeline-module")) // published exact value codec
    testImplementation(project(":media-module"))
    implementation(project(":operation-module")) // canonical typed invocation contract
    implementation(project(":identity-access-module")) // published authorization contract
    api(project(":shared-kernel"))
    api(project(":policy-governance-module"))
    api(project(":render-module")) // published Render lifecycle ports only
    // Plan requirements and registry reads use capability contracts only.
    implementation(project(":media-capability-contracts"))
    // Neutral runtime identity/operation references live in shared-kernel.
    implementation(project(":observability-module")) // TraceKeys rehomed to observability (K2)
    implementation(project(":outbox-event-module"))
    // UWDV1-V2-PIC: activated conditional path (USER_WORKFLOW_DEFINITION_V1_CONTRACT_V2
    // conditional-path-allowlist.tsv): W2 graph validation reuses the deterministic
    // platform-algorithms/graph kernel (G-008/G-009/G-010).
    api(project(":platform-algorithms:graph"))
    // P2-5b-1: bound-graph stable references for the per-graph media task workflow
    // (published execution::binding NamedInterface only; no planning dependency in workflows).
    implementation(project(":media-execution-plan-module"))
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("io.temporal:temporal-sdk:1.33.0")
    compileOnly("io.temporal:temporal-spring-boot-autoconfigure:1.33.0")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Frozen conditional path (TEPHV1 CONTRACT_V1, conditional trigger proven:
    // RED-1 compile failure demonstrated missing temporal-testing; authentic
    // TestWorkflowEnvironment tests required for retry/timeout/cancellation/
    // heartbeat semantics). Test-only, version aligned with temporal-sdk 1.33.0.
    testImplementation("io.temporal:temporal-testing:1.33.0")
    // UWDV1-V2-PIC: test infrastructure required by database-test-contract.txt
    // (PostgresTestContainerSupport lives in shared-kernel testFixtures; the
    // frozen JDBC integration test extends it). Documented in implementation-summary.txt.
    testImplementation(testFixtures(project(":shared-kernel")))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Architecture tests read production sources, including adapters outside this module.
// Register them as file inputs without introducing an application classpath dependency.
tasks.named<Test>("test") {
    val sources = listOf("workflow", "render", "provider-plugin-runtime", "media-execution-plan").map {
        rootProject.project(":$it-module").file("src/main/java").also { dir ->
            check(dir.isDirectory && dir.walkTopDown().any { it.isFile && it.extension == "java" }) {
                "Missing production Java sources for $it-module"
            }
        }
    }
    inputs.files(sources, rootProject.file("modules/assets/artifact-module/src/main/java"),
        rootProject.file("foundation/shared-kernel/src/main/java"), rootProject.file("applications/platform-app/src/main/java/com/example/platform/runtime"),
        rootProject.file("providers/provider-plugin-runtime-module/build.gradle.kts"),
        rootProject.file("foundation/contracts/media-capability-contracts/src/main/java"),
        rootProject.file("foundation/contracts/media-capability-contracts/build.gradle.kts"), rootProject.file("settings.gradle.kts"))
        .withPropertyName("temporalArchitectureSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
