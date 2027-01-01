#!/usr/bin/env python3
"""Executable GREEN/RED policy matrix for the change-impact classifier."""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

sys.dont_write_bytecode = True


ROOT = Path(__file__).resolve().parents[2]
CLASSIFIER_PATH = ROOT / "scripts/ci/change_impact_classifier.py"
STANDARD_CI = ROOT / ".github/workflows/ci.yml"
FOUNDATION_CI = ROOT / ".github/workflows/architecture-drift.yml"
SEMGREP_CI = ROOT / ".github/workflows/semgrep-architecture.yml"
AMENDMENT = ROOT / "docs/architecture/governance/change-impact-driven-ci-governance-amendment-1.md"
CORRECTION = ROOT / "docs/architecture/governance/change-impact-driven-ci-governance-amendment-1-correction-1.md"
PHASE18_DECISION_RECOVERY = ROOT / "docs/architecture/governance/roadmap-22-phase-18-faof-2-decision-recovery.md"
PHASE18_DECISION_RECOVERY_CORRECTION_1 = ROOT / "docs/architecture/governance/roadmap-22-phase-18-faof-2-decision-recovery-correction-1.md"
REGISTRY = ROOT / "docs/architecture/governance/project-state/architecture-registry.yaml"
CURRENT_STATE = ROOT / "docs/architecture/governance/project-state/current-state.yaml"

PHASE18_ACCEPTED_SHA = "f00c0f36f7686314f6bb75a6b414751f66b95f9a"
PHASE18_ACCEPTED_TREE = "4b2ccb4c1161d1c4517a1d71b17616e6d8198595"
PHASE18_INTEGRATED_SHA = "c15751ee625248160dbd899a5f79172578619961"
PHASE18_INTEGRATED_TREE = "df93f7fb95d3dcd09132794b986aa3a995d8cdc1"
PHASE18_PRE_INTEGRATION_MAIN = "bb4c683d11f6fb866c64f5d68ca81be79985bfdb"
PHASE19_AUTHORIZATION_GATE = (
    "CHATGPT_ROADMAP_22_PHASE_19_FFMPEG_CPU_NATIVE_PULL_PROVIDER_"
    "BOUNDED_IMPLEMENTATION_FINAL_REVIEW"
)

STABLE_POLICY_IDS = (
    "CI_CHANGE_IMPACT_CLASSIFICATION_IS_PLATFORM_OWNED_V1",
    "CHANGE_IMPACT_TAXONOMY_IS_EXHAUSTIVE_AND_UNKNOWN_FAILS_CLOSED_V1",
    "BACKEND_AND_FRONTEND_CI_ARE_INDEPENDENTLY_IMPACT_GATED_V1",
    "CI_POLICY_SUMMARY_IS_UNCONDITIONAL_V1",
    "RUNTIME_IMAGE_PUBLICATION_REQUIRES_RUNTIME_CONTAINER_OR_BUILD_INPUT_IMPACT_V1",
    "NON_RUNTIME_CHANGES_MUST_NOT_PUBLISH_RUNTIME_IMAGES_V1",
    "GITOPS_SEMGREP_AND_ARCHITECTURE_VALIDATION_ARE_TARGETED_V1",
    "CLASSIFIER_DEPENDENT_CHECKOUTS_USE_COMPLETE_CREDENTIAL_FREE_HISTORY_V1",
)

FULL_VALIDATION_WITHOUT_IMAGE = {
    "full_ci",
    "backend_ci",
    "frontend_ci",
    "architecture_drift",
    "gitops_validation",
    "semgrep_validation",
    "formal_verification",
}
BUILD_GRAPH_POLICY = {
    "backend_ci",
    "architecture_drift",
    "semgrep_validation",
    "runtime_image_publish",
}
STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS = (
    "scripts/guards/validate-storage-object-identity-placement-migration-contract.py",
)
H8_GUARD_PATH = "scripts/guards/h8-operation-invocation-boundary-guard.py"
H7_V2_GUARD_PATH = "scripts/guards/h7-v2-architecture-guard.py"
JOOQ_CI_INFRASTRUCTURE_PATHS = (
    "scripts/test_verify_jooq_generated_schema_parity.py",
    "scripts/verify-jooq-generated-schema-parity.py",
    "foundation/typed-schema-module/regenerate-jooq-schema.sh",
)
JOOQ_BUILD_GRAPH_PATH = "foundation/typed-schema-module/jooq-codegen.xml"
EFFECTIVE_ACCESS_FACTOR_CONTRACT_PATH = "frontend/src/foundation/effectiveAccess.tsx"

spec = importlib.util.spec_from_file_location("change_impact_classifier", CLASSIFIER_PATH)
assert spec and spec.loader
classifier = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = classifier
spec.loader.exec_module(classifier)


CASES = (
    ("governance", "docs/architecture/governance/example.md", {"governance"}, {"architecture_drift"}),
    ("docs", "docs/development/example.md", {"docs"}, set()),
    ("frontend", "frontend/src/example.ts", {"frontend"}, {"frontend_ci", "architecture_drift"}),
    ("client-dependencies", "frontend/package-lock.json", {"frontend"}, {"frontend_ci", "architecture_drift"}),
    ("client-generator", "frontend/vite.config.ts", {"frontend"}, {"frontend_ci", "architecture_drift"}),
    ("backend-test", "modules/rendering/render-module/src/test/java/ExampleTest.java", {"backend_test"}, {"backend_ci"}),
    ("backend-runtime", "modules/rendering/render-module/src/main/java/Example.java", {"backend_runtime"}, {"backend_ci", "architecture_drift", "semgrep_validation", "runtime_image_publish"}),
    ("build-graph", "modules/rendering/render-module/build.gradle.kts", {"build_graph"}, {"backend_ci", "architecture_drift", "semgrep_validation", "runtime_image_publish"}),
    ("container", "applications/remote-render-worker/Dockerfile", {"container"}, {"backend_ci", "runtime_image_publish"}),
    ("root-dockerignore", ".dockerignore", {"container"}, {"backend_ci", "runtime_image_publish"}),
    ("gitops", "gitops/staging/deployment-api.yaml", {"gitops"}, {"gitops_validation"}),
    ("semgrep", ".semgrep/media-platform-architecture.yml", {"semgrep"}, {"semgrep_validation"}),
    ("formal-source", "formal/lean/Faof2Graph.lean", {"formal_verification"}, {"formal_verification"}),
    ("formal-script", "scripts/formal/validate-faof2.sh", {"formal_verification"}, {"formal_verification"}),
    ("workflow", ".github/workflows/ci.yml", {"workflow"}, {"full_ci", "backend_ci", "frontend_ci", "architecture_drift", "gitops_validation", "semgrep_validation", "formal_verification"}),
    ("ci-infrastructure", "scripts/ci/setup-test-runtime.sh", {"ci_infrastructure"}, {"full_ci", "backend_ci", "frontend_ci", "architecture_drift", "gitops_validation", "semgrep_validation", "formal_verification"}),
    ("storage-identity-placement-guard", "scripts/check-storage-identity-placement-m0-m1.py", {"ci_infrastructure"}, {"full_ci", "backend_ci", "frontend_ci", "architecture_drift", "gitops_validation", "semgrep_validation", "formal_verification"}),
    ("storage-identity-placement-guard-test", "scripts/test-check-storage-identity-placement-m0-m1.py", {"ci_infrastructure"}, {"full_ci", "backend_ci", "frontend_ci", "architecture_drift", "gitops_validation", "semgrep_validation", "formal_verification"}),
    ("storage-governance-migration-contract-guard", STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS[0], {"ci_infrastructure"}, FULL_VALIDATION_WITHOUT_IMAGE),
    ("jooq-schema-parity-test", JOOQ_CI_INFRASTRUCTURE_PATHS[0], {"ci_infrastructure"}, FULL_VALIDATION_WITHOUT_IMAGE),
    ("jooq-schema-parity-verifier", JOOQ_CI_INFRASTRUCTURE_PATHS[1], {"ci_infrastructure"}, FULL_VALIDATION_WITHOUT_IMAGE),
    ("jooq-schema-regeneration", JOOQ_CI_INFRASTRUCTURE_PATHS[2], {"ci_infrastructure"}, FULL_VALIDATION_WITHOUT_IMAGE),
    ("jooq-codegen-build-graph", JOOQ_BUILD_GRAPH_PATH, {"build_graph"}, BUILD_GRAPH_POLICY),
    ("h7-v2-authorization-guard", H7_V2_GUARD_PATH, {"backend_verification"}, {"backend_ci", "architecture_drift"}),
    ("generated-media", "frontend/src/contracts/semantic-batch.generated.ts", {"frontend", "backend_verification"}, {"frontend_ci", "backend_ci", "architecture_drift"}),
    ("generated-api", "docs/api/openapi-preview-current.json", {"docs", "backend_verification"}, {"backend_ci", "architecture_drift"}),
    ("effective-access-factor-contract", EFFECTIVE_ACCESS_FACTOR_CONTRACT_PATH, {"frontend", "backend_verification"}, {"frontend_ci", "backend_ci", "architecture_drift"}),
    ("unknown", "unowned/new-surface.xyz", {"unknown"}, {"full_ci", "backend_ci", "frontend_ci", "architecture_drift", "gitops_validation", "semgrep_validation", "formal_verification"}),
)


def assert_case(name: str, path: str, expected_categories: set[str], enabled: set[str]) -> None:
    result = classifier.Classification.from_paths([path], "matrix")
    actual_categories = set(result.categories)
    if not expected_categories <= actual_categories:
        raise AssertionError(f"{name}: categories {actual_categories} do not include {expected_categories}")
    policy = result.policy()
    for decision, value in policy.items():
        expected = decision in enabled
        if value != expected:
            raise AssertionError(f"{name}: {decision}={value}, expected {expected}")


def assert_workflow_contract(
    standard: str, foundation: str, standalone_semgrep_exists: bool = False
) -> None:
    classifier_command = "scripts/ci/change_impact_classifier.py"
    if classifier_command not in standard or classifier_command not in foundation:
        raise AssertionError("all classifier-authority workflows must use the platform classifier")
    if standalone_semgrep_exists:
        raise AssertionError("standalone Semgrep workflow remains as parallel execution authority")
    for name, workflow in (("standard", standard), ("foundation", foundation)):
        if "paths-ignore:" in workflow or "\n    paths:\n" in workflow:
            raise AssertionError(f"{name}: workflow retains an older path authority")
        if "dorny/paths-filter" in workflow:
            raise AssertionError(f"{name}: third-party path classification is parallel authority")
    if "if: needs.change-impact.outputs.backend_ci == 'true'" not in standard:
        raise AssertionError("Standard CI backend is not independently conditional")
    if "if: needs.change-impact.outputs.frontend_ci == 'true'" not in standard:
        raise AssertionError("Standard CI frontend is not independently conditional")
    if "if: needs.change-impact.outputs.formal_verification == 'true'" not in standard:
        raise AssertionError("Standard CI formal validation is not independently conditional")
    if "policy-summary:" not in standard or "if: always()" not in standard:
        raise AssertionError("Standard CI policy summary is not unconditional")
    validation, manual = standard.split("\n  promote-production:\n", 1)
    if "\npermissions:\n  contents: read\n" not in validation or "actions: read" not in validation:
        raise AssertionError("validation requires checkout and Foundation read access")
    for forbidden in (": write", "write-all", "docker/login-action", "docker/build-push-action",
                      "docker push", "--push", "create-pull-request", "update-gitops-manifests"):
        if forbidden in validation:
            raise AssertionError("unexpected publishing effect in validation: " + forbidden)
    images = validation.split("\n  images:\n", 1)[1]
    builds = [line.strip() for line in images.splitlines() if "docker buildx build" in line]
    expected = ["docker buildx build --output=type=cacheonly --file " + path + " ."
                for path in ("Dockerfile", "applications/remote-render-worker/Dockerfile", "applications/sandbox-worker/Dockerfile")]
    if builds != expected or "continue-on-error" in images or "|| true" in images:
        raise AssertionError("all three image builds must fail closed without publishing")
    for cmd in ("./scripts/render-k8s-manifests.sh staging",
                "./scripts/validate-production-readiness.sh build/k8s/staging",
                "./scripts/verify-egress-smoke-config.sh build/k8s/staging"):
        if "          " + cmd + "\n" not in images:
            raise AssertionError("missing offline validation: " + cmd)
    for release in manual.split("\n  deploy-staging:\n"):
        if "github.event_name == 'workflow_dispatch' &&" not in release.split("    permissions:", 1)[0]:
            raise AssertionError("release jobs require manual dispatch")
    image_gate = "needs.change-impact.outputs.runtime_image_publish == 'true'"
    proof = standard.partition('      - name: Verify Foundation before publication')[2].partition('        env:')[0]
    if image_gate not in proof or "github.event_name == 'workflow_dispatch'" not in proof:
        raise AssertionError("Foundation proof omitted for publication")
    for job in ('images', 'promote-production', 'deploy-staging'):
        gate = standard.split('\n  ' + job + ':\n', 1)[1].split('    permissions:', 1)[0]
        if "needs.policy-summary.result == 'success'" not in gate or 'needs:' not in gate:
            raise AssertionError('publication bypass: ' + job)
    if image_gate not in standard.split("\n  images:\n", 1)[1].split("    permissions:", 1)[0]:
        raise AssertionError("runtime image publication is not classifier-gated")
    if "if: needs.change-impact.outputs.architecture_drift == 'true'" not in foundation:
        raise AssertionError("Foundation architecture drift is not independently conditional")
    if "if: needs.change-impact.outputs.backend_ci == 'true'" not in foundation:
        raise AssertionError("Foundation full backend is not independently conditional")
    standard_backend = standard.split("\n  backend:\n", 1)[1].split("\n  frontend:\n", 1)[0]
    foundation_backend = foundation.split("\n  foundation-verification:\n", 1)[1].split(
        "\n  foundation-policy-summary:\n", 1
    )[0]
    hosted_forbidden = (
        "run: bash scripts/ci/setup-test-runtime.sh",
        "./gradlew --no-daemon test",
        "./gradlew --no-daemon --max-workers=1 test",
    )
    if any(item in standard_backend for item in hosted_forbidden):
        raise AssertionError("Standard hosted backend retains delegated runtime validation")
    if any(item in foundation_backend for item in hosted_forbidden):
        raise AssertionError("Foundation hosted backend retains delegated runtime validation")
    import shlex
    for job in (standard_backend, foundation_backend):
        commands = [shlex.split(line.strip().removeprefix('run: ')) for line in job.splitlines()
                    if line.strip().startswith('run: ./gradlew ')]
        required = {'--no-daemon', 'pfirr1RemediationCheck', 'compileJava', 'compileTestJava', ':platform-app:bootJar'}
        if len(commands) != 1 or set(commands[0][1:]) != required or len(commands[0]) != len(required) + 1:
            raise AssertionError("missing, excluded or repeated hosted build tasks")
    standard_hosted_required = (
        "docker build -t media-platform:ci .",
    )
    foundation_hosted_required = (
        "bash -n scripts/verify-pfirr1-jooq-authority-fail-closed.sh && bash -n scripts/ci/setup-test-runtime.sh",
        "bash scripts/verify-pfirr1-jooq-authority-fail-closed.sh",
    )
    if any(item not in standard_backend for item in standard_hosted_required):
        raise AssertionError("Standard hosted backend lost bounded compile/build validation")
    if any(item not in foundation_backend for item in foundation_hosted_required):
        raise AssertionError("Foundation hosted backend lost bounded foundation validation")
    if standard.count("\n  semgrep:\n") != 1:
        raise AssertionError("Standard CI does not own exactly one Semgrep job")
    if standard.count("\n  formal-validation:\n") != 1:
        raise AssertionError("Standard CI does not own exactly one formal validation job")
    formal_job = standard.split("\n  formal-validation:\n", 1)[1].split("\n  semgrep:\n", 1)[0]
    required_formal_job_contract = (
        "needs: change-impact",
        "if: needs.change-impact.outputs.formal_verification == 'true'",
        "uses: actions/checkout@v4",
        "fetch-depth: 0",
        "persist-credentials: false",
        "scripts/formal/validate-faof2.sh",
        "lean-4.19.0-linux.tar.zst",
        "6fe3ce97a58f44e2b3567d455b994eacec5bfe9ae7774f2a573444480ba813fe",
        "b80d66c91b4da3a1b3c5d3e6672cf8f4ab72ed2f7a6a1f0cf7d3aef747cf6a4b",
    )
    if any(item not in formal_job for item in required_formal_job_contract):
        raise AssertionError("Standard CI formal validation job is not reproducibly pinned")
    semgrep_job = standard.split("\n  semgrep:\n", 1)[1].split("\n  policy-summary:\n", 1)[0]
    required_semgrep_job_contract = (
        "needs: change-impact",
        "if: needs.change-impact.outputs.semgrep_validation == 'true'",
        "uses: actions/checkout@v4",
        "fetch-depth: 0",
        "persist-credentials: false",
        "uses: semgrep/semgrep-action@v1",
        "config: .semgrep/media-platform-architecture.yml",
        "SEMGREP_RULES: .semgrep/media-platform-architecture.yml",
    )
    if any(item not in semgrep_job for item in required_semgrep_job_contract):
        raise AssertionError("Standard CI Semgrep job does not match the canonical targeted contract")
    required_semgrep_policy_contract = (
        "needs: [change-impact, backend, frontend, gitops-validation, formal-validation, semgrep]",
        "FORMAL_REQUIRED: ${{ needs.change-impact.outputs.formal_verification }}",
        "FORMAL_RESULT: ${{ needs['formal-validation'].result }}",
        "SEMGREP_REQUIRED: ${{ needs.change-impact.outputs.semgrep_validation }}",
        "SEMGREP_RESULT: ${{ needs.semgrep.result }}",
        'echo "- semgrep: required=$SEMGREP_REQUIRED result=$SEMGREP_RESULT"',
        'test "$result" = "success"',
        'test "$result" = "skipped"',
        'require_result "$SEMGREP_REQUIRED" "$SEMGREP_RESULT" semgrep',
        'require_result "$FORMAL_REQUIRED" "$FORMAL_RESULT" formal-validation',
    )
    if any(item not in standard for item in required_semgrep_policy_contract):
        raise AssertionError("Standard CI policy summary does not report and enforce Semgrep")
    for name, workflow in (("standard", standard), ("foundation", foundation)):
        checkout_count = workflow.count("uses: actions/checkout@v4")
        if workflow.count("fetch-depth: 0") < checkout_count:
            raise AssertionError(f"{name}: classifier-dependent checkout has shallow history")
        if workflow.count("persist-credentials: false") < checkout_count:
            raise AssertionError(f"{name}: classifier-dependent checkout persists credentials")


def assert_phase18_post_integration_state(state: str) -> None:
    accepted_identity = (
        "  accepted_implementation:\n"
        "    milestone: ROADMAP_22_PHASE_18_FAOF_2\n"
        f"    sha: {PHASE18_ACCEPTED_SHA}\n"
        f"    tree: {PHASE18_ACCEPTED_TREE}\n"
        "    accepted_implementation_remote_reachable: true\n"
    )
    required_state = (
        "  canonical_main:\n",
        f"    sha: {PHASE18_INTEGRATED_SHA}\n",
        f"    tree: {PHASE18_INTEGRATED_TREE}\n",
        "  phase_17: CLOSED\n",
        "  phase_18_started: true\n",
        "  phase_18: CLOSED\n",
        "  phase_18_faof_2_decision_recovery: PASS\n",
        "  phase_18_implementation_authorized: true\n",
        "  phase_18_faof_2_bounded_implementation: CLOSED\n",
        "  phase_18_faof_2_bounded_implementation_acceptance: ACCEPTED\n",
        f"  phase_18_final_validated_tip: {PHASE18_ACCEPTED_SHA}\n",
        f"  phase_18_final_validated_tree: {PHASE18_ACCEPTED_TREE}\n",
        "  phase_18_final_review: PASS\n",
        f"  phase_18_closure_publication_sha: {PHASE18_INTEGRATED_SHA}\n",
        f"  phase_18_closure_publication_tree: {PHASE18_INTEGRATED_TREE}\n",
        "  phase_18_closure_publication_standard_ci_run: 33068621878\n",
        "  phase_18_closure_publication_standard_ci_status: completed/success\n",
        "  phase_18_closure_publication_foundation_verification_run: 33068621876\n",
        "  phase_18_closure_publication_foundation_verification_status: completed/success\n",
        f"  phase_18_canonical_main_pre_integration_sha: {PHASE18_PRE_INTEGRATION_MAIN}\n",
        "  phase_18_canonical_main_integration: COMPLETED_FAST_FORWARD_ONLY\n",
        f"  phase_18_canonical_main_integration_source_tip: {PHASE18_INTEGRATED_SHA}\n",
        f"  phase_18_canonical_main_integration_source_tree: {PHASE18_INTEGRATED_TREE}\n",
        "  phase_18_post_integration_standard_ci_run: 33070334626\n",
        "  phase_18_post_integration_standard_ci_status: completed/success\n",
        "  phase_18_post_integration_foundation_verification_run: 33070334585\n",
        "  phase_18_post_integration_foundation_verification_status: completed/success\n",
        "  phase_19_started: true\n",
        "  phase_19_implementation_authorization: AUTHORIZED\n",
        "  phase_19: IMPLEMENTATION_CANDIDATE_PENDING_CHATGPT_FINAL_REVIEW\n",
        "  phase_19_ffmpeg_cpu_native_pull_provider_bounded_implementation: IMPLEMENTATION_CANDIDATE_PENDING_CHATGPT_FINAL_REVIEW\n",
        "  faof_3: NOT_AUTHORIZED\n",
        "roadmap_23:\n  status: NOT_STARTED\n",
        f"  immediate_next_gate: {PHASE19_AUTHORIZATION_GATE}\n",
        f"  next_gate: {PHASE19_AUTHORIZATION_GATE}\n",
        "    phase: 19\n",
        "    started: true\n",
        "    implementation_authorized: true\n",
        "    implementation_status: IMPLEMENTATION_CANDIDATE_PENDING_CHATGPT_FINAL_REVIEW\n",
        "    authorization_condition: SATISFIED_BY_SUCCESSFUL_PHASE18_CANONICAL_INTEGRATION\n",
        "  phase_18_faof_2_bounded_implementation_record: docs/architecture/governance/roadmap-22-phase-18-faof-2-bounded-implementation.md\n",
        "  phase_18_faof_2_closure_publication_record: docs/architecture/governance/roadmap-22-phase-18-faof-2-closure-publication.md\n",
        "  phase_18_post_integration_governance_record: docs/architecture/governance/roadmap-22-phase-18-post-integration-governance.md\n",
        "  phase_19_ffmpeg_cpu_native_pull_provider_bounded_implementation_record: docs/architecture/governance/roadmap-22-phase-19-ffmpeg-cpu-native-pull-provider-bounded-implementation.md\n",
    )
    if state.count(accepted_identity) != 1 or any(
        state.count(item) != 1 for item in required_state
    ):
        raise AssertionError("Phase 18 FAOF-2 post-integration state drifted")
    forbidden_state = (
        "  phase_18: IN_PROGRESS\n",
        "  phase_18_faof_2_bounded_implementation: IN_PROGRESS\n",
        "  phase_19_started: false\n",
        "  phase_18_canonical_main_integration: AUTHORIZED_PENDING_FAST_FORWARD_ONLY\n",
        "  phase_19_implementation_authorization: AUTHORIZED_ONLY_AFTER_SUCCESSFUL_PHASE18_CANONICAL_INTEGRATION\n",
        "ROADMAP_22_PHASE_18_CANONICAL_MAIN_FAST_FORWARD_INTEGRATION_AUTHORIZED_PENDING",
        "CHATGPT_ROADMAP_22_PHASE_18_FAOF_2_BOUNDED_IMPLEMENTATION_REVIEW",
    )
    if any(item in state for item in forbidden_state):
        raise AssertionError("stale or unauthorized Phase 18 lifecycle state remains")


def assert_governance_contract() -> None:
    amendment = AMENDMENT.read_text()
    correction = CORRECTION.read_text()
    registry = REGISTRY.read_text()
    state = CURRENT_STATE.read_text()
    for stable_id in STABLE_POLICY_IDS:
        if amendment.count(f"`{stable_id}`") != 1:
            raise AssertionError(f"amendment stable ID is missing or duplicated: {stable_id}")
        if registry.count(f"- id: {stable_id}\n") != 1:
            raise AssertionError(f"registry stable ID is missing or duplicated: {stable_id}")
        registry_entry = registry.split(f"- id: {stable_id}\n", 1)[1]
        if not registry_entry.startswith("  status: ADOPTED\n"):
            raise AssertionError(f"registry stable ID is not adopted: {stable_id}")
    phase18_recovery = PHASE18_DECISION_RECOVERY.read_text()
    phase18_correction = PHASE18_DECISION_RECOVERY_CORRECTION_1.read_text()
    assert_phase18_post_integration_state(state)
    if "ROADMAP_22_PHASE_18_FAOF_2_BOUNDED_ARCHITECTURE_CONTRACT_V1" not in phase18_recovery:
        raise AssertionError("Phase18 Decision Recovery contract is missing")
    if "ROADMAP_22_PHASE_18_FAOF_2_DECISION_RECOVERY_CORRECTION_1_CONTRACT_V1" not in phase18_correction:
        raise AssertionError("Phase18 Decision Recovery Correction 1 contract is missing")
    if ("    change_impact_driven_ci_governance: ADOPTED\n" not in state
            or "  change_impact_driven_ci_governance_amendment: docs/architecture/governance/change-impact-driven-ci-governance-amendment-1.md\n" not in state
            or "  change_impact_driven_ci_governance_amendment_correction_1_record: docs/architecture/governance/change-impact-driven-ci-governance-amendment-1-correction-1.md\n" not in state):
        raise AssertionError("current state does not index the adopted amendment and correction")
    if (correction.count("CHATGPT_CHANGE_IMPACT_DRIVEN_CI_GOVERNANCE_AMENDMENT_1_CORRECTION_1_FINAL_REVIEW") != 2
            or "BASE=4cc61569f284a53efff0bb8462a4f8a416f04ed5" not in correction):
        raise AssertionError("historical append-forward correction evidence drifted")


def expect_red(
    name: str, standard: str, foundation: str, standalone_semgrep_exists: bool = False
) -> None:
    try:
        assert_workflow_contract(standard, foundation, standalone_semgrep_exists)
    except AssertionError:
        return
    raise AssertionError(f"RED mutation passed: {name}")


def expect_governance_red(name: str, state: str) -> None:
    try:
        assert_phase18_post_integration_state(state)
    except AssertionError:
        return
    raise AssertionError(f"RED mutation passed: {name}")


def governance_checks():
    assert_governance_contract()
    state = CURRENT_STATE.read_text()
    governance_mutations = (
        (
            "old-phase18-in-progress-state",
            state.replace("  phase_18: CLOSED\n", "  phase_18: IN_PROGRESS\n", 1).replace(
                "  phase_18_faof_2_bounded_implementation: CLOSED\n",
                "  phase_18_faof_2_bounded_implementation: IN_PROGRESS\n",
                1,
            ),
        ),
        (
            "wrong-phase19-authorization-gate",
            state.replace(PHASE19_AUTHORIZATION_GATE, "ARBITRARY_AGREED_GATE"),
        ),
        (
            "pending-phase18-integration-state",
            state.replace(
                "  phase_18_canonical_main_integration: COMPLETED_FAST_FORWARD_ONLY\n",
                "  phase_18_canonical_main_integration: AUTHORIZED_PENDING_FAST_FORWARD_ONLY\n",
            ),
        ),
        (
            "phase19-not-started",
            state.replace("  phase_19_started: true\n", "  phase_19_started: false\n"),
        ),
        (
            "phase19-authorization-drift",
            state.replace(
                "  phase_19_implementation_authorization: AUTHORIZED\n",
                "  phase_19_implementation_authorization: NOT_AUTHORIZED\n",
            ),
        ),
        (
            "integrated-main-identity-drift",
            state.replace(PHASE18_INTEGRATED_SHA, "2" * 40).replace(
                PHASE18_INTEGRATED_TREE, "3" * 40
            ),
        ),
        (
            "wrong-phase18-accepted-identity",
            state.replace(PHASE18_ACCEPTED_SHA, "0" * 40).replace(
                PHASE18_ACCEPTED_TREE, "1" * 40
            ),
        ),
    )
    for mutation in governance_mutations:
        expect_governance_red(*mutation)

    return governance_mutations


def main() -> None:
    for case in CASES:
        assert_case(*case)
    for filename in ("storage_guard.py", "test_storage_guard.py", "verify", "_local_validation/render_stack.py", "test_render_entry.py"):
        result = classifier.Classification.from_paths(["scripts/dev/" + filename], "storage_admission")
        if "ci_infrastructure" not in result.categories or not result.policy()["full_ci"]:
            raise AssertionError(f"Storage entry did not select full checks: {filename}")

    for path in (
        "scripts/check-storage-identity-placement-m0-m1.py",
        "scripts/test-check-storage-identity-placement-m0-m1.py",
    ):
        result = classifier.Classification.from_paths([path], "storage_guard_matrix")
        if set(result.categories) != {"ci_infrastructure"}:
            raise AssertionError(f"{path}: Storage authority guard classification is not exact")

    for path in STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS:
        result = classifier.Classification.from_paths([path], "storage_governance_guard_matrix")
        if set(result.categories) != {"ci_infrastructure"}:
            raise AssertionError(f"{path}: Storage governance guard classification is not exact")
        enabled = {decision for decision, value in result.policy().items() if value}
        if enabled != FULL_VALIDATION_WITHOUT_IMAGE:
            raise AssertionError(f"{path}: Storage governance guard policy is not exact")

    for path in JOOQ_CI_INFRASTRUCTURE_PATHS:
        result = classifier.Classification.from_paths([path], "jooq_owner_key_parity_matrix")
        if set(result.categories) != {"ci_infrastructure"}:
            raise AssertionError(f"{path}: jOOQ parity CI classification is not exact")
        if not result.policy()["full_ci"] or result.policy()["runtime_image_publish"]:
            raise AssertionError(f"{path}: jOOQ parity CI policy is not full validation without image")
    jooq_build_graph = classifier.Classification.from_paths(
        [JOOQ_BUILD_GRAPH_PATH], "jooq_owner_key_parity_matrix"
    )
    if set(jooq_build_graph.categories) != {"build_graph"}:
        raise AssertionError(f"{JOOQ_BUILD_GRAPH_PATH}: jOOQ codegen classification is not exact")
    if jooq_build_graph.policy()["full_ci"] or not jooq_build_graph.policy()["runtime_image_publish"]:
        raise AssertionError(f"{JOOQ_BUILD_GRAPH_PATH}: build graph policy did not include runtime image")

    empty = classifier.Classification.from_paths([], "matrix")
    if set(empty.categories) != {"unknown"} or not empty.policy()["full_ci"] or empty.policy()["runtime_image_publish"]:
        raise AssertionError("empty change set did not fail closed without image publication")
    mixed = classifier.Classification.from_paths(
        ["docs/architecture/governance/example.md", "modules/rendering/render-module/src/test/java/ExampleTest.java"],
        "matrix",
    )
    if mixed.policy()["runtime_image_publish"] or not mixed.policy()["backend_ci"]:
        raise AssertionError("governance/test-only change could publish a runtime image")
    formal_only = classifier.Classification.from_paths(
        ["formal/lean/Faof2Graph.lean", "formal/coq/Faof2Graph.v"], "matrix"
    )
    if (not formal_only.policy()["formal_verification"]
            or formal_only.policy()["backend_ci"]
            or formal_only.policy()["runtime_image_publish"]):
        raise AssertionError("formal-only change did not remain formal-only and non-publishing")
    formal_runtime_mixed = classifier.Classification.from_paths(
        ["formal/lean/Faof2Graph.lean", "modules/rendering/render-module/src/main/java/Example.java"], "matrix"
    )
    if (not formal_runtime_mixed.policy()["formal_verification"]
            or not formal_runtime_mixed.policy()["backend_ci"]
            or not formal_runtime_mixed.policy()["runtime_image_publish"]):
        raise AssertionError("actual mixed formal/runtime diff lost runtime effects")

    factor_contract = classifier.Classification.from_paths(
        [EFFECTIVE_ACCESS_FACTOR_CONTRACT_PATH], "effective_access_factor_contract"
    )
    if set(factor_contract.categories) != {"frontend", "backend_verification"}:
        raise AssertionError(
            f"{EFFECTIVE_ACCESS_FACTOR_CONTRACT_PATH}: effective-access factor contract "
            "classification is not exact"
        )
    if not (factor_contract.policy()["frontend_ci"]
            and factor_contract.policy()["backend_ci"]
            and factor_contract.policy()["architecture_drift"]):
        raise AssertionError(
            "effective-access factor contract change must run the frontend job and the "
            "backend authorization/effective-access guard job"
        )

    standard = STANDARD_CI.read_text()
    foundation = FOUNDATION_CI.read_text()
    assert_workflow_contract(standard, foundation, SEMGREP_CI.exists())
    mutations = (
        ("publisher", standard.replace("--output=type=cacheonly", "--push", 1), foundation),
        ("write-access", standard.replace("contents: read", "contents: write", 1), foundation),
        ("missing-build", standard.replace("docker buildx build", "echo", 1), foundation),
        ("readiness-suppressed", standard.replace("build/k8s/staging", "build/k8s/staging || true", 1), foundation),
        ("staging-on-push", standard.replace("github.event_name == 'workflow_dispatch' &&", "github.event_name == 'push' &&"), foundation),
        ("missing-publication-policy", standard.replace("needs.policy-summary.result == 'success'", "true", 1), foundation),
        ("missing-manual-policy", standard.replace("needs.policy-summary.result == 'success' &&", "true &&", 1), foundation),
        ("old-path-authority", standard.replace("pull_request:\n", "pull_request:\n    paths-ignore:\n      - 'docs/**'\n", 1), foundation),
        ("backend-unconditional", standard.replace("if: needs.change-impact.outputs.backend_ci == 'true'", "if: always()", 1), foundation),
        ("image-unconditional", standard.replace("needs.change-impact.outputs.runtime_image_publish == 'true' &&", "true &&", 1), foundation),
        ("foundation-consumer-unconditional", standard.replace("needs.change-impact.outputs.runtime_image_publish == 'true'", "github.ref == 'refs/heads/main'", 1), foundation),
        ("shallow-checkout", standard.replace("fetch-depth: 0", "fetch-depth: 1", 1), foundation),
        ("foundation-coupled", standard, foundation.replace("if: needs.change-impact.outputs.backend_ci == 'true'", "if: needs.change-impact.outputs.architecture_drift == 'true'", 1)),
        ("semgrep-unconditional", standard.replace("if: needs.change-impact.outputs.semgrep_validation == 'true'", "if: always()", 1), foundation),
        ("formal-unconditional", standard.replace("if: needs.change-impact.outputs.formal_verification == 'true'", "if: always()", 1), foundation),
        ("semgrep-policy-need-removed", standard.replace(", semgrep]", "]", 1), foundation),
        ("semgrep-policy-enforcement-removed", standard.replace('          require_result "$SEMGREP_REQUIRED" "$SEMGREP_RESULT" semgrep\n', "", 1), foundation),
        ("conditional-skip-contract-weakened", standard.replace('test "$result" = "skipped"', 'test "$result" = "success"', 1), foundation),
        ("standard-runtime-setup-restored", standard.replace("      - name: Run PFIRR1 remediation gates\n", "      - run: bash scripts/ci/setup-test-runtime.sh\n\n      - name: Run PFIRR1 remediation gates\n", 1), foundation),
        ("standard-compile-removed", standard.replace("compileJava compileTestJava ", "", 1), foundation),
        ("foundation-full-test-restored", standard, foundation.replace("      - name: Run bounded PFIRR1 gates\n", "      - run: ./gradlew --no-daemon test\n\n      - name: Run bounded PFIRR1 gates\n", 1)),
        ("foundation-jooq-proof-removed", standard, foundation.replace("      - name: Prove jOOQ authority verification is fail-closed\n        run: bash scripts/verify-pfirr1-jooq-authority-fail-closed.sh\n\n", "", 1)),
        ("standalone-semgrep-restored", standard, foundation, True),
    )
    for mutation in mutations:
        expect_red(*mutation)

    governance_mutations = () if sys.argv[1:] == ['--selection-only'] else governance_checks()

    original_classify_path = classifier.classify_path
    classifier.classify_path = lambda path: (("unknown",) if path == ".dockerignore"
                                               else original_classify_path(path))
    try:
        try:
            assert_case("root-dockerignore-rule-removal", ".dockerignore", {"container"},
                        {"backend_ci", "runtime_image_publish"})
        except AssertionError:
            pass
        else:
            raise AssertionError("RED mutation passed: root-dockerignore-container-rule-removal")
    finally:
        classifier.classify_path = original_classify_path

    storage_guard_paths = (
        "scripts/check-storage-identity-placement-m0-m1.py",
        "scripts/test-check-storage-identity-placement-m0-m1.py",
    )
    for path in storage_guard_paths:
        script_name = Path(path).name
        classifier.CI_SCRIPT_NAMES.remove(script_name)
        try:
            try:
                assert_case(
                    f"{script_name}-rule-removal",
                    path,
                    {"ci_infrastructure"},
                    {"full_ci", "backend_ci", "frontend_ci", "architecture_drift", "gitops_validation", "semgrep_validation", "formal_verification"},
                )
            except AssertionError:
                pass
            else:
                raise AssertionError(f"RED mutation passed: {script_name}-rule-removal")
        finally:
            classifier.CI_SCRIPT_NAMES.add(script_name)

    for path in STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS:
        classifier.STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS.remove(path)
        try:
            try:
                assert_case(
                    f"{Path(path).name}-rule-removal",
                    path,
                    {"ci_infrastructure"},
                    FULL_VALIDATION_WITHOUT_IMAGE,
                )
            except AssertionError:
                pass
            else:
                raise AssertionError(f"RED mutation passed: {Path(path).name}-rule-removal")
        finally:
            classifier.STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS.add(path)

    for path in JOOQ_CI_INFRASTRUCTURE_PATHS:
        classifier.JOOQ_CI_INFRASTRUCTURE_PATHS.remove(path)
        try:
            try:
                assert_case(
                    f"{Path(path).name}-rule-removal",
                    path,
                    {"ci_infrastructure"},
                    FULL_VALIDATION_WITHOUT_IMAGE,
                )
            except AssertionError:
                pass
            else:
                raise AssertionError(f"RED mutation passed: {Path(path).name}-rule-removal")
        finally:
            classifier.JOOQ_CI_INFRASTRUCTURE_PATHS.add(path)

    classifier.JOOQ_BUILD_GRAPH_PATHS.remove(JOOQ_BUILD_GRAPH_PATH)
    try:
        try:
            assert_case(
                "jooq-codegen-build-graph-rule-removal",
                JOOQ_BUILD_GRAPH_PATH,
                {"build_graph"},
                BUILD_GRAPH_POLICY,
            )
        except AssertionError:
            pass
        else:
            raise AssertionError("RED mutation passed: jooq-codegen-build-graph-rule-removal")
    finally:
        classifier.JOOQ_BUILD_GRAPH_PATHS.add(JOOQ_BUILD_GRAPH_PATH)

    print(
        f"CHANGE_IMPACT_CLASSIFIER_RED_MATRIX=PASS cases={len(CASES) + 4} "
        f"workflow_mutations={len(mutations)} governance_mutations={len(governance_mutations)} "
        f"classifier_mutations={2 + len(storage_guard_paths) + len(STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS) + len(JOOQ_CI_INFRASTRUCTURE_PATHS)}"
    )


def assert_summary_outcomes():
    import subprocess
    import textwrap
    foundation = FOUNDATION_CI.read_text()
    summary = foundation.split("\n  foundation-policy-summary:\n", 1)[1].split("\n  authorization-guards:", 1)[0]
    assert "api-contract-gate-controls" in summary.split("needs: [", 1)[1].split("]", 1)[0]
    assert "needs['api-contract-gate-controls'].result" in summary
    command = textwrap.dedent(summary.split("        run: |\n", 1)[1].split("\n  #", 1)[0])
    assert "verify_result" in command
    def success(env):
        return subprocess.run(["/bin/bash", "-se"], input=command, text=True,
                              env=env, capture_output=True).returncode == 0
    env = dict(GITHUB_SHA="a"*40, CLASSIFIER_RESULT="success")
    for key in ("API", "GUARDS", "ARCH", "BACKEND"):
        env[key+"_SUBJECT"] = env["GITHUB_SHA"]
        env[key+"_RESULT"] = "success"
        if key != "API":
            env[key+"_REQUIRED"] = "true"
    assert success(env)
    for key in ("API", "GUARDS", "ARCH", "BACKEND"):
        for result in ("", "failure", "cancelled", "skipped"):
            assert not success({**env, key+"_RESULT": result})
        assert not success({**env, key+"_SUBJECT": "b"*40})
    assert not success({**env, "GUARDS_REQUIRED": ""})
    for key in ("API", "GUARDS", "ARCH", "BACKEND"):
        env[key+"_RESULT"] = "skipped"
        env[key+"_SUBJECT"] = ""
        if key != "API":
            env[key+"_REQUIRED"] = "false"
    assert success(env)
    assert not success({**env, "API_RESULT": "success"})
    import json, os
    from unittest.mock import patch
    standard = STANDARD_CI.read_text()
    body = standard.split('      - name: Verify Foundation before publication\n', 1)[1].split('\n  #', 1)[0]
    assert 'needs.change-impact.outputs.runtime_image_publish' in body and 'refs/heads/main' in body
    script = textwrap.dedent(body.split('        run: |\n', 1)[1])
    repo, sha, base = 'example/sample', 'a'*40, 'b'*40
    env = dict(GITHUB_SHA=sha, GITHUB_REPOSITORY=repo, GITHUB_EVENT_NAME='push',
               GITHUB_REF_NAME='main', PUSH_BASE=base, GITHUB_RUN_ATTEMPT='1')
    run = dict(status='completed', conclusion='success', head_sha=sha, head_branch='main', id=42,
               repository=dict(full_name=repo), head_repository=dict(full_name=repo), event='push',
               path='.github/workflows/architecture-drift.yml', run_attempt=1,
               display_title=f'Foundation push {sha} from {base}')
    job = dict(name='foundation-policy-summary', status='completed', conclusion='success', run_id=42, head_sha=sha)
    def eligible(runs, jobs):
        requests = []
        def get(args, **kwargs):
            assert args[:2] == ['gh', 'api'] and args[2].startswith('repos/example/sample/actions/')
            requests.append(args[2])
            if args[2].endswith('actions/runs/77'):
                return json.dumps(dict(event='workflow_dispatch', head_sha=sha, actor=dict(id=1),
                                       created_at='2026-01-01T00:00:00Z'))
            if args[2].endswith(f"workflows/architecture-drift.yml/runs?head_sha={sha}&event={env['GITHUB_EVENT_NAME']}"):
                return json.dumps(dict(total_count=len(runs), workflow_runs=runs))
            assert args[2].endswith('runs/42/attempts/1/jobs?per_page=100')
            return json.dumps(dict(total_count=len(jobs), jobs=jobs))
        with patch.dict(os.environ, env, clear=True), patch('subprocess.check_output', get), patch('time.sleep'):
            try:
                exec(script, {})
                return len(requests) == (3 if env['GITHUB_EVENT_NAME'] == 'workflow_dispatch' else 2)
            except (SystemExit, ValueError, IndexError):
                return False
    assert eligible([run], [job])
    assert eligible([dict(run, head_branch='task/candidate'), run], [job])
    assert eligible([dict(run, display_title=f'Foundation push {sha} from other'), run], [job])
    for bad in ([], [run, run], [dict(run, event='pull_request')], [dict(run, head_sha=base)],
                [dict(run, display_title='other')], [dict(run, run_attempt=2)], [dict(run, conclusion='failure')]):
        assert not eligible(bad, [job])
    for bad in ([], [job, job], [dict(job, head_sha=base)], [dict(job, run_id=43)],
                [dict(job, conclusion='skipped')], [dict(job, conclusion='cancelled')]):
        assert not eligible([run], bad)
    env.update(GITHUB_EVENT_NAME='workflow_dispatch', GITHUB_RUN_ID='77', PUSH_BASE='',
               MANUAL_TAG='git-'+sha[:12], MANUAL_REGISTRY='', MANUAL_ENV='production')
    manual = dict(run, event='workflow_dispatch', display_title=f'Foundation workflow_dispatch {sha} from full',
                  actor=dict(id=1), created_at='2026-01-01T00:00:01Z')
    old = dict(manual, created_at='2025-12-31T00:00:00Z')
    assert eligible([old, manual], [job])
    assert not eligible([old], [job])
    assert not eligible([dict(manual, actor=dict(id=2))], [job])
    for tag in ('latest', 'git-'+base[:12], ''):
        env['MANUAL_TAG'] = tag
        assert not eligible([manual], [job])
    env['MANUAL_ENV'] = 'staging'
    assert eligible([manual], [job])
    env['MANUAL_REGISTRY'] = 'unverified'
    assert not eligible([manual], [job])
    print("Foundation summary: required, skipped, missing, failed, cancelled and wrong-subject controls passed")


def assert_authority_test_selection() -> None:
    import subprocess
    import tempfile
    h8 = classifier.Classification.from_paths([classifier.H8_GUARD_PATH])
    assert set(h8.categories) == {"backend_verification"}
    assert h8.policy()["backend_ci"] and h8.policy()["architecture_drift"]
    assert not h8.policy()["full_ci"] and not h8.policy()["frontend_ci"]
    assert h8.authority_test_groups() == ("identity",)
    h7_v2 = classifier.Classification.from_paths([classifier.H7_V2_GUARD_PATH])
    assert set(h7_v2.categories) == {"backend_verification"}
    assert h7_v2.policy()["backend_ci"] and h7_v2.policy()["architecture_drift"]
    assert not h7_v2.policy()["full_ci"] and not h7_v2.policy()["frontend_ci"]
    assert h7_v2.authority_test_groups() == ("identity",)
    entry = classifier.Classification.from_paths([classifier.AUTHORITY_TEST_ENTRYPOINT])
    assert entry.authority_test_groups() == classifier.AUTHORITY_GROUPS
    assert not entry.policy()["full_ci"] and "docs" not in entry.categories
    delivery = classifier.Classification.from_paths(["modules/delivery/delivery-module/src/main/java/Notification.java"])
    assert delivery.authority_test_groups() == ("identity", "outbox")
    mixed = classifier.Classification.from_paths([classifier.H8_GUARD_PATH, "modules/delivery/delivery-module/src/main/java/Notification.java", "frontend/src/app.tsx"])
    assert mixed.authority_test_groups() == ("identity", "outbox")
    assert mixed.policy()["frontend_ci"] and mixed.policy()["backend_ci"]
    for path in ["scripts/guards/new-unknown-guard.py", "scripts/test-new-unknown.sh"]:
        unknown = classifier.Classification.from_paths([path])
        assert unknown.policy()["full_ci"] and unknown.authority_test_groups() == classifier.AUTHORITY_GROUPS
    for path in ["build.gradle.kts", "foundation/shared-kernel/src/main/java/Shared.java", "foundation/typed-schema-module/src/main/java/Schema.java", "applications/platform-app/src/main/java/com/example/platform/security/JwtAuthFilter.java"]:
        broad = classifier.Classification.from_paths([path])
        assert broad.policy()["backend_ci"] and broad.authority_test_groups() == classifier.AUTHORITY_GROUPS
    runner = (ROOT / classifier.AUTHORITY_TEST_ENTRYPOINT).read_text()
    # Compare descriptions with actual arguments without ever running a real Gradle process.
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        script = root / classifier.AUTHORITY_TEST_ENTRYPOINT
        script.parent.mkdir()
        script.write_text(runner)
        recorder = root / "gradlew"
        recorder.write_text('#!/bin/sh\nprintf "%s\\0" "$@" > invoked\n')
        recorder.chmod(0o700)
        invoked = root / "invoked"
        for group in (*classifier.AUTHORITY_GROUPS, "owner-events", "workflow", "workflow-plan", "compile"):
            description = subprocess.check_output(["bash", script, "--describe", group], cwd=root)
            assert description.endswith(b"\0") and not invoked.exists(), group
            subprocess.run(["bash", script, group], cwd=root, check=True)
            assert description == invoked.read_bytes(), group
            invoked.unlink()
        billing = classifier.task_filters(root, ["billing"])["platform-app"]
        assert "*RuntimeObservedUsageEmitterTest" in billing
    assert 'exec python3 -IB scripts/dev/verify affected' in runner
    import runpy
    inventory = runpy.run_path(str(ROOT/'scripts/dev/_local_validation/postgres_suite.py'))['inventory'](ROOT)
    def plan(*paths):
        return classifier.local_plan(ROOT, classifier.Classification.from_paths(paths, 'local'), inventory)
    samples = {}
    for name in ('ArtifactApplicationControllerTest', 'TimelineRevisionRepositoryMergeMetadataTest',
                 'ArtifactCatalogConfiguration', 'JdbcEffectDefinitionVersionRegistry', 'AddMediaClipOperationTest'):
        path, = ROOT.glob('**/src/*/java/**/' + name + '.java')
        samples[name] = path.relative_to(ROOT).as_posix()
        tasks, pg = plan(samples[name])
        module = classifier._layout['PROJECT_IDS'][path.relative_to(ROOT).as_posix().split('/src/')[0]]
        assert module in tasks
        if name.endswith('Test') and tasks[module] is not None:
            assert any(test.endswith('.' + name) for test in tasks[module])
        for tests in tasks.values():
            if tests is not None:
                assert len(tests) == len(set(tests))
    tasks, pg = plan(*samples.values())
    assert tasks['artifact-module'] is None and tasks['timeline-module'] is None
    assert len(pg) == len(set(pg)) and all(target in inventory for target in pg)
    full, all_pg = plan('scripts/dev/verify')
    assert all_pg == inventory and full['platform-app'] is None
    assert full['platform-algorithms:graph'] is None
    for contract, consumer in (("audit-contract-module", "identity-access-module"),
                               ("render-plan-contracts", "render-module")):
        source = next((ROOT / classifier._layout["PROJECT_PATHS"][contract] / "src/main/java").rglob("*.java"))
        selection, _ = plan(source.relative_to(ROOT).as_posix())
        assert contract not in selection and selection[consumer] is None
    assert 'platform-algorithms' not in full and 'test-conformance-support' not in full
    graph = 'com.example.platform.graph.BidirectionalGraphViewTest'
    graph_tasks, _ = plan('foundation/platform-algorithms/graph/src/test/java/' + graph.replace('.', '/') + '.java')
    assert graph in graph_tasks['platform-algorithms:graph']
    shared, _ = plan('testing/test-conformance-support/src/test/java/com/example/platform/testsupport/Phase17SandboxConformance.java')
    assert 'test-conformance-support' not in shared
    assert shared['sandbox-isolation-module'] is None and shared['platform-app'] is None
    assert sum(test.endswith('.ModularityTest') for test in tasks['platform-app']) == 1
    assert 'com.example.platform.testinfra.OperationBatchPostgresTest' in plan(
        'applications/platform-app/src/test/java/com/example/platform/testinfra/OperationBatchPostgresTest.java')[1]
    inherited, shards = plan('applications/platform-app/src/test/java/com/example/platform/migration/CanonicalRevisionTransactions.java')
    assert not any(key.endswith('CanonicalRevisionTransactions') for key in inherited.get('platform-app') or ())
    owned = [k for k in inventory if 'H7V2CanonicalOwnershipInvariantTest#' in k]
    assert owned and set(owned) <= set(shards)
    # Exercise the actual reader with a successful exit but missing, skipped or incomplete XML.
    verify = runpy.run_path(str(ROOT/'scripts/dev/verify'))
    check = verify['gradle_checks']
    def record(command, directory, name, timeout):
        log = directory / 'gradle.stdout'
        log.write_text('VERIFICATION_GRADLE 9.1.0\n')
        if xml is not None:
            output = directory / 'xml/sample'
            output.mkdir()
            (output/'TEST-Sample.xml').write_text(xml)
            if expected is not None:
                import json
                (output.parent/'sample.json').write_text(json.dumps(expected))
                (output.parent/'sample.events').write_text('\n'.join(
                    json.dumps(['example.Sample', label, label, 'SUCCESS']) for label in invocations))
        return dict(exit_code=0, stdout=str(log))
    check.__globals__['run_command'] = record
    good = '<testsuite tests="1" errors="0" skipped="0" failures="0"><testcase classname="example.Sample" name="ok()"/></testsuite>'
    one = [['example.Sample', 'ok', 'sample-ok', 0]]
    sibling = one + [['example.Sample', 'omitted', 'sample-omitted', 0]]
    other = one + [['example.Other', 'missing', 'other-missing', 0]]
    invocations = ['ok()']
    for xml, required, expected, success in ((good, ['*Sample'], one, True), (None, ['*Sample'], one, False),
            (good, ['*Sample'], None, False), (good, ['*Sample'], sibling, False),
            (good, ['*Sample.ok'], sibling, True), (good, None, other, False),
            (good, ['example.*'], other, False), (good, None, one, True),
            (good, ['*Sample', '*Missing'], one, False), (good.replace('skipped="0"', 'skipped="1"'), None, one, False),
            (good.replace('tests="1"', 'tests="0"'), None, one, False)):
        with tempfile.TemporaryDirectory() as tmp:
            old = Path(tmp)/'previous'
            old.mkdir()
            (old/'TEST-Sample.xml').write_text(good)
            outcome = check(Path(tmp), {'sample': required}, 10)
            assert (outcome['exit_code'] == 0) == success, outcome
    for invocations, labels, success in ((['ok()[1]'], ['ok()[1]'], False),
                                         (['ok()[1]', 'ok()[2]'], ['ok()[1]'], False),
                                         (['ok()', 'ok()'], ['ok()', 'ok()'], False),
                                         (['ok()[1]', 'ok()[2]'], ['ok()[1]', 'ok()[2]'], True)):
        xml = (f'<testsuite tests="{len(labels)}" errors="0" skipped="0" failures="0">' +
               ''.join(f'<testcase classname="example.Sample" name="{label}"/>' for label in labels)
               + '</testsuite>')
        expected = [['example.Sample', 'ok', 'template', 2]]
        with tempfile.TemporaryDirectory() as tmp:
            outcome = check(Path(tmp), {'sample': None}, 10)
            assert (outcome['exit_code'] == 0) == success, outcome
    import json
    # Preserve failed and skipped evidence, never borrow the next module or promote a nonzero exit.
    for marker, label, status, code in [('failure','failures','FAILURE',7), ('error','errors','FAILURE',0),
                                         ('skipped','skipped','SKIPPED',0)]:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            log = root/'gradle.stdout'
            log.write_text('VERIFICATION_GRADLE 9.1.0\n')
            folder = root/'xml'
            (folder/'sample').mkdir(parents=True)
            raw = good.replace(label + '="0"', label + '="1"').replace('/>', f'><{marker}/></testcase>')
            (folder/'sample/TEST-Sample.xml').write_text(raw)
            (folder/'sample.json').write_text(json.dumps(one))
            (folder/'sample.events').write_text(json.dumps(['example.Sample','ok()','ok()',status]))
            original = dict(exit_code=code,stdout=str(log))
            outcome = verify['gradle_receipt'](folder, {'missing': None, 'sample': None}, original)
            assert outcome['raw_exit_code'] == code and outcome['exit_code'] == (code or 1)
            assert outcome['discovered'] == {'sample': ['sample-ok']}
            assert outcome['executed']['sample'] == ([] if marker == 'skipped' else [('example.Sample','ok()')])
            assert outcome['outcomes']['sample'] == [['example.Sample','ok()',status]]
            assert set(outcome['incomplete']) == {'sample','missing'} and len(outcome['reports']) == 3
            (folder/'sample/TEST-Sample.xml').write_text(good)
            (folder/'sample.events').write_text(json.dumps(['example.Sample','ok()','ok()','SUCCESS']))
            still_failed = verify['gradle_receipt'](folder, {'sample': None}, dict(exit_code=7,stdout=str(log)))
            assert still_failed['exit_code'] == 7 and not still_failed['incomplete']
    for bad in ([], ['not-a-known-impact']):
        try:
            plan(*bad)
        except ValueError:
            continue
        raise AssertionError('empty/unknown plan passed')
    for group in classifier.AUTHORITY_GROUPS:
        assert f"  {group})" in runner
    # Real Git statuses exercise added/deleted and both sides of a rename.
    with tempfile.TemporaryDirectory(prefix="ep08-classifier-") as tmp:
        root = Path(tmp)
        def git(*args: str) -> str:
            return subprocess.check_output(["git", *args], cwd=root, text=True, stderr=subprocess.DEVNULL).strip()
        git("init"); git("config", "user.email", "classifier@example.invalid"); git("config", "user.name", "Classifier test")
        source = root / classifier.H8_GUARD_PATH; source.parent.mkdir(parents=True); source.write_text("guard content\n" * 20)
        unknown = root / "unknown.rule"; unknown.write_text("retired unknown\n")
        git("add", "."); git("commit", "-m", "base"); base = git("rev-parse", "HEAD")
        target = root / "docs/renamed.md"; target.parent.mkdir(); source.rename(target); unknown.unlink()
        frontend = root / "frontend/new.ts"; frontend.parent.mkdir(); frontend.write_text("export const value = 1\n")
        git("add", "-A"); git("commit", "-m", "rename delete add"); head = git("rev-parse", "HEAD")
        paths = classifier.changed_paths_from_git(root, base, head)
        assert set(paths) == {classifier.H8_GUARD_PATH, "docs/renamed.md", "unknown.rule", "frontend/new.ts"}
        assert classifier.Classification.from_paths(paths).policy()["full_ci"]
        target.write_text("dirty")
        (root/"untracked.java").write_text("new")
        assert {"docs/renamed.md", "untracked.java"} <= set(classifier.local_changes(root, head, head).paths)
    print("AUTHORITY_TEST_SELECTION=PASS known/mixed/unknown/cross-cutting/add/delete/rename")


if __name__ == "__main__":
    main()
    assert_summary_outcomes()
    assert_authority_test_selection()
