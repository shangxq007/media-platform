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
    compileOnly(project(":extension-module"))

    testImplementation(project(":render-module"))
    testImplementation(project(":extension-module"))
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

// The governed Linux CPU worker loads the sampler read-only from its provider JAR.
// Other targets retain the portable reference implementation.
if (System.getProperty("os.name") == "Linux") {
    val architecture = System.getProperty("os.arch")
    val kernel = layout.buildDirectory.file("native/bmf/${architecture}/picture-sampling.so")
    val source = layout.projectDirectory.file("src/main/c/picture_sampling.c")
    val compileSampler by tasks.registering(Exec::class) {
        inputs.file(source)
        outputs.file(kernel)
        doFirst { kernel.get().asFile.parentFile.mkdirs() }
        commandLine("cc", "-std=c11", "-O3", "-ffp-contract=off", "-fPIC", "-shared",
            source.asFile, "-lm", "-o", kernel.get().asFile)
    }
    tasks.named("indexProviderClasses") {
        dependsOn(compileSampler)
        inputs.file(kernel)
        doLast {
            val index = layout.buildDirectory.file("generated/provider-index/META-INF/provider-content/bmf-provider-module").get().asFile
            index.appendText("bmf/${architecture}/picture-sampling.so\n")
        }
    }
    tasks.processResources {
        dependsOn(compileSampler)
        from(layout.buildDirectory.dir("native"))
    }
}
