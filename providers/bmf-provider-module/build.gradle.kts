import java.security.MessageDigest
import java.util.HexFormat

plugins {
    id("java-library")
}

apply(from = rootProject.file("gradle/provider-implementation.gradle.kts"))

group = "com.example.platform"
version = "1.2.0"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}

dependencies {
    implementation(project(":sandbox-isolation-module"))
    implementation(project(":media-execution-plan-module"))
    implementation(project(":worker-fabric-module"))
    compileOnly(project(":media-capability-contracts"))

    testImplementation(project(":render-module"))
    testImplementation(project(":media-capability-contracts"))
    testImplementation(project(":artifact-module"))
    testImplementation(project(":shared-kernel"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testImplementation("org.assertj:assertj-core:3.26.3")
    testImplementation("org.mockito:mockito-core:5.14.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// Include Python and (on Linux) the native sampler in the same content-addressed provider profile.
val operatorResources = layout.buildDirectory.dir("generated/bmf-operators")
val packageOperators by tasks.registering(Sync::class) {
    from("src/main/python") { include("gbmf_v1/*.py") }
    into(operatorResources.map { it.dir("bmf/operators-v1") })
    doLast {
        val root = destinationDir
        val entries = root.walkTopDown().filter { it.isFile && it.name != "manifest.sha256" }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
            .map { file ->
                val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                HexFormat.of().formatHex(hash) + "  " + file.relativeTo(root).invariantSeparatorsPath
            }.toList()
        root.resolve("manifest.sha256").writeText(entries.joinToString("\n", postfix = "\n"))
    }
}

if (System.getProperty("os.name") == "Linux") {
    // Decode High 4:4:4 regression outputs with the existing independent verification distribution.
    val scoringRuntime = project(":ffmpeg-provider-module").layout.buildDirectory
        .dir("ffmpeg-runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl")
    tasks.test {
        dependsOn(":ffmpeg-provider-module:stageFfmpegLinuxRuntime")
        systemProperty("bmf.test.scoringRuntime", scoringRuntime.get().asFile.absolutePath)
    }
    val kernel = layout.buildDirectory.file("native/bmf/picture-sampling.so")
    val source = layout.projectDirectory.file("src/main/c/picture_sampling.c")
    val compileSampler by tasks.registering(Exec::class) {
        inputs.file(source)
        outputs.file(kernel)
        doFirst { kernel.get().asFile.parentFile.mkdirs() }
        commandLine("cc", "-std=c11", "-O3", "-ffp-contract=off", "-fPIC", "-shared",
            source.asFile, "-lm", "-o", kernel.get().asFile)
    }
    packageOperators {
        dependsOn(compileSampler)
        from(kernel)
    }
}

tasks.named("indexProviderClasses") {
    dependsOn(packageOperators)
    inputs.dir(operatorResources)
    doLast {
        val root = operatorResources.get().asFile
        val index = layout.buildDirectory.file("generated/provider-index/META-INF/provider-content/bmf-provider-module").get().asFile
        val names = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.sorted()
        index.appendText(names.joinToString("\n", postfix = "\n"))
    }
}
tasks.processResources { from(operatorResources) }
