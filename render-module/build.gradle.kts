plugins {
    id("java-library")
    id("java-test-fixtures")
}

dependencies {
    api(project(":render-plan-contracts"))
    implementation(project(":usage-contract-module")) // owner-published observation/ingestion contracts
    implementation(project(":identity-access-module")) // published authorization contract
    implementation(project(":observability-module")) // shared diagnostic vocabulary (TraceKeys) for Operation apply
    implementation(project(":sandbox-isolation-module"))
    implementation(project(":typed-schema-module"))
    implementation(project(":entitlement-module")) // EP28: consume the owner's published admission/quota contracts
    implementation(project(":media-module")) // MCMV2-C: Media Canonical Model (frozen direction: Render -> Media)
    implementation(project(":audio-module")) // AUDIO_V2: canonical Audio Mix authority (frozen direction: Render -> Audio)
    implementation(project(":font-text-module")) // ROADMAP_19: canonical Font/Text value semantics (frozen direction: Render -> FontText)
    // V1 font metadata adapter. Apache FontBox is a pure-Java font parser (no native code).
    // Version is pinned inline: the Spring Boot / Spring AI / Testcontainers BOMs do not
    // manage org.apache.pdfbox:* (verified in the Phase 2 governance probe).
    implementation("org.apache.pdfbox:fontbox:3.0.8")
    // fontbox transitively brings pdfbox-io and commons-logging from its POM.

    // Phase 3: LWJGL FreeType for variable-font axes and color-font capabilities.
    // Shaping (lwjgl-harfbuzz) is intentionally out of scope.
    implementation("org.lwjgl:lwjgl:3.3.6")
    implementation("org.lwjgl:lwjgl-freetype:3.3.6")
    runtimeOnly("org.lwjgl:lwjgl:3.3.6:natives-linux")
    runtimeOnly("org.lwjgl:lwjgl-freetype:3.3.6:natives-linux")
    implementation(project(":color-image-module")) // ROADMAP20: typed color/image value semantics (frozen direction: Render -> ColorImage)
    implementation(project(":platform-algorithms:graph")) // ROADMAP20: graph kernel mechanics for RenderGraph (C30)
    api(project(":timeline-module")) // GCR-1: canonical Timeline semantics (frozen direction: Render -> Timeline)
    implementation(project(":operation-module")) // GCR-1: canonical Operation semantics (frozen direction: Render -> Operation)
    api(project(":shared-kernel"))
    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(project(":media-execution-plan-module")) // R21 C6-C guarded-entry boundary tests (test-only; no production cycle)
    implementation(project(":ai-module"))
    api(project(":storage-module"))
    api(project(":artifact-module")) // GCR-2: canonical Artifact authority (frozen direction: Render -> Artifact; no cycle: artifact-module no longer depends on render)
    api(project(":media-capability-contracts"))
    api(project(":outbox-event-module"))
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-web")
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.boot:spring-boot-starter-jooq")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("com.fasterxml.jackson.core:jackson-databind")
    api("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    compileOnly("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.1")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Isolate native loading in the font adapter suite. The ordinary render JVM keeps its defaults.
val fontPipelineTests = "com/example/platform/fontpipeline/**"
val fontPipelineTest by tasks.registering(Test::class) {
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include(fontPipelineTests)
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    maxParallelForks = 1
}

tasks.test {
    useJUnitPlatform()
    exclude(fontPipelineTests)
    dependsOn(fontPipelineTest)
}

tasks.named<JacocoReport>("jacocoTestReport") {
    executionData(fontPipelineTest.get())
}

tasks.register("verifyC20RenderPlanBoundaryGuard") {
    group = "verification"
    description = "ROADMAP20-C20: logical RenderPlan/RenderGraph package is provider-neutral, kernel-delegation-bound, and free of forbidden physical/legacy tokens (C18/C30)"
    doLast {
        val pkgDir = file("src/main/java/com/example/platform/render/domain/renderplan")
        require(pkgDir.exists() && pkgDir.isDirectory) {
            "FAIL: renderplan package dir missing: ${pkgDir.path}"
        }
        val contractDir = project(":render-plan-contracts").file("src/main/java/com/example/platform/render/domain/renderplan")
        val renderFiles = fileTree(pkgDir) { include("**/*.java") }.files
        val contractFiles = fileTree(contractDir) { include("**/*.java") }.files
        require(renderFiles.isNotEmpty()) { "FAIL: empty renderplan package in :render-module" }
        require(contractFiles.isNotEmpty()) { "FAIL: empty renderplan package in :render-plan-contracts" }
        val javaFiles = renderFiles + contractFiles

        // Forbidden tokens (C18 provider neutrality + C30 kernel delegation): none of
        // these may appear outside of comment lines. Comment lines (starting with //
        // or *) are excluded so that javadoc/class-header mentions do not trip the gate.
        // NOTE (ROADMAP20 FINAL): generic collection tokens such as Map<String /
        // HashMap / LinkedHashMap were REMOVED from this list — derived local
        // computation inside the verified-snapshot view layer is legitimate
        // implementation detail, NOT semantic authority. Authority surfaces are
        // checked structurally below (STRUCTURAL_GUARDS_CHECK_AUTHORITY_SURFACES_NOT_GENERIC_LANGUAGE_TOKENS_V1).
        val forbidden = listOf(
            "vulkan", "Vulkan", "webgpu", "WebGPU", "cuda", "CUDA",
            "opencue", "OpenCue", "org.springframework", "org.jooq",
            "com.example.platform.workflow", "com.example.platform.execution",
            "com.example.platform.typedschema",
            "UUID.randomUUID", "topologicalSort", "Kahn"
        )
        val violations = mutableListOf<String>()
        for (javaFile in javaFiles) {
            val lines = javaFile.readLines()
            for ((index, line) in lines.withIndex()) {
                val trimmed = line.trimStart()
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                    continue
                }
                if (javaFile.name == "package-info.java" &&
                        trimmed == "@org.springframework.modulith.NamedInterface(\"renderplan\")") continue
                for (token in forbidden) {
                    if (line.contains(token)) {
                        violations.add("${javaFile.name}:${index + 1}: forbidden token '$token'")
                    }
                }
            }
        }
        require(violations.isEmpty()) {
            "FAIL: forbidden tokens present in renderplan package:\n" + violations.joinToString("\n")
        }

        // REQUIRED: at least one reference to the graph kernel (C30 delegation)
        val kernelRef = javaFiles.any { it.readText().contains("com.example.platform.graph") }
        require(kernelRef) {
            "FAIL: no reference to com.example.platform.graph (graph kernel delegation) in renderplan package"
        }

        // R2 B1: verified revision projection boundary must be the primary
        // planning input; the old arbitrarily-assembled hydrated record must not
        // be resurrected as a planning input type.
        val verifiedTypePresent = javaFiles.any { it.name == "VerifiedTimelineRevision.java" }
        require(verifiedTypePresent) {
            "FAIL: VerifiedTimelineRevision.java missing (R2 B1 verified projection boundary)"
        }
        val factoryPresent = javaFiles.any { it.name == "VerifiedTimelineRevisionFactory.java" }
        require(factoryPresent) {
            "FAIL: VerifiedTimelineRevisionFactory.java missing (R2 B1 verified hydration boundary)"
        }
        val hydratedGone = javaFiles.none { it.name == "HydratedTimelineRevision.java" }
        require(hydratedGone) {
            "FAIL: HydratedTimelineRevision.java must be removed (R2 B1: arbitrary assembly is not a verified boundary)"
        }
        val planningInputUsesVerified = javaFiles.any {
            it.name == "RenderPlanningInput.java"
                    && it.readText().contains("VerifiedTimelineRevision")
        }
        require(planningInputUsesVerified) {
            "FAIL: RenderPlanningInput must consume VerifiedTimelineRevision (R2 B1)"
        }

        // R2 B2: TimedText materialization must carry complete StyledText
        // semantics (content + semantic runs + style runs + paragraph style).
        val timedTextHasStyledText = javaFiles.any {
            it.name == "TimedTextMaterializationRequirement.java"
                    && it.readText().contains("StyledText styledText")
        }
        require(timedTextHasStyledText) {
            "FAIL: TimedTextMaterializationRequirement must carry StyledText (R2 B2 complete text WHAT)"
        }

        // R2 B3: no Object.toString() reliance in the canonical codec's
        // fingerprint path — frame/run/fallback must be encoded explicitly.
        val codec = javaFiles.find { it.name == "RenderPlanCanonicalCodec.java" }
        require(codec != null && codec.readText().contains("textFrameCanonical")
                && codec.readText().contains("resolvedFontRunCanonical")
                && codec.readText().contains("styledTextCanonical")) {
            "FAIL: RenderPlanCanonicalCodec must explicitly encode TextFrame/ResolvedFontRun/StyledText (R2 B3 value-deterministic)"
        }

        // R3-G1: primary planning input consumes ONE verified authored snapshot;
        // arbitrary EffectInstance/EffectDefinition fragments cannot enter the
        // planning API independently of the verified boundary.
        val planningInputSource = javaFiles.find { it.name == "RenderPlanningInput.java" }?.readText()
        require(planningInputSource != null && planningInputSource.contains("VerifiedRenderSemanticSnapshot authoredSnapshot")
                && !planningInputSource.contains("List<EffectInstance>")) {
            "FAIL: RenderPlanningInput must consume VerifiedRenderSemanticSnapshot and expose no List<EffectInstance> fragment (R3-G1)"
        }
        val authoredSnapshotPresent = javaFiles.any { it.name == "VerifiedRenderSemanticSnapshot.java" }
        require(authoredSnapshotPresent) {
            "FAIL: VerifiedRenderSemanticSnapshot.java missing (R3-G1 complete authored semantics boundary)"
        }
        val effectSnapshotFactoryPresent = javaFiles.any { it.name == "VerifiedEffectSemanticSnapshotFactory.java" }
        require(effectSnapshotFactoryPresent) {
            "FAIL: VerifiedEffectSemanticSnapshotFactory.java missing (R3-G1 effect state verification)"
        }

        // R3-G2: no generic unknown canonical fallback token in fingerprint paths.
        require(codec != null && !codec.readText().contains("UNKNOWN_VARIANT")) {
            "FAIL: RenderPlanCanonicalCodec must not contain UNKNOWN_VARIANT generic fallback (R3-G2/M1 fail-closed)"
        }

        // R3-G3: variable-length canonical sections must use explicit count framing.
        require(codec != null && codec.readText().contains("private void counted(StringBuilder")) {
            "FAIL: RenderPlanCanonicalCodec must use count-framed variable-length sections (R3-G2/B2 structural framing)"
        }

        // R4-M2: RenderPlan carries the authoritative Effect semantic reference
        // and the fingerprint includes it (structural assertions).
        val renderPlanSource = javaFiles.find { it.name == "RenderPlan.java" }?.readText()
        require(renderPlanSource != null && renderPlanSource.contains("EffectSemanticReference effectSemanticReference")) {
            "FAIL: RenderPlan must carry the authoritative Effect semantic reference (R4-A2/M2)"
        }
        require(codec != null && codec.readText().contains("effectSemanticReference.effectStateDigest()")) {
            "FAIL: RenderPlan fingerprint must include the authored Effect semantic digest (R4-A3/M2)"
        }
        val provenanceSource = javaFiles.find { it.name == "RenderPlanProvenance.java" }?.readText()
        require(provenanceSource != null && provenanceSource.contains("EffectSemanticReference effectSemanticReference")) {
            "FAIL: RenderPlanProvenance must expose the Effect semantic reference (R4-A4/M2)"
        }
        val bindingFactorySource = javaFiles.find { it.name == "VerifiedRenderSemanticSnapshotFactory.java" }?.readText()
        require(bindingFactorySource != null
                && !bindingFactorySource.contains("effectBinding")
                && !bindingFactorySource.contains("EffectSemanticBinding")
                && bindingFactorySource.contains("EffectSemanticSnapshotReference")) {
            "FAIL: authored snapshot factory must fail closed on cross-revision effect binding (R4-A1/M2) — caller binding parameters retired; verified boundary accepts (snapshot, exact pin) only"
        }
        // cross-revision + binding-tamper fail-closed now lives in the pin
        // verifier (BI2/RP3-C): id equality between snapshot and reference.
        val effectVerifiedFactorySource = javaFiles.find { it.name == "VerifiedEffectSemanticSnapshotFactory.java" }?.readText()
        require(effectVerifiedFactorySource != null && effectVerifiedFactorySource.contains("snapshot.id().equals(expectedReference.snapshotId())")) {
            "FAIL: verified factory must enforce exact snapshot id == pin snapshotId (BI2/RP3-C)"
        }

        // R4-B: no delimiter-based pair flattening in Effect canonical/identity
        // paths; the single shared pair encoder must be used.
        require(codec != null
                && !codec.readText().contains("p.key() + \":\" + p.value()")
                && !codec.readText().contains("parameter.key() + \"=\" + parameter.value()")
                && codec.readText().contains("EffectSemanticStateCanonicalSemantics.encodeParameterPair")) {
            "FAIL: Effect parameter pairs must use the single shared pair encoder (R4-B/M2)"
        }
        val materializerSource = javaFiles.find { it.name == "DefaultRenderMaterializer.java" }?.readText()
        require(materializerSource != null
                && !materializerSource.contains("parameter.key() + \"=\" + parameter.value()")
                && !materializerSource.contains("parameter.key() + \":\" + parameter.value()")) {
            "FAIL: node requirement identity must not use delimiter flattening (R4-B/M2; R6-C2 single encoder)"
        }

        // R4-M: ColorDescription canonicalizer has explicit fail-closed branch.
        require(codec != null && codec.readText().contains("Unsupported ColorDescription variant")) {
            "FAIL: ColorDescription canonicalizer must fail closed on unknown variant (R4-M1/M2)"
        }

        // R5-M2: no public caller-mintable binding path — the only issuance is
        // the Timeline/Effect domain authority (authority types live in the
        // timeline-module semantics/effect package; render consumes them).
        val timelineEffectDir = project(":timeline-module").file("src/main/java/com/example/platform/timeline/semantics/effect")
        val timelineEffectFiles = fileTree(timelineEffectDir) { include("*.java") }.files
        require(timelineEffectFiles.isNotEmpty()) { "FAIL: missing effect sources in :timeline-module" }
        // CLEAN-FORWARD (CF6/CF7/CF8): old canonical issuance authorities were
        // DELETED, not deprecated — no compatibility surface may exist.
        require(timelineEffectFiles.none { it.name == "EffectSemanticBinding.java" }) {
            "FAIL: EffectSemanticBinding must be DELETED (CF7 — no compatibility authority)"
        }
        require(timelineEffectFiles.none { it.name == "AuthoredEffectSemanticAuthority.java" }) {
            "FAIL: AuthoredEffectSemanticAuthority must be DELETED (CF6 — no compatibility issuance)"
        }
        require(timelineEffectFiles.none { it.name == "RevisionOwnedEffectProjection.java" }) {
            "FAIL: RevisionOwnedEffectProjection must be DELETED (CF8 — no compatibility projection authority)"
        }
        // CLEAN-FORWARD (CF1/CF2): TimelineRevision requires semanticContext +
        // Effect pin — no compatibility constructor without them.
        val revisionSource = project(":timeline-module").file("src/main/java/com/example/platform/timeline/version/TimelineRevision.java").readText()
        require(revisionSource.contains("semanticContext == null") && revisionSource.contains("REQUIRES_SEMANTIC_CONTEXT")) {
            "FAIL: TimelineRevision must require semanticContext by construction (CF1)"
        }
        require(revisionSource.contains("effectReference() == null") && revisionSource.contains("REQUIRES_EFFECT_SEMANTIC_SNAPSHOT_REFERENCE")) {
            "FAIL: TimelineRevision must require the Effect pin by construction (CF2)"
        }
        // CLEAN-FORWARD (F): no legacy timeline-only semantic version.
        val contextSource = project(":timeline-module").file("src/main/java/com/example/platform/timeline/version/TimelineRevisionSemanticContext.java").readText()
        require(!contextSource.contains("timeline-only-v1")) {
            "FAIL: legacy timeline-only semantic version must NOT exist (clean-forward)"
        }
        require(contextSource.contains("REVISION_SEMANTICS_V1")) {
            "FAIL: revision-semantics-v1 must be the single valid contract"
        }
        // R5-B/R6-A: selection belongs to the verified view; the materializer
        // must consume it and preserve the authored target through both conversions.
        fun javaCode(source: String) = source
            .replace(Regex("""(?s)/\*.*?\*/|//[^\n]*|"[^"\n]*"|\s+"""), "")
        val snapshotCode = javaCode(javaFiles.single { it.name == "VerifiedEffectSemanticSnapshot.java" }.readText())
        val planCode = javaCode(requireNotNull(materializerSource))
        val requirementCode = javaCode(javaFiles.single { it.name == "EffectMaterializationRequirement.java" }.readText())
        val pathId = javaCode("new RenderComponentPath(RenderComponentKind.EFFECT, " +
            "List.of(clip.clipId(), effect.effectInstanceId()))")
        val requirementId = javaCode("return new EffectMaterializationRequirement(" +
            "definition.category(), parameters, effect.effectInstanceId(), definition.definitionId(),")
        fun typedClipPath(view: String, plan: String, requirement: String): Boolean {
            val selector = javaCode("""
                for (EffectSemanticEntry entry : snapshot.entries()) {
                    if (entry.target() instanceof com.example.platform.timeline.semantics.effect.ClipEffectTarget target
                            && target.trackId().equals(clip.trackId())
                            && target.clipId().equals(clip.clipId())) {
                        result.add(toEffectInstance(entry, clip.timelineRange()));
                    }
                }
                return result;
            """)
            return view.substringAfter("effectsForClip(", "").contains(selector) &&
                view.contains("entry.target(),EffectInstance.EffectProvenance.untracked());") &&
                plan.contains(javaCode("for (EffectInstance effect : input.effectSemanticSnapshot().effectsForClip(clip)) {")) &&
                plan.contains(pathId) && requirement.contains(requirementId) &&
                plan.contains("EffectMaterializationRequirement.ofComplete(effect,definition,") &&
                requirement.contains(javaCode("if (effect.target() == null) { throw new IllegalArgumentException(")) &&
                requirement.contains("definition.temporalBehavior(),effect.target());") &&
                listOf(view, plan).none { it.contains("applicationRange().overlaps(") }
        }
        require(typedClipPath(snapshotCode, planCode, requirementCode)) {
            "FAIL: select by exact typed track and clip, preserve target through ofComplete, forbid overlap (R5-B/R6-A6)"
        }
        for (token in listOf("ClipEffectTarget", "target.trackId()", "target.clipId()", "entry.target(),")) {
            require(!typedClipPath(snapshotCode.replace(token, "missing"), planCode, requirementCode))
        }
        for (token in listOf("effectsForClip(clip)", "ofComplete(", "effect.effectInstanceId()")) {
            require(!typedClipPath(snapshotCode, planCode.replace(token, "missing"), requirementCode))
        }
        for (token in listOf("effect.target()==null", "effect.target());")) {
            require(!typedClipPath(snapshotCode, planCode, requirementCode.replace(token, "missing")))
        }
        // Mutate one ID at a time, leaving unrelated uses of the correct ID intact.
        val wrongPath = planCode.replaceFirst(pathId, pathId.replace("effect.effectInstanceId()", "clip.clipId()"))
        val wrongRequirement = requirementCode.replaceFirst(requirementId,
            requirementId.replace("effect.effectInstanceId()", "definition.definitionId()"))
        require(wrongPath != planCode && !typedClipPath(snapshotCode, wrongPath, requirementCode))
        require(wrongRequirement != requirementCode && !typedClipPath(snapshotCode, planCode, wrongRequirement))
        val overlap = "effect.applicationRange().overlaps(range)"
        require(!typedClipPath(snapshotCode + overlap, planCode, requirementCode))
        require(!typedClipPath(snapshotCode, planCode + overlap, requirementCode))
        require(codec != null && codec.readText().contains("effect.effectInstanceId()")
                && codec.readText().contains("effect.effectDefinitionVersion()")
                && codec.readText().contains("effect.applicationRange()")
                && codec.readText().contains("effect.temporalBehavior()")) {
            "FAIL: RenderPlan canonical encoding must include complete Effect WHAT fields (R5-B)"
        }
        // R5-F: unordered collections deep-sorted in the domain authority.
        val effectSemanticsSource = timelineEffectFiles.find { it.name == "EffectSemanticStateCanonicalSemantics.java" }
        require(effectSemanticsSource != null
                && effectSemanticsSource.readText().contains(".sorted(java.util.Comparator.comparing(Enum::name))")
                && effectSemanticsSource.readText().contains(".stream().sorted()")) {
            "FAIL: unordered Effect collections must be deep-sorted (R5-F)"
        }

        // ── R6 structural guard ─────────────────────────────────────────────
        // 1. EffectTarget + ClipEffectTarget exist in the Effect domain.
        require(timelineEffectFiles.any { it.name == "EffectTarget.java" }
                && timelineEffectFiles.any { it.name == "ClipEffectTarget.java" }) {
            "FAIL: typed EffectTarget root + ClipEffectTarget variant required (R6-A)"
        }
        // 2. CLEAN-FORWARD (CF8): RevisionOwnedEffectProjection deleted — the
        //    new authority derives target context from the canonical document.
        require(timelineEffectFiles.none { it.name == "RevisionOwnedEffectProjection.java" }) {
            "FAIL: RevisionOwnedEffectProjection must be DELETED (CF8)"
        }
        // 3. authority verifies target clips against the canonical document
        //    (no overlap-only heuristic, no trackId-string heuristics).
        val r6AuthoritySource = timelineEffectFiles.find { it.name == "EffectSemanticSnapshotAuthority.java" }?.readText()
        require(r6AuthoritySource != null && r6AuthoritySource.contains("resolveTargetContext")
                && r6AuthoritySource.contains("does not exist in the canonical document")
                && !r6AuthoritySource.contains("\\\"audio\\\".equals")) {
            "FAIL: authority must resolve targets from the canonical document (no trackId heuristics, R6-A/B5)"
        }
        // 4. authority is an INSTANCE (registry + store injected) — no public
        //    static mint with caller-supplied id/registry.
        require(r6AuthoritySource != null && r6AuthoritySource.contains("EffectDefinitionVersionRegistry registry")
                && r6AuthoritySource.contains("EffectSemanticSnapshotStore store")
                && !r6AuthoritySource.contains("public static EffectSemanticSnapshot mint")) {
            "FAIL: production mint authority must be instance-based with injected durable registry/store (B3/B4)"
        }
        // 5. EffectInstance carries typed target.
        val r6EffectInstanceSource = timelineEffectFiles.find { it.name == "EffectInstance.java" }?.readText()
        require(r6EffectInstanceSource != null && r6EffectInstanceSource.contains("EffectTarget target")) {
            "FAIL: EffectInstance must carry typed EffectTarget (R6-A)"
        }
        // 6. target participates in domain canonical semantics.
        require(effectSemanticsSource != null && effectSemanticsSource.readText().contains("targetTrack")) {
            "FAIL: Effect target must participate in domain canonical digest (R6-F)"
        }
        // 7. Typed selection and overlap denial are checked together above.
        // 8. EffectMaterializationRequirement contains target; no broken factories.
        val r6EffectReqSource = javaFiles.find { it.name == "EffectMaterializationRequirement.java" }?.readText()
        require(r6EffectReqSource != null && r6EffectReqSource.contains("EffectTarget target")
                && !r6EffectReqSource.contains("static EffectMaterializationRequirement of(")
                && !r6EffectReqSource.contains("ofSorted(")) {
            "FAIL: EffectMaterializationRequirement requires target; of()/ofSorted() must be gone (R6-D)"
        }
        // 9. requiredCapabilities consumed by capability lowering (union rule).
        val r6VocabSource = javaFiles.find { it.name == "RenderCapabilityVocabulary.java" }?.readText()
        require(r6VocabSource != null && r6VocabSource.contains("forRequiredCapability")
                && r6VocabSource.contains("definitionRequiredCapabilities")) {
            "FAIL: definition requiredCapabilities must be lowered via platform authority (R6-B)"
        }
        val r6MaterializerSource2 = javaFiles.find { it.name == "DefaultRenderMaterializer.java" }?.readText()
        require(r6MaterializerSource2 != null && r6MaterializerSource2.contains("definition.requiredCapabilities()")) {
            "FAIL: materializer must consume EffectDefinition.requiredCapabilities (R6-B)"
        }
        // 10. node identity uses the complete effect logical requirement canonical
        // (single encoder shared with final plan serialization).
        require(codec != null && codec.readText().contains("effectMaterializationRequirementCanonical")) {
            "FAIL: single effect logical requirement canonical encoder required (R6-C2)"
        }
        require(r6MaterializerSource2 != null
                && r6MaterializerSource2.contains("CODEC.effectMaterializationRequirementCanonical(")) {
            "FAIL: effect node identity must use the single canonical encoder (R6-C)"
        }
        // 11. R6-H: effect stack order is ORDERED — canonical state must NOT
        // re-sort EffectInstance by id.
        require(effectSemanticsSource != null
                && !effectSemanticsSource.readText()
                        .contains("sorted(java.util.Comparator.comparing(EffectInstance::effectInstanceId))")) {
            "FAIL: authored effect stack order must be preserved (R6-H ORDERED); no instance-id re-sort"
        }
        // 12. final plan still carries the global EffectSemanticReference (R4-A2).
        val r6RenderPlanSource = javaFiles.find { it.name == "RenderPlan.java" }?.readText()
        require(r6RenderPlanSource != null && r6RenderPlanSource.contains("EffectSemanticReference")) {
            "FAIL: final RenderPlan must retain EffectSemanticReference (R4-A2 preserved)"
        }

        // ── ROADMAP20 FINAL implementation guard ─────────────────────────────
        // 13. no public caller snapshot minting — EffectSemanticSnapshot ctor is
        //     package-private; only the authority mints.
        val snapshotCtorSource = timelineEffectFiles.find { it.name == "EffectSemanticSnapshot.java" }?.readText()
        require(snapshotCtorSource != null && !snapshotCtorSource.contains("public EffectSemanticSnapshot(")) {
            "FAIL: EffectSemanticSnapshot must NOT have a public constructor (minting is domain-authority only)"
        }
        // 14. snapshot id excluded from the canonical semantic digest encoder —
        //     the canonical content encoder itself must not reference the id;
        //     error-message mentions of the id (diagnostics) are allowed.
        val snapshotCanonicalSource = timelineEffectFiles.find { it.name == "EffectSemanticSnapshotCanonicalSemantics.java" }?.readText()
        require(snapshotCanonicalSource != null
                && snapshotCanonicalSource.contains("id EXCLUDED")
                && !snapshotCanonicalSource.contains("snapshot.id().value() + \"@\"")
                && !snapshotCanonicalSource.contains("snapshot.id().value() + \"#\"")) {
            "FAIL: snapshot id must NOT participate in canonical semantic digest (EFFECT_SNAPSHOT_HANDLE_DOES_NOT_PARTICIPATE_IN_CANONICAL_SEMANTIC_DIGEST_V1)"
        }
        // 15. supportedBackendCapabilities excluded from definition semantic digest.
        val definitionCanonicalSource = timelineEffectFiles.find { it.name == "EffectDefinitionCanonicalSemantics.java" }?.readText()
        require(definitionCanonicalSource != null && definitionCanonicalSource.contains("supportedBackendCapabilities is NOT part")) {
            "FAIL: supportedBackendCapabilities must not enter canonical definition digest (provider-neutrality)"
        }
        // 16. authority enforces V1 automation fail-closed.
        val authoritySource2 = timelineEffectFiles.find { it.name == "EffectSemanticSnapshotAuthority.java" }?.readText()
        require(authoritySource2 != null && authoritySource2.contains("automationBindings") && authoritySource2.contains("unsupported in effect-semantics-v1")) {
            "FAIL: non-empty unverified automation must FAIL CLOSED at the domain authority (SA5)"
        }
        // 17. Render verified factory accepts only (snapshot, exact reference) —
        //     no effects/definitions/projection/caller-binding parameters.
        val verifiedFactorySource = javaFiles.find { it.name == "VerifiedEffectSemanticSnapshotFactory.java" }?.readText()
        require(verifiedFactorySource != null && verifiedFactorySource.contains("EffectSemanticSnapshotReference expectedReference")
                && !verifiedFactorySource.contains("List<EffectInstance> effects")) {
            "FAIL: verified factory must accept only (snapshot, pin) — caller effects/definitions authority removed"
        }
        // 18. Render materializer consumes derived per-clip effect views from the
        //     verified snapshot (not arbitrary lists).
        val materializerSource5 = javaFiles.find { it.name == "DefaultRenderMaterializer.java" }?.readText()
        require(materializerSource5 != null && materializerSource5.contains("effectsForClip(clip)")) {
            "FAIL: materializer must derive per-clip effects from the verified snapshot"
        }
        // 19. no mutable-latest EffectDefinition lookup in render path — no
        //     latestEffectDefinition / latestEffectSnapshot tokens.
        require(javaFiles.none { it.readText().contains("latestEffectDefinition") }
                && javaFiles.none { it.readText().contains("latestEffectSnapshot") }) {
            "FAIL: render planning must never perform mutable latest authored lookups"
        }
        // 20. capability requirement identity includes contract range in node identity.
        require(codec != null && codec.readText().contains("capabilityRequirementCanonical")
                && codec.readText().contains("req.capabilityId().value() + \"@\" + req.contractRange()")) {
            "FAIL: capability canonical identity = CapabilityId + ContractVersionRange (single encoder, §33)"
        }
        // 21. durable snapshot store + definition version registry exist and
        //     operate over the existing timeline_snapshot immutable rows
        //     (existing immutable Timeline rows; no alternate snapshot authority).
        val adapterFiles = fileTree(project(":timeline-module").file("src/main/java/com/example/platform/timeline/adapter")) { include("*.java") }.files
        val jdbcStoreSource = adapterFiles.find { it.name == "JdbcEffectSemanticSnapshotStore.java" }?.readText()
        require(jdbcStoreSource != null && jdbcStoreSource.contains("timeline_snapshot")
                && adapterFiles.any { it.name == "JdbcEffectDefinitionVersionRegistry.java" }) {
            "FAIL: durable JDBC snapshot store + definition version registry required (restart-safe invariants)"
        }
        // 22. Preserve the exact Owner-adopted migration inventory; no unclassified migrations.
        val migrationDir = project(":platform-app").file("src/main/resources/db/migration")
        require(migrationDir.listFiles().orEmpty().filter { it.name.endsWith(".sql") }.map { it.name }.toSet()
                == setOf("V1__baseline.sql", "V2__domain_schemas.sql", "V3__revision_shot_labels.sql", "V4__versioned_revision_shot_labels.sql", "V5__creative_recipe_library.sql", "V6__creative_proposals.sql", "V7__native_worker_administration.sql", "V8__storyboard_versions.sql", "V9__creative_asset_versions.sql", "V10__durable_shot_generation_attempts.sql", "V11__generation_contact_proof.sql", "V12__bounded_read_sharing.sql", "V13__sharing_outcomes.sql", "V14__event_scope.sql", "beforeMigrate.sql")) {
            "FAIL: unexpected Flyway migration inventory"
        }

        println("OK: ROADMAP20 C20 RenderPlan boundary guard passed (provider-neutral, kernel-bound, R2 B1/B2/B3, R3 B1/B2/M1, R4 A/B/M, R5 A/B/E/F, R6 A/B/C/D/F/H, FINAL snapshot pin, ${javaFiles.size} files)")
    }
}
