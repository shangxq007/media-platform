import java.nio.file.Files
import java.security.MessageDigest
import java.security.DigestOutputStream
import java.io.OutputStream
import java.util.HexFormat

plugins {
    id("java-library")
}

apply(from = rootProject.file("gradle/provider-implementation.gradle.kts"))

group = "com.example.platform"
version = "1.4.0"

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
    implementation(project(":media-capability-contracts"))
    implementation(project(":provider-plugin-runtime-module"))
    implementation(project(":media-execution-plan-module"))
    implementation(project(":worker-fabric-module"))
    implementation(project(":sandbox-isolation-module"))
    implementation(project(":extension-module"))
    // #20 timed-text rasterization lowering reads the typed TimedTextMaterializationRequirement
    // and its authored StyledText/TextFrame values (no cycle: font-text -> shared-kernel only).
    compileOnly(project(":font-text-module"))
    compileOnly("org.pf4j:pf4j:3.15.0")
    annotationProcessor("org.pf4j:pf4j:3.15.0")

    testImplementation(project(":artifact-module"))
    testImplementation(project(":storage-module"))
    testImplementation(project(":render-module"))
    // #20 raster lowering tests construct the typed TimedTextMaterializationRequirement values.
    testImplementation(project(":font-text-module"))
    // Canonical Audio Mix authority is needed by the TimelineDocument fixture of the
    // typed-chain integration test (render/timeline expose it only as an implementation dep).
    testImplementation(project(":audio-module"))
    testImplementation(project(":shared-kernel"))
    testImplementation("io.micrometer:micrometer-core")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testImplementation("org.assertj:assertj-core:3.26.3")
    testImplementation("org.mockito:mockito-core:5.14.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    archiveBaseName.set("ffmpeg-provider-plugin")
    manifest {
        attributes(
            "Plugin-Id" to "media.transcode.ffmpeg",
            "Plugin-Version" to project.version,
            "Plugin-Class" to "com.example.platform.ffmpeg.FfmpegProviderPlugin",
            "Plugin-Provider" to "media-platform",
        )
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Provision separately from the Java classpath. The plugin checks the same manifest on load.
val runtimeRoot = providers.environmentVariable("MEDIA_PLATFORM_FFMPEG_V2_ROOT")
    .orElse("/opt/media-platform/ffmpeg-v2")
val runtimeManifest = layout.projectDirectory.file("src/main/resources/ffmpeg-runtime-v2.sha256")
val stageFfmpegLinuxRuntime by tasks.registering(Sync::class) {
    group = "distribution"
    inputs.file(runtimeManifest)
    inputs.dir(runtimeRoot)
    from(runtimeRoot)
    into(layout.buildDirectory.dir("ffmpeg-runtime/v2"))
    includeEmptyDirs = false
    eachFile {
        permissions {
            unix(if (name in setOf("ffmpeg", "ffprobe", "ld-linux-x86-64.so.2", "ffmpeg.bin", "ffprobe.bin"))
                "rwxr-xr-x" else "rw-r--r--")
        }
    }
    doFirst {
        val root = file(runtimeRoot.get())
        val entries = runtimeManifest.asFile.readLines().associate { it.substring(66) to it.take(64) }
        require(root.toPath().toRealPath() == root.toPath() && !root.walkTopDown().any {
            Files.isSymbolicLink(it.toPath()) ||
                (it != root && it != root.resolve("lib") && it.relativeTo(root).invariantSeparatorsPath !in entries)
        }) { "Unexpected FFmpeg runtime path" }
        entries.forEach { (name, expected) ->
            val source = root.resolve(name)
            require(source.isFile)
            val digest = MessageDigest.getInstance("SHA-256")
            source.inputStream().use { it.copyTo(DigestOutputStream(OutputStream.nullOutputStream(), digest)) }
            require(HexFormat.of().formatHex(digest.digest()) == expected) { "Invalid FFmpeg runtime file $name" }
        }
    }
}

tasks.test {
    dependsOn(stageFfmpegLinuxRuntime)
    inputs.files(stageFfmpegLinuxRuntime)
    systemProperty("media.platform.ffmpeg.binary-dir",
        layout.buildDirectory.dir("ffmpeg-runtime/v2").get().asFile.absolutePath)
    systemProperty("media.platform.ffmpeg.real-subtitle-e2e", "true")
}
