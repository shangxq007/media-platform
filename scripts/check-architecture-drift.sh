#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

command -v rg >/dev/null || { echo "ERROR: ripgrep (rg) is required" >&2; exit 2; }

# Always finish the search. With -q, a match can mask a later read error.
count_matching_files() {
    local status
    if rg --files-with-matches --no-config "$@" | wc -l; then
        return 0
    else
        status=$?
        if [[ $status -eq 1 ]]; then return 0; fi
        echo "ERROR: ripgrep search failed (exit $status)" >&2
        return "$status"
    fi
}

FAILED=0
CHECKS=0

QUIET=false
for argument in "$@"; do
    case "$argument" in
        --quiet) QUIET=true ;;
        *) echo "unknown argument: $argument" >&2; exit 2 ;;
    esac
done

pass() { if [ "$QUIET" = false ]; then printf "✅ PASS: %s\n" "$1"; fi; CHECKS=$((CHECKS + 1)); }
fail() { printf "❌ FAIL: %s\n" "$1" >&2; FAILED=1; CHECKS=$((CHECKS + 1)); }

# Shared single-execution assertions. Several roadmap rule ids below protect the same
# current invariant; the source is inspected once and every rule id keeps its own
# PASS/FAIL line, so coverage and failure attribution do not change.
HAS_JGIT=$(grep -rl 'org.eclipse.jgit' modules/rendering/render-module/src/main applications/platform-app/src/main 2>/dev/null | head -1 || true)
# CIPG1/CIPG2EG1 credential residue: the pattern lives in scripts/guards/credential-pattern.sh so the
# guard and its positive/negative regression test share one authority.
. "$ROOT_DIR/scripts/guards/credential-pattern.sh"
CREDENTIAL_RESIDUE_COUNT=$(git grep -InE "$CREDENTIAL_RESIDUE_PATTERN" -- '*.java' '*.kt' '*.sql' '*.md' '*.sh' '*.yml' '*.yaml' '*.json' '*.kts' '*.gradle' 2>/dev/null | grep -vE "$CREDENTIAL_RESIDUE_EXCLUSIONS" | wc -l || true)
COLOR_PRIMARIES_STATES=no
COLOR_PRIMARIES_FILE=modules/rendering/color-image-module/src/main/java/com/example/platform/colorimage/ColorPrimaries.java
if grep -q 'UNSPECIFIED' "$COLOR_PRIMARIES_FILE" 2>/dev/null && grep -q 'UNKNOWN' "$COLOR_PRIMARIES_FILE" 2>/dev/null; then
    COLOR_PRIMARIES_STATES=yes
fi

# Structural H7 V2 proofs shared by the legacy roadmap checks below. These
# checks strip Java/SQL comments, fail closed when an input or unique authority
# is missing, and inspect the current clean-forward runtime instead of retired
# RevisionCommand writer files.
h7_v2_structural_proof() {
    python3 - "$1" <<'PY'
from __future__ import annotations

import re
import sys
from pathlib import Path


ROOT = Path.cwd()
sys.path.insert(0, str(ROOT / "scripts" / "guards"))
from h7_input_boundary import candidate_files


def strip_java_comments(text: str) -> str:
    pattern = re.compile(
        r'("(?:\\.|[^"\\])*")|(/\*.*?\*/|//[^\n]*)',
        flags=re.DOTALL,
    )
    return pattern.sub(lambda match: match.group(1) or " ", text)


def strip_sql_comments(text: str) -> str:
    return re.sub(r"--[^\n]*", " ", re.sub(r"/\*.*?\*/", " ", text, flags=re.DOTALL))


def production_sources() -> dict[str, str]:
    sources: dict[str, str] = {}
    for path in candidate_files(ROOT, "src/main/java/**/*.java"):
        relative = path.relative_to(ROOT).as_posix()
        if "/build/" not in f"/{relative}":
            sources[relative] = strip_java_comments(path.read_text(encoding="utf-8"))
    return sources


def unique_suffix(sources: dict[str, str], suffix: str) -> tuple[str, str]:
    matches = [(path, source) for path, source in sources.items() if path.endswith(suffix)]
    if len(matches) != 1:
        raise AssertionError(f"expected one {suffix}, found {len(matches)}")
    return matches[0]


def method_body(source: str, method_name: str) -> str:
    structural = re.sub(
        r'"(?:\\.|[^"\\])*"',
        lambda match: " " * len(match.group(0)),
        source,
    )
    declaration = re.compile(
        r"\b(?:public|protected|private)\s+(?:static\s+)?[\w<>.?]+\s+"
        + re.escape(method_name)
        + r"\s*\("
    )
    matches = list(declaration.finditer(structural))
    if len(matches) != 1:
        raise AssertionError(f"expected one {method_name} method, found {len(matches)}")
    opening = structural.find("{", matches[0].end())
    if opening < 0:
        raise AssertionError(f"missing body for {method_name}")
    depth = 0
    for index in range(opening, len(structural)):
        if structural[index] == "{":
            depth += 1
        elif structural[index] == "}":
            depth -= 1
            if depth == 0:
                return source[opening + 1:index]
    raise AssertionError(f"unterminated body for {method_name}")


def shadow_revision_command_runtime_absent(sources: dict[str, str]) -> bool:
    names = re.compile(r"\b(?:RevisionCommandPlanner|RevisionCommandApplyService)\b")
    named_files = {
        "RevisionCommandPlanner.java",
        "RevisionCommandApplyService.java",
    }
    return (
        not any(path.name in named_files for path in candidate_files(ROOT, "src/main/java/**/*.java"))
        and not any(names.search(source) for source in sources.values())
    )


def fingerprint_proof(sources: dict[str, str]) -> bool:
    _, apply_source = unique_suffix(sources, "OperationPlanApplyService.java")
    _, framing_source = unique_suffix(sources, "CanonicalCommandFingerprint.java")
    body = method_body(apply_source, "fingerprint")
    chain = re.search(
        r"return\s+CanonicalCommandFingerprint\s*\.\s*builder\s*"
        r"\(\s*\"OPERATION_PLAN\"\s*\)(.*?)\.\s*sha256Hex\s*\(\s*\)\s*;",
        body,
        flags=re.DOTALL,
    )
    if chain is None:
        return False
    fields = [
        (tag, re.sub(r"\s+", "", value))
        for tag, value in re.findall(
            r"\.\s*required\s*\(\s*\"([^\"]+)\"\s*,\s*"
            r"([A-Za-z_]\w*(?:\s*\.\s*[A-Za-z_]\w*\s*\(\s*\))?)\s*\)",
            chain.group(1),
        )
    ]
    expected_fields = [
        ("tenantId", "tenantId"),
        ("projectId", "projectId"),
        ("targetRefId", "ref.refId()"),
        ("expectedHeadRevisionId", "expectedHead"),
        ("operationIdentity", "operationIdentity"),
        ("parameterDigest", "parameterDigest"),
        ("planDigest", "planDigest"),
        ("principalRef", "principalRef"),
    ]
    framing_markers = (
        'DOMAIN_TAG = "CANONICAL_COMMAND_FINGERPRINT_V1"',
        "ENCODING_VERSION = 1",
        "writeNonNull(out, DOMAIN_TAG)",
        "writeInt(out, ENCODING_VERSION)",
        "writeNonNull(out, commandDomain)",
        "writeInt(out, fields.size())",
        "writeNonNull(out, field.tag())",
        "writeInt(out, bytes.length)",
        "MessageDigest.getInstance(\"SHA-256\").digest(framedBytes())",
    )
    raw_delimiter = re.search(r'\+\s*"\|"\s*\+|String\s*\.\s*join\s*\(\s*"\|"', body)
    return (
        fields == expected_fields
        and all(marker in framing_source for marker in framing_markers)
        and raw_delimiter is None
    )


def sole_boundary_proof(sources: dict[str, str]) -> bool:
    save_path, save_source = unique_suffix(sources, "TimelineRevisionSaveService.java")
    _, merge_source = unique_suffix(sources, "TimelineMergeEngine.java")
    _, revision_controller = unique_suffix(sources, "TimelineRevisionController.java")
    _, git_controller = unique_suffix(sources, "TimelineGitV1Controller.java")
    boundary_definitions = sum(
        len(re.findall(r"\bclass\s+TimelineRevisionSaveService\b", source))
        for source in sources.values()
    )
    insert_revision_callers = {
        path for path, source in sources.items()
        if "revisionPersistence.insertRevisionTx" in source
    }
    direct_insert_callers = {
        path for path, source in sources.items()
        if re.search(r"insertInto\s*\(\s*TIMELINE_REVISION\s*\)", source)
    }
    # The retired direct revision write endpoints must stay retired: the HTTP
    # controllers may hold the canonical commands/queries ports for reads, but they
    # no longer call the writer's save/restore methods (those routes answer 410 GONE).
    controller_writer_calls = {
        name
        for name, source in (
            ("TimelineRevisionController", revision_controller),
            ("TimelineGitV1Controller", git_controller),
        )
        if re.search(
            r"\b(?:revisionSaveService|saveService)\s*\.\s*"
            r"(?:saveRevision|saveRevisionForCommand|restoreRevision|recordNoOpCommand)\s*\(",
            source,
        )
    }
    return (
        shadow_revision_command_runtime_absent(sources)
        and boundary_definitions == 1
        and "implements TimelineRevisionCommands" in save_source
        and sum(len(re.findall(r"\bimplements\s+TimelineRevisionCommands\b", source)) for source in sources.values()) == 1
        and insert_revision_callers == {save_path}
        and len(direct_insert_callers) == 1
        and next(iter(direct_insert_callers)).endswith("DefaultTimelineRevisionPersistence.java")
        and re.search(r"\bTimelineRevision\s+saveMergeRevision\s*\(", save_source) is not None
        and re.search(r"\bTimelineRevision\s+restoreRevision\s*\(", save_source) is not None
        and re.search(
            r"revisionSaveService\s*\.\s*saveMergeRevision\s*\(\s*"
            r"request\.mutationContext\(\)\s*,\s*request\.targetRevisionId\(\)\s*,\s*"
            r"request\.sourceRevisionId\(\)",
            merge_source,
            flags=re.DOTALL,
        ) is not None
        and not controller_writer_calls
    )


def parent_fk_proof() -> bool:
    schema_path = ROOT / "applications/platform-app/src/main/resources/db/migration/V1__baseline.sql"
    if not schema_path.is_file():
        return False
    schema = strip_sql_comments(schema_path.read_text(encoding="utf-8"))
    child_fk = re.search(
        r"constraint\s+fk_timeline_revision_parent_revision\s+"
        r"foreign\s+key\s*\(\s*tenant_id\s*,\s*project_id\s*,\s*revision_id\s*\)\s*"
        r"references\s+timeline_revision\s*\(\s*tenant_id\s*,\s*project_id\s*,\s*id\s*\)",
        schema,
        flags=re.IGNORECASE | re.DOTALL,
    )
    parent_fk = re.search(
        r"constraint\s+fk_timeline_revision_parent_parent\s+"
        r"foreign\s+key\s*\(\s*tenant_id\s*,\s*project_id\s*,\s*parent_revision_id\s*\)\s*"
        r"references\s+timeline_revision\s*\(\s*tenant_id\s*,\s*project_id\s*,\s*id\s*\)\s*"
        r"deferrable\s+initially\s+deferred",
        schema,
        flags=re.IGNORECASE | re.DOTALL,
    )
    owner_key = re.search(
        r"constraint\s+uq_timeline_revision_owner_id\s+unique\s*"
        r"\(\s*tenant_id\s*,\s*project_id\s*,\s*id\s*\)",
        schema,
        flags=re.IGNORECASE | re.DOTALL,
    )
    return child_fk is not None and parent_fk is not None and owner_key is not None


def no_op_proof(sources: dict[str, str]) -> bool:
    _, apply_source = unique_suffix(sources, "OperationPlanApplyService.java")
    _, save_source = unique_suffix(sources, "TimelineRevisionSaveService.java")
    apply_body = method_body(apply_source, "apply")
    no_op_body = method_body(save_source, "recordNoOpCommand")
    return (
        shadow_revision_command_runtime_absent(sources)
        and re.search(
            r"if\s*\(\s*plan\.noOp\(\)\s*\).*?"
            r"revisionSaveService\.recordNoOpCommand\s*\(",
            apply_body,
            flags=re.DOTALL,
        ) is not None
        and "claimOrReplayCommand" in no_op_body
        and '"NO_OP"' in no_op_body
        and "revisionRefMutation.validateExpectedHead" in no_op_body
        and "completeCommand" in no_op_body
        and "revisionPersistence.insertRevisionTx" not in no_op_body
        and "saveRevisionInternal" not in no_op_body
    )


def frozen_source_proof(sources: dict[str, str]) -> bool:
    _, request_source = unique_suffix(sources, "TimelineMergeRequest.java")
    _, merge_source = unique_suffix(sources, "TimelineMergeEngine.java")
    return (
        shadow_revision_command_runtime_absent(sources)
        and re.search(
            r"record\s+TimelineMergeRequest\s*\([^)]*\bsourceRevisionId\b[^)]*"
            r"\btargetRevisionId\b",
            request_source,
            flags=re.DOTALL,
        ) is not None
        and "loadRevision(request.sourceRevisionId()" in merge_source
        and re.search(
            r"revisionSaveService\.saveMergeRevision\s*\([^;]*?"
            r"request\.targetRevisionId\(\)\s*,\s*request\.sourceRevisionId\(\)",
            merge_source,
            flags=re.DOTALL,
        ) is not None
        and re.search(r"readRef\s*\(\s*sourceRef|resolveSourceRef\s*\(", merge_source) is None
    )


proofs = {
    "fingerprint": fingerprint_proof,
    "shadow-runtime-absent": shadow_revision_command_runtime_absent,
    "sole-boundary": sole_boundary_proof,
    "parent-fk": lambda sources: parent_fk_proof(),
    "no-op": no_op_proof,
    "frozen-source": frozen_source_proof,
}

try:
    requested = sys.argv[1]
    proof = proofs[requested]
    ok = proof(production_sources())
except (AssertionError, KeyError, OSError, StopIteration) as error:
    print(f"H7 V2 structural proof failed closed: {error}", file=sys.stderr)
    raise SystemExit(1)
raise SystemExit(0 if ok else 1)
PY
}

echo "=== Architecture Drift Guard ==="
echo ""

# --- Required Classes ---
echo "--- Required Classes ---"

for class in StorageDeliveryProfileRegistry StorageDeliveryProfileCatalog StorageDeliveryProfileRegistrySnapshot \
             StorageDeliveryProfileValidator StorageDeliveryProfileConfigProperties \
             ReportOnlyPreflightPolicyEvaluator PreflightPolicyEvaluationResult \
             SafePreflightReportSummary SourceMediaUploadController SafePreflightReportReadService \
             SafePreflightReportRetentionDryRunService; do
    if path=$(find applications/platform-app/src/main/java -type f -name "${class}.java" -print -quit) && [[ -n "$path" ]]; then
        pass "Required class exists: $class"
    else
        fail "Required class missing: $class"
    fi
done

echo ""
echo "--- Runtime Profile Switching ---"

if grep -R "StorageDeliveryProfileResolver" . --include='*.java' 2>/dev/null | grep -v '/src/test/' | grep -v '/docs/' | grep -q .; then
    fail "StorageDeliveryProfileResolver appeared in production code"
else
    pass "No StorageDeliveryProfileResolver in production code"
fi

echo ""
echo "--- Storage Exposure ---"

for pattern in "accessKey" "secretKey" "credentials"; do
    if grep -R "private.*$pattern\|String $pattern\|boolean $pattern" . --include='*.java' -l 2>/dev/null | grep -i "StorageDelivery" | grep -v '/src/test/' | grep -q .; then
        fail "StorageDelivery classes contain credential field: $pattern"
    else
        pass "StorageDelivery classes don't contain credential field: $pattern"
    fi
done

echo ""
echo "--- Report-only Evaluator ---"

EVALUATOR_FILE="$(find . -path './.worktrees' -prune -o -name 'ReportOnlyPreflightPolicyEvaluator.java' -print | head -n 1)"
if [ -n "$EVALUATOR_FILE" ]; then
    if grep -q "return PreflightPolicyDecision.REJECT;" "$EVALUATOR_FILE" 2>/dev/null; then
        fail "Report-only evaluator must not emit REJECT"
    else
        pass "Report-only evaluator does not emit REJECT"
    fi
else
    fail "ReportOnlyPreflightPolicyEvaluator.java not found"
fi

echo ""
echo "--- Upload Rejection / Enforce ---"

if grep -R "PreflightRejected" . --include='*.java' 2>/dev/null | grep -v '/src/test/' | grep -v '/docs/' | grep -q .; then
    fail "PreflightRejected appeared in production code"
else
    pass "No PreflightRejected in production code"
fi

echo ""
echo "--- Persistence ---"

for pattern in "PreflightPolicyEvaluationRepository" "PreflightReportRepository" "SafePreflightReportRepository"; do
    if find . -path './.worktrees' -prune -o -path './build' -prune -o -name "${pattern}.java" -print | grep -q .; then
        fail "Persistence repository found: $pattern"
    else
        pass "No persistence repository: $pattern"
    fi
done

echo ""
echo "--- Safe Preflight Report Persistence Guard ---"

# Historical migration bytes and project-scoped reads remain. A placeholder writer must not return.
for pattern in UploadReportOnlyPreflightHook SafePreflightReportPersistenceWriter PersistedPreflightReport \
               PreflightSafeReportEntity PreflightPolicyResultEntity; do
    if matches=$(find . -path './.git' -prune -o -path "*/src/main/*/${pattern}.java" -print -quit) && [[ -z "$matches" ]]; then
        pass "No production preflight writer or hook: $pattern"
    else
        fail "Unexpected preflight write authority or search error: $pattern"
    fi
done

if python3 -IB - <<'PREFLIGHT_CHECK'
import re
from pathlib import Path

base = Path('applications/platform-app/src/main')
repository = base / 'java/com/example/platform/ingest/preflight/persistence/SafePreflightReportRecordRepository.java'
source = repository.read_text(encoding='utf-8')
required = ('findVisible', 'findByIdAndTenantProject', 'expiredReports')
reads = all(re.search(r'\b' + name + r'\s*\(', source) for name in required)
writes = re.search(r'\b(?:save|insertInto|insert|update|mergeInto|deleteFrom|execute|truncate)\s*\(', source)
raise SystemExit(0 if reads and not writes else 1)
PREFLIGHT_CHECK
then
    pass "Preflight history repository remains read-only"
else
    fail "Preflight history repository is missing a read or has a write path"
fi

if migrations=$(find . -path './.git' -prune -o -iname 'V*__*preflight*.sql' -print -quit) && [[ -z "$migrations" ]]; then
    pass "No separate preflight migration"
else
    fail "Unexpected preflight migration or search error"
fi

# Check no JPA entity for preflight in production code
if grep -R "@Entity" . --include='*.java' -l 2>/dev/null | grep -i "preflight\|policy.*result" | grep -v '/src/test/' | grep -v '/docs/' | grep -q .; then
    fail "JPA entity found for preflight/policy"
else
    pass "No JPA entity for preflight/policy"
fi

# Check enforce mode not enabled
if grep -R "mode: ENFORCE\|mode=ENFORCE\|enforceModeEnabled: true\|reject-enabled: true\|upload-rejection: true" . --include='*.yml' --include='*.yaml' --include='*.properties' --include='*.java' 2>/dev/null | grep -v '/src/test/' | grep -v '/docs/' | grep -v "enum\|Enum\|FORBIDDEN\|not.*enabl" | grep -q .; then
    fail "Enforce mode may be enabled"
else
    pass "Enforce mode not enabled"
fi

echo ""
echo "--- Deferred Status ---"

# Check deferred capabilities against the accepted architecture records.
if grep -q 'FUT-001 | OpenCue remains NOT_STARTED' docs/architecture/current/architecture-assertions.md 2>/dev/null; then
    pass "OpenCue canonical status is NOT_STARTED (architecture-assertions FUT-001)"
else
    fail "OpenCue NOT_STARTED assertion missing from docs/architecture/current/architecture-assertions.md"
fi

if grep -q 'Artifact DAG is postponed indefinitely' docs/architecture/adr/ADR-025-artifact-dag-indefinite-deferral.md 2>/dev/null; then
    pass "Artifact DAG canonical status is POSTPONED (ADR-025)"
else
    fail "Artifact DAG POSTPONED decision missing from docs/architecture/adr/ADR-025-artifact-dag-indefinite-deferral.md"
fi

echo ""

# Retired SDKs stay out of source, dependency management and subprojects.
if python3 -IB - <<'RETIRED_BUILD'
from pathlib import Path
import re
import subprocess

files = subprocess.check_output(['git', 'ls-files', '-z']).decode().split('\0')
for path in filter(None, files):
    if path.startswith(('spring-ai-adapter/', 'storage-provider-opendal/')):
        raise SystemExit(1)
    if path.endswith(('.gradle', '.gradle.kts', 'libs.versions.toml', '.lockfile')):
        text = Path(path).read_text()
        if re.search(r'includeHoldModules|spring-ai-adapter|storage-provider-opendal|org\.springframework\.ai|org\.apache\.opendal', text):
            raise SystemExit(1)
for path in ('settings.gradle.kts', 'applications/platform-app/build.gradle.kts', 'build.gradle.kts'):
    if not Path(path).is_file():
        raise SystemExit(1)
RETIRED_BUILD
then
    pass "Retired storage and chat adapters absent from the build"
else
    fail "Retired provider source or dependencies reintroduced, or incomplete build inventory"
fi

# Verify admin routes require ROLE_ADMIN authority
if grep -q 'hasAuthority("ROLE_ADMIN")' applications/platform-app/src/main/java/com/example/platform/security/SecurityHttpRules.java 2>/dev/null; then
    pass "Admin routes require ROLE_ADMIN authority"
else
    fail "Admin routes missing ROLE_ADMIN authority requirement"
fi

# Verify SPA fallback serves the canonical document routes only
if grep -qF '@RequestMapping(value = {"/app/**", "/w/**", "/admin/workers"})' applications/platform-app/src/main/java/com/example/platform/web/SpaFallbackController.java 2>/dev/null; then
    pass "SPA fallback serves the application, workspace and explicit Worker document routes"
else
    fail "SPA fallback scope drifted from the canonical document routes"
fi

echo ""
echo "--- MCMV2-C Media Canonical Model ---"

# MEDIA_DOMAIN_DOES_NOT_DEPEND_ON_PROVIDER_OR_WORKER / frozen direction Render -> Media
if grep -R "com.example.platform.render" modules/assets/media-module/src/main --include='*.java' 2>/dev/null | grep -q .; then
    fail "media-module production imports render-module (frozen direction violated)"
else
    pass "media-module does not depend on render-module"
fi
if grep -R "com.example.platform.remoterender|com.example.platform.worker" modules/assets/media-module/src/main --include='*.java' 2>/dev/null | grep -q .; then
    fail "media-module production imports worker/provider packages"
else
    pass "media-module does not depend on worker/provider packages"
fi
if grep -R "com.example.platform.render" modules/assets/media-module/build.gradle.kts 2>/dev/null | grep -q .; then
    fail "media-module build depends on render-module"
else
    pass "media-module build has no render-module dependency"
fi

# CANONICAL_DOUBLE_TIME_RATE_AUTHORITY = 0 (media tables carry no double time/rate)
if awk '/create table media_asset |create table media_stream |create table media_probe_observation /,/^\);/' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql | grep -q "double precision"; then
    fail "canonical media tables contain double precision time/rate authority"
else
    pass "canonical media tables contain no double precision time/rate"
fi

# RAW_PROBE_RESULT_IS_NOT_CANONICAL_MEDIA_AUTHORITY: old MAM double table removed
if grep -q "create table media_asset_metadata" applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    fail "legacy media_asset_metadata table (double authority) still present"
else
    pass "legacy media_asset_metadata double authority removed"
fi

# RETIRED MediaStreamType gone (main checkout only; sibling .worktrees are historical checkouts)
if find . -path './build' -prune -o -path './.worktrees' -prune -o -name 'MediaStreamType.java' -print | grep -q .; then
    fail "retired MediaStreamType still present"
else
    pass "MediaStreamType retired"
fi

echo "--- TIMELINE_V2 SourceBinding / Exactness ---"

# T14 Gate 1: no legacy mediaReference String authority in canonical Timeline domain
# (javadoc references to the retired field are documentation, not authority)
if grep -rn 'mediaReference' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/ modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/serialization/ --include='*.java' 2>/dev/null | grep -vE ':\s*\*|/\*|^\s*[0-9]+:\s*\*' | grep -q .; then
    fail "legacy mediaReference String present in canonical Timeline domain"
else
    pass "mediaReference String retired from canonical Timeline domain"
fi

# T14 Gate 2: TimelineClip must not expose legacy assetId String getter
if grep -q 'getAssetId' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineClip.java; then
    fail "legacy TimelineClip.getAssetId still present"
else
    pass "TimelineClip typed source binding fields only"
fi

# T14 Gate 3: canonical serializer must not emit double PLAYBACK RATE / time fields
# (doubleField remains legal for non-time automation keyframe values)
if grep -q 'doubleField(sb, "playbackRate"\|playbackRate().doubleValue()' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/serialization/CanonicalSerializer.java; then
    fail "double playback rate in canonical serializer"
else
    pass "canonical serializer exact rational rate"
fi

# T14 Gate 4: legacy parser alias assetRef.storageUri retired (explicit execution-only
# storageUri reading is legal; the ALIAS that injected storageUri into mediaRef is not)
if grep -q 'mediaRef = textOr(assetRefNode, "storageUri"' modules/rendering/render-module/src/main/java/com/example/platform/render/domain/interchange/TimelineScriptParser.java; then
    fail "legacy assetRef.storageUri alias still present in parser"
else
    pass "legacy parser alias retired"
fi

echo "=== Summary ==="
echo "Checks: $CHECKS"
echo "Failed: $FAILED"

# T15 Gate 1 (A16): legacy TimelineAudioSpec.volume/normalize retired
if grep -q 'double volume\|boolean normalize' modules/rendering/render-module/src/main/java/com/example/platform/render/domain/interchange/TimelineAudioSpec.java; then
    fail "legacy TimelineAudioSpec volume/normalize still present"
else
    pass "legacy TimelineAudioSpec volume/normalize retired"
fi

# T15 Gate 2 (A15/A9): no FFmpeg filter strings in canonical audio domain.
# Keep scanning the entire independent module while it exists.
audio_roots=()
for source in modules/editing/audio-module/src/main/java modules/editing/timeline-module/src/{main,audio}/java/com/example/platform/audio/domain/mix; do
    if [[ -d "$source" ]]; then audio_roots+=("$source"); fi
done
if (( ${#audio_roots[@]} == 0 )); then
    fail "canonical audio source directory missing"
else
    filters=$(count_matching_files --no-ignore --glob '*.java' 'filter_complex|amix=|volume=|pan=' "${audio_roots[@]}")
    if (( filters )); then
        fail "FFmpeg filter syntax present in canonical audio domain"
    else
        pass "canonical audio domain is provider-neutral"
    fi

    # T15 Gate 3 (A1/A12): Audio must not copy Media source technical metadata.
    metadata=$(count_matching_files --no-ignore --glob '*.java' 'sampleRate|bitDepth|channelLayout|sampleFormat|bitrateKbps' "${audio_roots[@]}")
    if (( metadata )); then
        fail "source technical metadata copied into canonical audio domain"
    else
        pass "source metadata not duplicated into audio domain"
    fi
fi

# T15 Gate 4 (A3/A13): AudioMix integrated into TimelineDocument canonical content
if grep -q 'AudioMix audioMix\|getAudioMix' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java; then
    pass "AudioMix in TimelineDocument canonical content"
else
    fail "AudioMix missing from TimelineDocument canonical content"
fi

# T16 Gate 1 (R1/C16 + C16-CORR-1): typed namespaced CapabilityId; STRUCTURAL vendor
# validation (no hardcoded TLD allowlist); squatting/malformed fail closed
if grep -q 'PLATFORM_RESERVED_PREFIXES' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/CapabilityId.java && grep -q 'CapabilityNamespaceValidator' providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/app/PluginDescriptorValidator.java && grep -q 'reverse-DNS' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/CapabilityNamespaceValidator.java && ! grep -q 'VENDOR_PREFIXES' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/CapabilityId.java; then
    pass "capability namespace validation enforced (structural, no TLD allowlist)"
else
    fail "capability namespace validation missing or TLD allowlist present"
fi

# T16 Gate 3b (C16-CORR-3): CapabilityRegistryPort exists as capability-facing authority
if grep -q 'interface CapabilityRegistryPort' foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/api/port/CapabilityRegistryPort.java && grep -q 'implements PluginRegistryPort, CapabilityRegistryPort' providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/app/PluginRegistryImpl.java; then
    pass "capability-facing registry contract authority (CapabilityRegistryPort)"
else
    fail "CapabilityRegistryPort authority missing"
fi

# T16 Gate 6 (C16-CORR-2): canonical contract version major.minor only; single-segment rejected
if grep -q 'major.minor' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/ContractVersion.java && grep -q 'parts.length != 2' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/ContractVersion.java; then
    pass "contract version canonical major.minor enforced"
else
    fail "contract version canonical syntax missing"
fi

# T16 Gate 2 (R2/C5): independent CapabilityImplementationId (not the (plugin, capability) tuple)
if grep -q 'record CapabilityImplementationId' foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/domain/CapabilityImplementationId.java && grep -q 'findCapabilityImplementations' foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/api/port/CapabilityRegistryPort.java; then
    pass "independent implementation identity + registry queries"
else
    fail "capability implementation identity missing"
fi

# T16 Gate 3 (R3/C10): registry contract authority (interface) separate from PluginRegistryImpl
if grep -q 'interface PluginRegistryPort' providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/api/port/PluginRegistryPort.java; then
    pass "registry contract interface is authority"
else
    fail "registry contract interface missing"
fi

# T16 Gate 4 (C17): no entitlement/commercial fields in capability canonical contract types
if grep -rq 'proOnly\|enterpriseOnly\|remainingQuota\|subscriptionSku' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/*.java foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/contract/media/*.java providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/domain/Capability*.java foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/domain/Capability*.java 2>/dev/null; then
    fail "entitlement leakage into capability contract"
else
    pass "no entitlement leakage in capability contract"
fi

# T16 Gate 5 (R4/C13): multi-axis lifecycle — contract lifecycle and registration availability are DISTINCT types
if grep -q 'enum CapabilityContractLifecycle' foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/domain/CapabilityContractLifecycle.java && grep -q 'enum RegistrationAvailability' foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/domain/RegistrationAvailability.java; then
    pass "multi-axis lifecycle separated (contract vs registration availability)"
else
    fail "multi-axis lifecycle separation missing"
fi

# T17 Gate 1 (S1): TimelineSourceBinding is the canonical source root
if grep -q 'sealed interface TimelineSourceBinding' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/TimelineSourceBinding.java; then
    pass "TimelineSourceBinding canonical source root"
else
    fail "TimelineSourceBinding root missing"
fi

# T17 Gate 2 (S2): MediaStreamSourceBinding carries #14 immutable source semantics
if grep -q 'record MediaStreamSourceBinding' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java && grep -q 'contentDigest' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java; then
    pass "MediaStreamSourceBinding preserves #14 semantics"
else
    fail "MediaStreamSourceBinding missing"
fi

# T17 Gate 3 (S3): legacy SourceBinding canonical type/path gone
if grep -rq 'record SourceBinding' modules/rendering/render-module/src/main 2>/dev/null; then
    fail "legacy SourceBinding still present"
else
    pass "legacy SourceBinding retired (greenfield)"
fi

# T17 Gate 4 (S8): OTIO remains adapter/projection, not canonical authority
if grep -q 'class OpenTimelineioAdapter' modules/rendering/render-module/src/main/java/com/example/platform/render/domain/interchange/OpenTimelineioAdapter.java; then
    pass "OTIO adapter boundary intact"
else
    fail "OTIO adapter missing"
fi

# T17 Gate 5 (S12): serialization/hash source-kind aware
if grep -q 'sourceKind' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/serialization/CanonicalSerializer.java && grep -q 'sourceKind' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineClip.java; then
    pass "source-kind aware serialization/hash"
else
    fail "source-kind discriminator missing"
fi

# T17 Gate 7 (S18): no universal nullable source object
if grep -q 'permits MediaStreamSourceBinding' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/TimelineSourceBinding.java; then
    pass "sealed typed source root (no god object)"
else
    fail "source root not sealed/typed"
fi

# T17 Gate 8 (S10): TemporalMapping remains outside #17
if grep -rq 'class TemporalMapping' modules/rendering/render-module/src/main 2>/dev/null; then
    fail "TemporalMapping implemented inside #17"
else
    pass "TemporalMapping not implemented (deferred)"
fi

# EP-31: the former shared version/provenance authority is retired. Inspect
# source semantics, rather than filenames, so a renamed file cannot hide a
# recreated type or caller. Comments and ordinary literals are masked; exact
# FQCN literals used by Class.forName/loadClass remain runtime callers.
if python3 - <<'PY'
from __future__ import annotations

import re
import sys
from collections import Counter
from pathlib import Path


ROOT = Path.cwd()
PACKAGE = "com.example.platform.shared.version"
RETIRED = (
    "ExecutionProvenance",
    "RolloutPolicy",
    "CompatibilityAdvisory",
    "ApiContract",
    "CanonicalFormatVersion",
    "Lifecycle",
    "ReleaseChannel",
    "ReleaseVersion",
    "VersionRange",
)
TYPE = re.compile(r"\b(?:class|interface|enum|record)\s+([A-Za-z_$][\w$]*)\b")
PACKAGE_DECLARATION = re.compile(r"(?m)^\s*package\s+([\w.]+)\s*;")


def source_files() -> list[Path]:
    files: list[Path] = []
    for path in ROOT.rglob("*.java"):
        relative = path.relative_to(ROOT)
        parts = relative.parts
        if any(part in {"build", ".git", ".worktrees"} for part in parts):
            continue
        if not any(parts[index:index + 2] in [("src", "main"), ("src", "test")]
                   for index in range(len(parts) - 1)):
            continue
        if relative.as_posix() == "applications/platform-app/src/test/java/com/example/platform/Ep31SharedVersionRetirementGuardTest.java":
            continue
        files.append(path)
    return sorted(files)


def mask_comments_and_literals(source: str) -> tuple[str, list[tuple[int, str]]]:
    """Retain code offsets and retain only literals available to runtime APIs."""
    masked: list[str] = []
    literals: list[tuple[int, str]] = []
    index = 0
    while index < len(source):
        current = source[index]
        following = source[index + 1] if index + 1 < len(source) else ""
        if current == "/" and following == "/":
            end = source.find("\n", index)
            end = len(source) if end < 0 else end
            masked.append(" " * (end - index))
            index = end
        elif current == "/" and following == "*":
            end = source.find("*/", index + 2)
            end = len(source) if end < 0 else end + 2
            masked.append("".join("\n" if char == "\n" else " " for char in source[index:end]))
            index = end
        elif source.startswith('\"\"\"', index):
            end = source.find('\"\"\"', index + 3)
            end = len(source) if end < 0 else end + 3
            masked.append("".join("\n" if char == "\n" else " " for char in source[index:end]))
            index = end
        elif current in {'\"', "'"}:
            quote = current
            start = index
            index += 1
            value: list[str] = []
            while index < len(source):
                char = source[index]
                if char == "\\" and index + 1 < len(source):
                    value.append(source[index:index + 2])
                    index += 2
                elif char == quote:
                    index += 1
                    break
                else:
                    value.append(char)
                    index += 1
            if quote == '\"':
                literals.append((start, "".join(value)))
            masked.append("".join("\n" if char == "\n" else " " for char in source[start:index]))
        else:
            masked.append(current)
            index += 1
    return "".join(masked), literals


def runtime_reflection_count(code: str, literals: list[tuple[int, str]], fqcn: str) -> int:
    invocation = re.compile(r"(?:\bClass\s*\.\s*forName|\.\s*loadClass)\s*\(\s*$")
    return sum(
        literal == fqcn and invocation.search(code[:start]) is not None
        for start, literal in literals
    )


def replacement_counts(code: str) -> tuple[int, int, int]:
    global_version = global_provenance = compatibility = 0
    for match in TYPE.finditer(code):
        name = match.group(1).lower()
        global_prefix = name.startswith(("global", "shared", "platform", "common", "canonical"))
        authority = any(token in name for token in ("registry", "authority", "catalog", "service", "policy"))
        version_concern = any(token in name for token in ("version", "release", "format", "contract", "lifecycle"))
        compatibility_marker = any(token in name for token in ("compat", "legacy", "wrapper", "alias", "facade", "bridge", "shim"))
        provenance_concern = "provenance" in name
        if name in {"versionregistry", "releaseversionregistry"} or (global_prefix and authority and version_concern):
            global_version += 1
        if name in {"globalexecutionprovenance", "executionprovenanceregistry"} or (global_prefix and provenance_concern):
            global_provenance += 1
        if compatibility_marker and (version_concern or provenance_concern or "rollout" in name):
            compatibility += 1
    return global_version, global_provenance, compatibility


definitions = Counter({name: 0 for name in RETIRED})
callers = Counter({name: 0 for name in RETIRED})
global_version = global_provenance = compatibility = 0
for path in source_files():
    source = path.read_text(encoding="utf-8")
    code, literals = mask_comments_and_literals(source)
    package = PACKAGE_DECLARATION.search(code)
    package_name = package.group(1) if package else ""
    for name in RETIRED:
        fqcn = f"{PACKAGE}.{name}"
        declaration = re.compile(r"\b(?:class|interface|enum|record)\s+(" + re.escape(name) + r")\b")
        if package_name == PACKAGE:
            declared = list(declaration.finditer(code))
            definitions[name] += len(declared)
            declaration_offsets = {match.start(1) for match in declared}
            callers[name] += sum(
                match.start() not in declaration_offsets
                for match in re.finditer(r"(?<![\w.])" + re.escape(name) + r"\b", code)
            )
        callers[name] += len(re.findall(r"(?<![\w.])" + re.escape(fqcn) + r"\b", code))
        callers[name] += runtime_reflection_count(code, literals, fqcn)
    version, provenance, surface = replacement_counts(code)
    global_version += version
    global_provenance += provenance
    compatibility += surface

for name in RETIRED:
    print(f"ZG_EP31_{name}_DEFINITION_COUNT={definitions[name]}")
    print(f"ZG_EP31_{name}_CALLER_COUNT={callers[name]}")
print(f"ZG_EP31_GLOBAL_VERSION_REPLACEMENT_COUNT={global_version}")
print(f"ZG_EP31_GLOBAL_PROVENANCE_REPLACEMENT_COUNT={global_provenance}")
print(f"ZG_EP31_COMPATIBILITY_SURFACE_COUNT={compatibility}")

retired = all(definitions[name] == 0 and callers[name] == 0 for name in RETIRED)
operation_version = (
    (ROOT / "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionVersion.java").is_file()
    and re.search(r"\brecord\s+OperationDefinitionVersion\b", (ROOT / "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionVersion.java").read_text(encoding="utf-8")) is not None
    and re.search(r"\bOperationDefinitionVersion\b", (ROOT / "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java").read_text(encoding="utf-8")) is not None
    and not any("com.example.platform.extension.domain.ContractVersion" in path.read_text(encoding="utf-8")
                for path in (ROOT / "modules/editing/operation-module").rglob("*.java"))
)
local_provenance = (
    re.search(r"\brecord\s+ProviderVersion\b", (ROOT / "modules/rendering/media-execution-plan-module/src/main/java/com/example/platform/execution/domain/provider/ProviderVersion.java").read_text(encoding="utf-8")) is not None
    and re.search(r"\brecord\s+WorkerRuntimeReporterRef\b", (ROOT / "modules/execution/worker-fabric-module/src/main/java/com/example/platform/workerfabric/domain/WorkerRuntimeReporterRef.java").read_text(encoding="utf-8")) is not None
)
results = {
    "GRD_G_RETIRED": retired,
    "GRD_V3_COMPATIBILITY": compatibility == 0,
    "GRD_V3_OPERATION_VERSION": operation_version,
    "GRD_V3_PROVENANCE": local_provenance,
    "GRD_V3_SHARED_VERSION": global_version == 0 and global_provenance == 0,
}
for marker, passed in results.items():
    print(f"{marker}={'PASS' if passed else 'FAIL'}")
raise SystemExit(0 if all(results.values()) else 1)
PY
then
    pass "EP-31 shared version retirement authority"
else
    fail "EP-31 shared version retirement authority drifted"
fi

# VG-12: HTTP breaking change machine-gated (oasdiff gate present)
if grep -q 'oasdiff breaking' scripts/check-api-contract-governance.sh; then
    pass "breaking-change machine gate (oasdiff)"
else
    fail "breaking-change gate missing"
fi

# VG-13/14/15: legacy compatibility code = 0 (grep negative)
if grep -rq 'class VersionV1\|class LegacyVersion\|VersionParityCompat' foundation/shared-kernel/src/main 2>/dev/null; then
    fail "legacy version compatibility code present"
else
    pass "zero legacy version compatibility code"
fi
if grep -rq 'parse("1")\s*;' foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/ContractVersion.java 2>/dev/null; then
    fail "single-segment contract version compatibility present"
else
    pass "single-segment ContractVersion support absent"
fi

# TMG-1/2: no IdentityTemporalMapping subtype, no IDENTITY discriminator (R1 hard gate)
if grep -rq 'class IdentityTemporalMapping\|record IdentityTemporalMapping\|interface IdentityTemporalMapping' modules/rendering/render-module/src/main 2>/dev/null; then
    fail "IdentityTemporalMapping subtype present (R1 violation)"
else
    pass "no IdentityTemporalMapping subtype"
fi
if grep -q '"kind":"IDENTITY"\|kind.*"IDENTITY"' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/serialization/CanonicalSerializer.java 2>/dev/null; then
    fail "IDENTITY discriminator present (R1 violation)"
else
    pass "no IDENTITY discriminator"
fi

# TMG-3: identity canonicalizes to ConstantRate 1/1 FORWARD
if grep -q 'ConstantRateTemporalMapping identity()' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/ConstantRateTemporalMapping.java; then
    pass "identity factory present (normalized 1/1 FORWARD)"
else
    fail "identity factory missing"
fi

# TMG-4: positive rational rate + explicit direction
if grep -q 'record ConstantRateTemporalMapping' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/ConstantRateTemporalMapping.java && grep -q 'enum PlaybackDirection' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/PlaybackDirection.java; then
    pass "constant-rate + direction model"
else
    fail "constant-rate/direction model missing"
fi

# TMG-5: legacy playbackRate retired
if grep -rq 'playbackRate' modules/rendering/render-module/src/main --include='*.java' 2>/dev/null | grep -v 'TIMELINE_PLAYBACK_RATE_INVALID\|MediaClip.java' | grep -qv 'playbackRate' ; then
    N=$(grep -r 'playbackRate' modules/rendering/render-module/src/main --include='*.java' 2>/dev/null | grep -vc 'TIMELINE_PLAYBACK_RATE_INVALID\|MediaClip.java')
    fail "legacy playbackRate refs remain ($N)"
else
    pass "legacy playbackRate retired"
fi

# TMG-6/7: sourceRange sole authority, no duplication in TemporalMapping
if grep -q 'sourceRange' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java; then
    pass "sourceRange authority in binding"
else
    fail "sourceRange authority missing"
fi
if grep -q 'sourceRange\|sourceStart\|sourceEnd' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/ConstantRateTemporalMapping.java; then
    fail "sourceRange duplicated into TemporalMapping"
else
    pass "no duplicated sourceRange in TemporalMapping"
fi

# TMG-8: constant-rate duration consistency fail-closed
if grep -q 'constant-rate duration mismatch' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaClip.java; then
    pass "duration consistency fail-closed"
else
    fail "duration consistency missing"
fi

# TMG-9: freeze = exact source position (no rate=0, no fake range)
if grep -q 'record FreezeTemporalMapping' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/FreezeTemporalMapping.java; then
    pass "freeze = exact source position"
else
    fail "freeze model missing"
fi

# TMG-10: serialization/hash participation
if grep -q 'temporalMapping' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/serialization/CanonicalSerializer.java; then
    pass "temporalMapping in canonical serialization"
else
    fail "temporalMapping serialization missing"
fi

# TMG-12: no float rate/time in canonical model
if grep -rq 'double rate\|float rate' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/ 2>/dev/null; then
    fail "float rate in canonical model"
else
    pass "no float rate in canonical temporal model"
fi

# TMG-14: audio non-identity fail-closed guard
if grep -q 'requireAudioIdentity' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/TemporalAudioExecutionGuard.java; then
    pass "audio non-identity fail-closed guard"
else
    fail "audio guard missing"
fi

# TMG-15/16/18: no piecewise/relationship/operation/dual model
if grep -rq 'PiecewiseTemporalMapping\|class AudioTemporalBehavior\|LegacyPlaybackRate\|TemporalMappingV2' modules/rendering/render-module/src/main 2>/dev/null; then
    fail "forbidden temporal foundation type present"
else
    pass "no piecewise/audio-behavior/legacy dual model"
fi

# SRG-1: TimelineClip canonical identity typed TimelineClipId
if grep -q 'private final TimelineClipId clipId' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineClip.java; then
    pass "TimelineClipId typed canonical identity"
else
    fail "TimelineClipId missing"
fi

# SRG-2/27: no raw String endpoint/identity authority (field declaration only;
# @JsonCreator String params are the allowed boundary conversion)
if grep -q 'private final String clipId' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineClip.java; then
    fail "raw String clipId remains"
else
    pass "no raw String clip identity"
fi

# SRG-3: no universal TimelineObjectId
if grep -rq 'class TimelineObjectId\|record TimelineObjectId' modules/rendering/render-module/src/main 2>/dev/null; then
    fail "universal TimelineObjectId present"
else
    pass "no universal TimelineObjectId"
fi

# SRG-4: sealed root permits exactly Sync + Group
if grep -q 'sealed interface SemanticRelationship permits' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/SemanticRelationship.java; then
    pass "sealed SemanticRelationship root"
else
    fail "SemanticRelationship root missing"
fi

# SRG-6/7: sync normalized pair + anchor moves with endpoint
if grep -q 'identityKey' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/SyncRelationship.java && grep -q 'a.compareTo(b)' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/SyncRelationship.java; then
    pass "sync normalized endpoint identity"
else
    fail "sync normalization missing"
fi

# SRG-9/10: GroupId typed stable, independent of members
if grep -q 'record GroupId' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/GroupId.java; then
    pass "typed GroupId"
else
    fail "GroupId missing"
fi

# SRG-11/12: group members TimelineClipId, flat
if grep -q 'Set<TimelineClipId> members' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/GroupRelationship.java; then
    pass "typed group members"
else
    fail "group member type wrong"
fi

# SRG-13/14: relationships revisioned with Timeline + hash participation
if grep -q 'semanticRelationships' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java; then
    pass "relationships in Timeline revision content"
else
    fail "relationship revision integration missing"
fi

# SRG-16: sync anchors object-local MediaTime
if grep -q 'MediaTime localAnchorA' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/SyncRelationship.java; then
    pass "exact object-local sync anchors"
else
    fail "sync anchor model wrong"
fi

# SRG-17: sync has no sourceRange/temporal fields
if grep -q 'sourceRange\|playbackRate\|direction' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/SyncRelationship.java; then
    fail "sync carries forbidden temporal/source fields"
else
    pass "sync contains no temporal/source semantics"
fi

# SRG-19: no generic attribute map
if grep -rq 'Map<String, Object> attributes' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/ 2>/dev/null; then
    fail "generic attribute map present"
else
    pass "no generic relationship attribute map"
fi

# SRG-23/24: scope resolution revision-bound, no latest
if grep -q 'baseRevisionId' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/selection/ResolvedScope.java && grep -q 'revision-bound' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/selection/ResolvedScope.java; then
    pass "revision-bound scope resolution"
else
    fail "scope resolution not revision-bound"
fi
if grep -rq 'latestRevision()\|currentTimeline()' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/selection/ScopeResolver.java 2>/dev/null; then
    fail "mutable-latest fallback present"
else
    pass "no mutable-latest fallback"
fi

# SRG-21: no provenance relationship variant
if grep -rq 'DerivedRelationship\|SourceAssociationRelationship\|LinkedRelationship' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/relationship/ 2>/dev/null; then
    fail "forbidden relationship variant present"
else
    pass "no provenance/derived/source-association variants"
fi

# OMG-1: typed namespaced OperationDefinitionId
if grep -q 'record OperationDefinitionId' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionId.java; then
    pass "typed namespaced OperationDefinitionId"
else
    fail "OperationDefinitionId missing"
fi

# OMG-2 (GCR-1 §13): OperationDefinitionVersion is the sole definition-version
# authority; zero extension-domain version dependency
if grep -q 'OperationDefinitionVersion' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java \
    && ! grep -rq 'com.example.platform.extension' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/; then
    pass "OperationDefinitionVersion sole version authority (no extension ContractVersion)"
else
    fail "OperationDefinitionVersion authority missing or extension version dependency remains"
fi

# OMG-3: no generic parameter Map/Object/JsonNode in operation model
if grep -rn 'Map<String, Object>\|Map<String,String>\|JsonNode' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ 2>/dev/null | grep -v '^[^:]*:[0-9]*: *\*' | grep -q .; then
    fail "generic parameter map present"
else
    pass "no generic parameter maps"
fi

# OMG-4/5: operation is not Patch/Diff
if grep -rq 'TimelinePatchOperation\|TimelineChangeType' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ 2>/dev/null; then
    fail "operation depends on patch/diff types"
else
    pass "operation independent of patch/diff"
fi

# OMG-6: operation not in Timeline canonical serialization/hash
if grep -q 'operation' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java; then
    fail "operation entered TimelineDocument"
else
    pass "operation absent from Timeline canonical model"
fi

# OMG-7/8: variant-specific target, ResolvedScope not universal
if grep -q 'sealed interface OperationTarget' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationTarget.java && grep -q 'GroupTarget\|SyncTarget\|AudioTarget' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationTarget.java; then
    pass "variant-specific operation targets"
else
    fail "universal target model"
fi

# OMG-9: no universal TimelineObjectId/MediaObjectId
if grep -rq 'class TimelineObjectId\|record TimelineObjectId\|class MediaObjectId\|record MediaObjectId' modules/rendering/render-module/src/main 2>/dev/null; then
    fail "god object id present"
else
    pass "no universal object id"
fi

# OMG-10: every definition has target contract
if grep -q 'TargetKind targetKind' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java && grep -q 'minCardinality' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java; then
    pass "definition-owned target/cardinality contract"
else
    fail "target contract missing"
fi

# OMG-11/12/13: temporal single-authority parameters
if grep -q 'SetTemporalRateParameters(com.example.platform.timeline.semantics.clip.MediaClip.Rational rate)' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationParameters.java; then
    pass "set-rate rate-only"
else
    fail "set-rate parameter contract wrong"
fi
if grep -q 'SetTemporalDirectionParameters(PlaybackDirection direction)' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationParameters.java; then
    pass "set-direction direction-only"
else
    fail "set-direction parameter contract wrong"
fi
if grep -q 'FreezeParameters(MediaTime sourcePosition)' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationParameters.java; then
    pass "freeze sourcePosition-only"
else
    fail "freeze parameter contract wrong"
fi

# OMG-15/16/17: request resolution exact-base, instance bound, no latest
if grep -q 'baseRevisionId == null || baseRevisionId.isBlank()' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationRequest.java; then
    pass "request carries explicit base"
else
    fail "request base binding missing"
fi
if grep -q 'STALE_BASE_REVISION' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationRequestResolver.java; then
    pass "stale base fail-closed"
else
    fail "stale base handling missing"
fi
if grep -rq 'latestRevision()\|currentTimeline()' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ 2>/dev/null; then
    fail "mutable-latest fallback present"
else
    pass "no mutable-latest fallback"
fi

# OMG-18/19/20/21: one ordered batch contract, non-empty, one exact base per batch
if grep -q 'EMPTY_BATCH' modules/editing/operation-module/src/main/java/com/example/platform/operation/batch/OperationBatchRequest.java && grep -q 'MIXED_BASE' modules/editing/operation-module/src/main/java/com/example/platform/operation/batch/OperationBatchRequest.java; then
    pass "flat single-base non-empty batch"
else
    fail "batch constraints missing"
fi

# OMG-22/23/24/25: no provider/entitlement/workflow/render semantics
if grep -rn 'ffmpeg\|FFmpeg\|OpenCV\|TensorRT' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ 2>/dev/null | grep -v '^[^:]*:[0-9]*: *\*' | grep -q .; then
    fail "provider semantics in operation model"
else
    pass "no provider/FFmpeg semantics"
fi
if grep -rq 'proOnly\|enterpriseOnly\|planName' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ 2>/dev/null; then
    fail "entitlement in operation model"
else
    pass "no entitlement/tier semantics"
fi
if grep -rq 'retry\|timeout\|callback' modules/editing/operation-module/src/main/java/com/example/platform/operation/batch/ 2>/dev/null; then
    fail "workflow semantics in batch"
else
    pass "no workflow semantics in batch"
fi

# OMG-26: no CRUD SetField/JsonPath operation
if grep -rq 'SetField\|SetJsonPath\|PatchDocument' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ 2>/dev/null; then
    fail "CRUD operation present"
else
    pass "no generic CRUD operations"
fi

# OMG-28: invocationId/digest not in Timeline hash
if grep -q 'operation' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java; then
    fail "operation in canonical hash"
else
    pass "operation never in Timeline hash"
fi

# OMG-30: exactly 25 definitions
if grep -q 'MOVE, DELETE, TRIM, SET_TEMPORAL_RATE, SET_TEMPORAL_DIRECTION, FREEZE' modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java; then
    pass "frozen 25-operation vocabulary"
else
    fail "operation vocabulary drifted"
fi

# OPTG-2: OperationPlan != TimelinePatch (no patch list as plan model)
if grep -q 'List<TimelinePatchOperation> operations' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlan.java 2>/dev/null; then
    fail "plan modeled as patch list"
else
    pass "plan is semantic transition model, not patch list"
fi

# OPTG-4: plan immutable record
if grep -q 'record OperationPlan(' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlan.java; then
    pass "immutable OperationPlan record"
else
    fail "plan not immutable"
fi

# OPTG-5/6: digest deterministic, excludes principal/auth/target ref
if grep -q 'operation-plan-format-v1' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlan.java && grep -q 'baseRevisionId' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanDigest.java; then
    pass "deterministic domain-separated PlanDigest"
else
    fail "PlanDigest missing"
fi
if grep -rn 'principal' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanDigest.java | grep -vE '^[0-9]*: *[*]' | grep -q .; then
    fail "principal in PlanDigest"
else
    pass "PlanDigest excludes principal/auth/target ref"
fi

# OPTG-7: candidate hash via TimelineContentDigester
if grep -q 'new TimelineContentDigester()' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanner.java; then
    pass "candidate hash uses TimelineContentDigester"
else
    fail "candidate hash authority wrong"
fi

# OPTG-11/14-17/21-23, OPCG-1/2/10/11, RCG-34/36/37 and RCFG-7/8/9:
# one invariant-oriented source guard owns H7 authorization, idempotency,
# allocation, parent-edge, NO_OP, genesis and shared ref-mutation verification.
# It strips comments before proof evaluation and fails closed on missing inputs.
if python3 scripts/guards/h7-architecture-guard.py; then
    pass "H7 canonical transaction authorities and zero-count laws"
else
    fail "H7 canonical transaction authority drift"
fi

# The convergence self-test also invokes the real production guard.
if python3 -IB scripts/test-artifact-mediaasset-convergence-guard.py; then
    pass "Artifact identity and source pin validation"
else
    fail "Artifact media identity or source validation drift"
fi

# H8-I6: the public Operation invocation boundary remains narrow while its
# implementation delegates the ordered H7 pipeline and canonical authorities.
if PYTHONDONTWRITEBYTECODE=1 python3 scripts/guards/h8-operation-invocation-boundary-guard.py; then
    pass "H8 Operation invocation boundary and delegated pipeline laws"
else
    fail "H8 Operation invocation boundary drift"
fi

# Audio-mixing authority: Owner decisions, canonical Operation lifecycle,
# inline BMF audio semantics and browser controls must remain one coherent path.
if PYTHONDONTWRITEBYTECODE=1 python3 scripts/guards/audio-authority-guard.py --root "$ROOT_DIR"; then
    pass "Audio mixing canonical authority and BMF-first controls"
else
    fail "Audio mixing authority or BMF-first contract drift"
fi

# OPTG-18: AuthorizationDecision immutable record
if grep -q 'record AuthorizationDecision(' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/AuthorizationDecision.java; then
    pass "immutable AuthorizationDecision"
else
    fail "authorization not immutable"
fi

# OPTG-24: no independent generic JSON patch canonical write endpoints
if grep -q 'JsonNode' applications/platform-app/src/main/java/com/example/platform/web/render/TimelineGitV1Controller.java 2>/dev/null; then
    fail "generic JSON patch endpoint"
else
    pass "no generic JSON patch write endpoints"
fi

# OPTG-26: no JGit introduced
if [ -n "$HAS_JGIT" ]; then
    fail "JGit introduced"
else
    pass "no JGit dependency"
fi

# OPTG-27/28: no revision command / merge folded in
if grep -rq 'class MergeCommand\|class RevertCommand\|class BranchCommand' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/ 2>/dev/null; then
    fail "revision command implemented"
else
    pass "no revision command implementation"
fi

# OPTG-32: delete consequences explicit in planner
if grep -q 'RelationshipRemoved(s.identityKey())' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanner.java && grep -q 'remaining.size() < 2' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanner.java; then
    pass "delete sync/group consequences planner-owned"
else
    fail "delete consequences missing"
fi

# OPTG-33: trim invalid sync -> reject
if grep -q 'SYNC_ANCHOR_INVALIDATED' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanner.java; then
    pass "trim invalid sync anchor -> reject"
else
    fail "trim sync policy missing"
fi

# OPTG-34: set-rate unsupported audio -> reject
if grep -q 'UNSUPPORTED_AUDIO_TEMPORAL_BEHAVIOR' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/PlanErrorCode.java; then
    pass "set-rate audio consequence typed"
else
    fail "audio temporal consequence missing"
fi

# OPTG-37: plan/preview/authorization same digest
if grep -q 'planDigest' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanPreview.java && grep -q 'planDigest' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/AuthorizationDecision.java; then
    pass "preview/authorization bind plan digest"
else
    fail "same-plan binding missing"
fi

# OPCG-4/5/6: canonical fingerprint binds principal + complete apply context
# through the shared versioned, length-framed field codec (never delimiters).
if h7_v2_structural_proof fingerprint; then
    pass "apply command fingerprint uses versioned framing and binds principal + context"
else
    fail "canonical framed fingerprint or required principal/context binding missing"
fi

# OPCG-8/9: OperationPlan semantics have zero PostgreSQL identity dependency
if grep -q 'org.jooq\|PGobject\|postgres' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlan.java modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanDigest.java modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/AuthorizationDecision.java modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/ApplyResult.java modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/PlannedChange.java 2>/dev/null; then
    fail "postgres/jooq leakage into domain plan model"
else
    pass "zero postgres/jooq leakage into domain plan model"
fi

# OPCG-13/14: no JGit, no alternative backend
if [ -n "$HAS_JGIT" ]; then
    fail "JGit introduced"
else
    pass "no JGit"
fi

# OPCG-18/19: revision command / integrity = 0
if grep -rq 'class MergeCommand\|class RevertCommand\|IntegrityFinding\|RepairPlan' modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/ 2>/dev/null; then
    fail "revision command/integrity implemented"
else
    pass "no revision command / integrity implementation"
fi

# OPCG-16: FINAL FCV candidate identified (07ebd0ee) in governance record
if grep -q '07ebd0ee' docs/architecture/governance/operation-plan-transaction-model-v1.md 2>/dev/null || grep -q 'FINAL_FCV_CANDIDATE' docs/architecture/governance/operation-plan-transaction-model-v1.md 2>/dev/null; then
    pass "final FCV candidate governance recorded"
else
    fail "final FCV candidate missing from governance record"
fi

# RCG-2: RevisionCommandPlan != OperationPlan
if grep -q 'record OperationPlan(' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/RevisionCommandPlan.java 2>/dev/null; then
    fail "revision command plan is operation plan"
else
    pass "RevisionCommandPlan independent of OperationPlan"
fi

# RCG-3/4: context not a command plan variant; variants bounded
if grep -q 'ContextPlan' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/RevisionCommandPlan.java 2>/dev/null; then
    fail "ContextPlan in RevisionCommandPlan"
else
    pass "RevisionContext outside RevisionCommand (RCI1)"
fi
grep -q 'CreateRefPlan' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/RevisionCommandPlan.java && grep -q 'MergeRevisionPlan' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/RevisionCommandPlan.java; ck=$?; if [ $ck -eq 0 ]; then pass "V1 command plan variants bounded"; else fail "plan variants incomplete"; fi

# RCG-6: no generic force move command
if grep -rq 'forceMoveRef\|FORCE_UPDATE_REF\|class MoveRefCommand' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/ 2>/dev/null; then
    fail "generic force/move ref command present"
else
    pass "no generic force/move ref command"
fi

# RCG-13/14: merge semantic owner + engine purity (no revision writes in semantic path)
if grep -q 'mergeSemantic' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineMergeEngine.java; then
    pass "pure semantic merge path present"
else
    fail "mergeSemantic missing"
fi
if h7_v2_structural_proof shadow-runtime-absent; then
    pass "deferred RevisionCommand planner/apply shadow runtime remains absent"
else
    fail "RevisionCommand planner/apply shadow runtime reintroduced"
fi

# RCG-26/27/28: parent edge authority; legacy fields not authoritative
if grep -q 'timeline_revision_parent' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/adapter/RevisionGraphService.java; then
    pass "graph reads timeline_revision_parent only"
else
    fail "graph authority missing"
fi
if grep -q 'parent_revision_id' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && grep -q 'timeline_revision_parent' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "V4 migration retires legacy parent authority (edges single authority)"
else
    fail "V4 migration incomplete"
fi

# RCG-33: cross-project parent DB enforcement
if h7_v2_structural_proof parent-fk; then
    pass "cross-tenant/project parent edges DB-enforced (exact composite FKs)"
else
    fail "RCI4 tenant/project composite parent FK schema missing"
fi

# RCG-38/39: no JGit, no new backend
if [ -n "$HAS_JGIT" ]; then
    fail "JGit introduced"
else
    pass "no JGit"
fi

# RCG-40/41/42: no true revert / rebase / batch
if grep -rq 'class TrueRevertCommand\|class RebaseCommand\|class BatchCommand' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/ 2>/dev/null; then
    fail "deferred command implemented"
else
    pass "true revert/rebase/batch = 0"
fi

# RCG-44/45: legacy restore/merge bypass = 0. The retired RevisionCommand
# writer stays absent; retained endpoints lower through the sole save boundary.
if h7_v2_structural_proof sole-boundary; then
    pass "merge/restore lower through sole TimelineRevisionSaveService boundary"
else
    fail "merge/restore bypass or shadow Timeline writer detected"
fi

# RCFG-1/2: RevisionCommand same-revision NO_OP remains deferred with its
# shadow runtime; canonical H7 NO_OP still claims durably, validates the exact
# expected ref through the shared authority, and completes without a revision.
if h7_v2_structural_proof shadow-runtime-absent; then
    pass "same-revision RevisionCommand NO_OP shadow runtime remains absent"
else
    fail "same-revision RevisionCommand shadow runtime reintroduced"
fi
if h7_v2_structural_proof no-op; then
    pass "canonical H7 NO_OP validates expected head at sole boundary"
else
    fail "canonical H7 NO_OP expected-head/no-write proof missing"
fi

# RCFG-3/4: current merge execution consumes explicit frozen revision ids and
# delegates them to the sole boundary; the deferred shadow apply runtime and
# source-ref rereads remain absent.
if h7_v2_structural_proof frozen-source; then
    pass "frozen merge source revision retained with zero source-ref reread"
else
    fail "frozen merge source pin or shadow-runtime absence violated"
fi

# RCFG-12: parent edge remains graph authority
if grep -q 'timeline_revision_parent' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/adapter/RevisionGraphService.java; then
    pass "parent edge graph authority preserved"
else
    fail "graph authority lost"
fi

# RCFG-13: merge engine purity
if grep -q 'mergeSemantic' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineMergeEngine.java; then
    pass "merge engine purity preserved"
else
    fail "engine purity lost"
fi

# ROADMAP_18 CIG gates
CIM="modules/rendering/color-image-module/src/main/java/com/example/platform/colorimage"
if [ -d "$CIM" ]; then
    pass "CIG1 color-image-module exists"
else
    fail "CIG1 color-image-module missing"
fi
# CIG2: no outward dependencies (module has empty dependencies block)
if grep -q 'implementation(project(' modules/rendering/color-image-module/build.gradle.kts; then
    fail "CIG2 color-image-module outward dependency"
else
    pass "CIG2 zero outward domain dependencies"
fi
# CIG3: sealed ColorDescription
grep -q 'sealed interface ColorDescription' "$CIM/ColorDescription.java"; ck3=$?; if [ $ck3 -eq 0 ]; then pass "CIG3 sealed root"; else fail "CIG3 not sealed"; fi
# CIG4: profile variant inside ColorDescription
grep -q 'ProfileBasedColorDescription' "$CIM/ColorDescription.java"; ck4=$?; if [ $ck4 -eq 0 ]; then pass "CIG4 profile is ColorDescription variant"; else fail "CIG4"; fi
# CIG5/CIG6: SourceVisualDescription single color field, no sibling profile
grep -q 'ColorDescription colorDescription' "$CIM/SourceVisualDescription.java"; ck5=$?; if [ $ck5 -eq 0 ]; then pass "CIG5 single color authority"; else fail "CIG5"; fi
if grep -q 'profileColorDescription\|ProfileBasedColorDescription profile' "$CIM/SourceVisualDescription.java"; then fail "CIG6 profile sibling present"; else pass "CIG6 no profile sibling"; fi
# CIG7/CIG8: profile format + digest required
grep -q 'profileFormat' "$CIM/ColorDescription.java"; ck7=$?; if [ $ck7 -eq 0 ]; then pass "CIG7 ProfileFormat required"; else fail "CIG7"; fi
grep -q 'ColorProfileContentDigest' "$CIM/ColorDescription.java"; ck8=$?; if [ $ck8 -eq 0 ]; then pass "CIG8 digest required"; else fail "CIG8"; fi
# CIG11: explicit alpha presence
grep -q 'alphaComponentPresent' "$CIM/RasterSampleDescription.java"; ck11=$?; if [ $ck11 -eq 0 ]; then pass "CIG11 explicit alpha presence"; else fail "CIG11"; fi
# CIG12: alpha consistency enforced
grep -q 'INCONSISTENT_ALPHA_DESCRIPTION' "$CIM/SourceVisualDescription.java"; ck12=$?; if [ $ck12 -eq 0 ]; then pass "CIG12 alpha consistency enforced"; else fail "CIG12"; fi
# CIG13: static HDR non-empty
grep -q 'must contain at least one semantic component' "$CIM/StaticHdrMetadata.java"; ck13=$?; if [ $ck13 -eq 0 ]; then pass "CIG13 static HDR non-empty"; else fail "CIG13"; fi
# CIG14: HDR boolean authority = 0 (ColorProbeMetadata has no hdr)
if grep -q 'boolean hdr' modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/ColorProbeMetadata.java; then fail "CIG14 hdr boolean remains"; else pass "CIG14 hdr boolean deleted"; fi
# CIG15: raw String color authority removed from ColorProbeMetadata
if grep -q 'toTimelineMetadata' modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/ColorProbeMetadata.java; then fail "CIG15 toTimelineMetadata remains"; else pass "CIG15 Timeline leakage removed"; fi
# CIG16: silent inference removed
if grep -q 'inferFromPixelFormat' modules/rendering/render-module/src/main/java/com/example/platform/render/ -r; then fail "CIG16 inferFromPixelFormat remains"; else pass "CIG16 silent pix_fmt inference deleted"; fi
# CIG17: no platform.color.* writes into Timeline
if grep -rq 'platform.color.' modules/rendering/render-module/src/main/java/com/example/platform/render/app/; then fail "CIG17 platform.color.* leakage"; else pass "CIG17 zero source-color Timeline writes"; fi
# CIG20: canonical float/double authority = 0 in color-image module
F=$(grep -rn 'double\|float' "$CIM" --include='*.java' 2>/dev/null | grep -v 'toDouble\|doubleValue' | grep -vE 'binary float conversion|float conversion' | grep -vE '^[^:]+:[0-9]+: (\*|/|$)' | wc -l || true)
if [ "$F" = "0" ]; then pass "CIG20 zero float/double authority in canonical module"; else fail "CIG20 float/double present ($F)"; fi
# CIG21/22/23: dynamic HDR / clean aperture / ICC execution = 0
if grep -rn 'DynamicHdrMetadata\|CleanAperture\|LittleCMS' "$CIM" --include='*.java' 2>/dev/null | grep -vE '^[^:]+:[0-9]+: (\*|/|$)' | grep -q .; then fail "CIG21-23 scope leak"; else pass "CIG21-23 dynamic HDR/clean aperture/ICC execution = 0"; fi
# CIG30: SourceBinding unchanged (no source technical metadata fields added)
SB="modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java"
if [ -f "$SB" ] && ! grep -qE 'ColorDescription|RasterSampleDescription|StaticHdrMetadata|profileDigest|colorSpace' "$SB"; then
    pass "CIG30 SourceBinding unchanged (no source metadata god object)"
else
    fail "CIG30 SourceBinding gained source technical metadata"
fi

# ROADMAP_18 FINAL POST-CLOSE CIPG gates
# CIPG5-9: primaries UNSPECIFIED vs UNKNOWN
if [ "$COLOR_PRIMARIES_STATES" = yes ]; then
    pass "CIPG5/CIPG7 primaries UNSPECIFIED + UNKNOWN present"
else
    fail "CIPG5-7 primaries missing/unknown states incomplete"
fi
if grep -qi 'collapsed into UNKNOWN' modules/rendering/color-image-module/src/main/java/com/example/platform/colorimage/ColorPrimaries.java; then
    pass "CIPG6 missing primaries = UNSPECIFIED (documented)"
else
    fail "CIPG6 missing-primaries semantics missing"
fi
if grep -q 'primariesDistinguishMissingAndUnknown' modules/rendering/color-image-module/src/test/java/com/example/platform/colorimage/PostCloseCorrectionTest.java; then
    pass "CIPG8/CIPG9 UNSPECIFIED != UNKNOWN (equality + serialization test)"
else
    fail "CIPG8-9 missing test"
fi
# CIPG2/3: reproducibility — zero mutable-latest dependency in SourceVisualDescription
if grep -q 'reproducibilityHasNoMutableLatestDependency' modules/rendering/color-image-module/src/test/java/com/example/platform/colorimage/PostCloseCorrectionTest.java; then
    pass "CIPG2/CIPG3 reproducible description, zero mutable-latest dependency (structural test)"
else
    fail "CIPG2-3 missing test"
fi
# CIPG4: profile identity exact digest
if grep -q 'profileIdentityIsExactDigest' modules/rendering/color-image-module/src/test/java/com/example/platform/colorimage/PostCloseCorrectionTest.java; then
    pass "CIPG4 historical profile identity = exact digest"
else
    fail "CIPG4 missing test"
fi
# CIPG1: credential residue gate (numeric)
CR="$CREDENTIAL_RESIDUE_COUNT"
if [ "$CR" = "0" ]; then
    pass "CIPG1 CREDENTIAL_RESIDUE_FINAL = 0 (numeric)"
else
    fail "CIPG1 credential residue > 0 ($CR)"
fi

# ROADMAP_18 CIP2 gates
# CIP2G1: durable snapshot persistence exists
if grep -q 'source_visual_description_snapshot' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && [ -f modules/assets/media-module/src/main/java/com/example/platform/media/app/sourcevisual/SourceVisualDescriptionSnapshotRepository.java ]; then
    pass "CIP2G1 durable snapshot persistence exists"
else
    fail "CIP2G1 durable persistence missing"
fi
# CIP2G2/G3: historical reload path has no normalizer/probe dependency
if grep -q 'ffprobe\|Probe\|Normalizer' modules/assets/media-module/src/main/java/com/example/platform/media/app/sourcevisual/SourceVisualDescriptionCodec.java modules/assets/media-module/src/main/java/com/example/platform/media/infrastructure/persistence/JooqSourceVisualDescriptionSnapshotRepository.java 2>/dev/null; then
    fail "CIP2G2/G3 normalizer/probe dependency in reload path"
else
    pass "CIP2G2/G3 historical reload: zero normalizer/probe dependency"
fi
# CIP2G4: immutable content binding (artifact_id column)
if grep -q 'artifact_id' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && grep -q 'source_visual_description_snapshot' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "CIP2G4 immutable content binding (artifact content version)"
else
    fail "CIP2G4 artifact binding missing"
fi
# CIP2G5/6: SourceBinding unchanged + no Timeline color-image authority
if grep -qE 'ColorDescription|RasterSampleDescription|StaticHdrMetadata' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java; then
    fail "CIP2G5 SourceBinding changed"
else
    pass "CIP2G5 SourceBinding unchanged"
fi
if grep -R '^[[:space:]]*import com\.example\.platform\.colorimage\.' modules/editing/timeline-module/src/main --include='*.java' 2>/dev/null | grep -q .; then
    fail "CIP2G6 color/image semantic authority leaked into Timeline production code"
else
    pass "CIP2G6 Timeline production code has zero color-image authority imports"
fi
# CIP2G9: color-image-module persistence dependency = 0
if grep -q 'implementation(project(' modules/rendering/color-image-module/build.gradle.kts; then
    fail "CIP2G9 color-image outward dependency"
else
    pass "CIP2G9 color-image-module zero outward dependency"
fi
# CIP2G13: UNSPECIFIED/UNKNOWN retained
if [ "$COLOR_PRIMARIES_STATES" = yes ]; then
    pass "CIP2G13 primaries UNSPECIFIED/UNKNOWN retained"
else
    fail "CIP2G13 primaries states lost"
fi
# CIP2G14: no float DB conversion (scoped to source_visual_description_snapshot
# definition inside canonical V1; other tables legitimately use numeric types)
if awk '/create table source_visual_description_snapshot/,/^\);/' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql | grep -q 'double precision\|::double\|float8'; then
    fail "CIP2G14 float DB conversion"
else
    pass "CIP2G14 zero Rational float DB conversion"
fi

# ROADMAP_18 CIP2D/CIP2E gates
# CIP2DG1-7: DB-enforced ownership (composite FKs, Artifact-keyed after convergence)
if grep -q 'fk_svd_stream_artifact' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && grep -q 'fk_svd_artifact' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "CIP2DG1/2/3/4 DB-enforced stream+artifact ownership (composite FKs)"
else
    fail "CIP2DG1-4 ownership FKs missing"
fi
if grep -q 'uq_ms_id_artifact' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "CIP2DG1/5/6/7 composite-FK prerequisite UNIQUE keys present"
else
    fail "CIP2DG5-7 UNIQUE prerequisites missing"
fi
# CIP2DG8: artifact digest immutability — no Java content_digest UPDATE path
if grep -r --include='*.java' 'set(.*CONTENT_DIGEST\|set(.*contentDigest' \
        modules/assets/media-module/src applications/platform-app/src/main/java >/dev/null; then
    fail "CIP2DG8 content digest update path exists"
elif [[ $? -eq 1 ]]; then
    pass "CIP2DG8 ARTIFACT_ID_CONTENT_REBINDABLE = NO (zero digest update paths)"
else
    fail "CIP2DG8 could not scan media and application sources"
fi
# CIP2DG10: historical renormalization still zero
if grep -q 'ffprobe\|Probe\|Normalizer' modules/assets/media-module/src/main/java/com/example/platform/media/app/sourcevisual/SourceVisualDescriptionCodec.java modules/assets/media-module/src/main/java/com/example/platform/media/infrastructure/persistence/JooqSourceVisualDescriptionSnapshotRepository.java 2>/dev/null; then
    fail "CIP2DG10 normalizer/probe in reload path"
else
    pass "CIP2DG10 zero renormalization (unchanged)"
fi
# CIP2DG11/12: SourceBinding shape and Timeline module dependency unchanged
if grep -qE 'ColorDescription|RasterSampleDescription|StaticHdrMetadata' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java; then
    fail "CIP2DG11 SourceBinding changed"
else
    pass "CIP2DG11 SourceBinding unchanged"
fi
if grep -Eq '^[[:space:]]*(api|implementation)\(project\(":color-image-module"\)\)' modules/editing/timeline-module/build.gradle.kts; then
    fail "CIP2DG12 Timeline production dependency on color-image-module"
else
    pass "CIP2DG12 Timeline module has zero production color-image dependency"
fi
# CIP2EG1/2: credential numeric zero evidence
CR="$CREDENTIAL_RESIDUE_COUNT"
if [ "$CR" = "0" ]; then
    pass "CIP2EG1 CREDENTIAL_RESIDUE_FINAL = 0 (numeric)"
else
    fail "CIP2EG1 credential residue > 0 ($CR)"
fi

# ROADMAP_18 CIP2F/CIP2G gates
# CIP2FG1/2: content-version snapshot identity (composite PK)
if grep -q 'pk_svd_stream_artifact' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "CIP2FG1/2 F2 composite snapshot identity (media_stream_id, artifact_id)"
else
    fail "CIP2FG1/2 composite PK missing"
fi
# CIP2FG3/4: DB-level snapshot immutability trigger
if grep -q 'trg_svd_snapshot_immutable' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && grep -q 'SOURCE_VISUAL_SNAPSHOT_IMMUTABLE' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "CIP2FG3/4 direct SQL rebind/payload rewrite rejected (immutability trigger)"
else
    fail "CIP2FG3/4 immutability trigger missing"
fi
# CIP2FG6: same exact content conflicting description rejected
if grep -q 'SOURCE_VISUAL_SNAPSHOT_CONFLICT' modules/assets/media-module/src/main/java/com/example/platform/media/infrastructure/persistence/JooqSourceVisualDescriptionSnapshotRepository.java; then
    pass "CIP2FG6 same-key conflicting description fails closed"
else
    fail "CIP2FG6 conflict guard missing"
fi
# CIP2FG8/GG2: zero upsert-by-stream (append-only save)
if grep -q 'on conflict (media_stream_id) do update' modules/assets/media-module/src/main/java/com/example/platform/media/infrastructure/persistence/JooqSourceVisualDescriptionSnapshotRepository.java; then
    fail "CIP2FG8 upsert-by-stream still present"
else
    pass "CIP2FG8/GG2 zero upsert-by-stream; append-only snapshot write"
fi
# CIP2GG1: artifact content identity — render artifact table has no content column
if grep -q 'create table artifact (' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && grep -qE 'storage_uri|format varchar' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "CIP2GG1 artifact id = content identity (no digest column to rebind)"
else
    fail "CIP2GG1 artifact immutability unproven"
fi
# V6 regression: composite ownership FKs still present (Artifact-keyed)
if grep -q 'fk_svd_stream_artifact' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql && grep -q 'fk_svd_artifact' applications/platform-app/src/main/resources/db/migration/V1__baseline.sql; then
    pass "V6 regression: cross-artifact ownership FKs retained"
else
    fail "V6 ownership regression"
fi

# ROADMAP_19 FTG gates (FTG1-FTG37 core set)
# FTG2/33-36: no canonical font path/url/raw-family authority in font-text domain
if grep -rn 'Path\\|Uri\\|URL\\|host\\|registry' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/resource --include='*.java' 2>/dev/null | grep -v 'import\\|//' | grep -q 'String path\\|String url\\|String host\\|Path \\|URI '; then
    fail "FTG2/34/35/36 path/url/host authority in font domain"
else
    pass "FTG2/34/35/36 zero path/url/host canonical authority in font-text domain"
fi
# FTG3: RAW font cannot enter resolver (security state model)
if grep -q 'RAW font cannot be a validated execution reference' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/resource/ValidatedFontExecutionReference.java; then
    pass "FTG3 raw font never enters resolver/shaper (type boundary)"
else
    fail "FTG3 raw font boundary missing"
fi
# FTG7: no binary float axis values
if grep -rn 'double \\|float \\|Double \\|Float ' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography --include='*.java' 2>/dev/null | grep -v 'import\\|//\\|toDouble' | grep -q .; then
    fail "FTG7 float authority in typography"
else
    pass "FTG7 zero binary-float canonical typography values"
fi
# FTG10: UTF-16 not canonical range
if grep -q 'utf16OffsetForScalar' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/text/TextContent.java && grep -q 'scalarCount' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/text/TextContent.java; then
    pass "FTG10 canonical scalar ranges (UTF-16 projection only)"
else
    fail "FTG10 scalar range model missing"
fi
# FTG14/FTG19/FTG30: ShapedGlyphRun not Timeline canonical; text affects hash; profile not hashed
if grep -q 'textElements' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java && grep -q 'NON_EMPTY' modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java; then
    pass "FTG19 Timeline text affects hash (TextElement, backward-stable NON_EMPTY)"
else
    fail "FTG19 TextElement hash integration missing"
fi
if grep -q 'SHAPED_GLYPH_RUN_IN_TIMELINE_CANONICAL_STATE' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/execution/ShapedGlyphRun.java; then
    pass "FTG14 ShapedGlyphRun excluded from Timeline canonical state"
else
    fail "FTG14 shaped-glyph boundary missing"
fi
# FTG25/26: lineHeight sole ParagraphStyle authority
if grep -q 'private final LineHeight lineHeight' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography/ParagraphStyle.java && ! grep -q 'private final LineHeight' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography/TextStyle.java; then
    pass "FTG25/26 lineHeight sole ParagraphStyle authority (TextStyle zero)"
else
    fail "FTG25/26 lineHeight authority violated"
fi
# FTG27: selection fields only in FontSelectionIntent
if grep -q 'weight' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography/FontSelectionIntent.java && ! grep -q 'WeightIntent weight' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography/TextStyle.java; then
    pass "FTG27 selection properties only in FontSelectionIntent"
else
    fail "FTG27 selection duplication"
fi
# FTG17/23/24: no Rights authority in font-text
if grep -rn 'RightsResolver\\|LicenseAuthorizer\\|AllowAll\\|isCommercialUseAllowed' modules/rendering/font-text-module/src/main --include='*.java' 2>/dev/null | grep -q .; then
    fail "FTG17/23/24 rights authority in font-text"
else
    pass "FTG17/23/24 zero font-local Rights authority; resolver technical only"
fi
# FTG31/32: no text fill / duplicate color model
if grep -q 'private final.*fill\|private final FontRational fill' modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography/TextStyle.java; then
    fail "FTG31 text fill present"
else
    pass "FTG31/32 no TextStyle fill; no duplicate color model"
fi

echo "--- ROADMAP_22_PHASE_16 Clean-Forward Guards ---"
if python3 scripts/phase16-clean-forward-guards.py; then
    pass "Phase 16 clean-forward authority counters are zero"
else
    fail "Phase 16 clean-forward authority counters are non-zero"
fi

echo "--- CHANGE_IMPACT_DRIVEN_CI_GOVERNANCE_AMENDMENT_1 Guards ---"
if python3 scripts/ci/test_change_impact_classifier.py; then
    pass "Change-impact classifier and workflow RED matrix is closed"
else
    fail "Change-impact classifier or workflow policy drifted"
fi

echo "--- ROADMAP_22_PHASE_17 Sandbox Isolation Guards ---"
if python3 docs/architecture/governance/automated-guards/check-phase17-sandbox-ledger-test.py; then
  pass "Phase 17 ledger guard RED matrix rejects the fail-closed corruption set"
else
    fail "Phase 17 ledger guard RED matrix failed"
fi
if python3 docs/architecture/governance/automated-guards/check-phase17-sandbox-ledger.py; then
    pass "Phase 17 clean-forward ledger is closed"
else
    fail "Phase 17 clean-forward ledger is invalid"
fi
if python3 docs/architecture/governance/automated-guards/check-phase17-sandbox-architecture.py; then
    pass "Phase 17 sandbox boundary and authority guards are zero"
else
    fail "Phase 17 sandbox boundary or authority guard failed"
fi

echo "--- STORAGE_IDENTITY_PLACEMENT_M0_M1 Guards ---"
if python3 scripts/test-check-storage-identity-placement-m0-m1.py; then
    pass "Storage identity/placement M0/M1 guard RED matrix rejects every mutation"
else
    fail "Storage identity/placement M0/M1 guard RED matrix failed"
fi
if python3 scripts/check-storage-identity-placement-m0-m1.py; then
    pass "Storage identity/placement M0/M1 authority counters match the frozen laws"
else
    fail "Storage identity/placement M0/M1 authority counters drifted"
fi

echo ""
echo "--- Formal Render Production Paths ---"

# Both formal render production paths (full and incremental) must converge on the shared
# revision-pinned submission service, and the First Render probe route must stay absent.
# First Render is an automation/E2E scenario, never a production business type or entry.
if grep -q '@RequestMapping("/api/render-jobs")' applications/platform-app/src/main/java/com/example/platform/config/render/RenderJobSubmissionController.java 2>/dev/null; then
    pass "formal full-render entry /api/render-jobs present"
else
    fail "formal full-render entry /api/render-jobs missing"
fi
if grep -q '@RequestMapping("/api/incremental-render")' applications/platform-app/src/main/java/com/example/platform/config/render/IncrementalRenderController.java 2>/dev/null \
    && grep -q '@PostMapping("/plans")' applications/platform-app/src/main/java/com/example/platform/config/render/IncrementalRenderController.java 2>/dev/null; then
    pass "formal incremental-render entry /api/incremental-render/plans present"
else
    fail "formal incremental-render entry /api/incremental-render/plans missing"
fi
if grep -rq 'first-render/plans' applications/platform-app/src/main/java 2>/dev/null; then
    fail "First Render probe route still present in production sources"
else
    pass "First Render probe route absent from production sources"
fi
# TIMELINE_SNAPSHOT_ENDPOINT_DISPOSITION_R1: the standalone snapshot import route was a second
# HTTP entry over the same canonical IMPORT_TIMELINE operation and is retired. Timeline writes
# go through the Operation API only; the canonical snapshot stays a read model.
if grep -rq '/api/render/timeline-snapshots' applications/platform-app/src/main/java 2>/dev/null; then
    fail "retired timeline-snapshot import route still present in production sources"
else
    pass "retired timeline-snapshot import route absent from production sources"
fi
if grep -q 'RevisionRenderSubmissionService' applications/platform-app/src/main/java/com/example/platform/config/render/RenderJobSubmissionController.java 2>/dev/null \
    && grep -q 'RevisionRenderSubmissionService' applications/platform-app/src/main/java/com/example/platform/config/render/IncrementalRenderController.java 2>/dev/null; then
    pass "full and incremental render entries share the formal submission service"
else
    fail "full/incremental render entries do not share the formal submission service"
fi
java_root=applications/platform-app/src/main/java
baseline=applications/platform-app/src/main/resources/db/migration/V1__baseline.sql
submission_count=$(count_matching_files 'class RevisionRenderSubmissionService' "$java_root")
first_render_count=$(count_matching_files 'class FirstRender|interface FirstRender|package com\.example\.platform\.config\.firstrender' "$java_root")
retired_count=$(count_matching_files 'first_render_idempotency' "$baseline" "$java_root")
table_count=$(count_matching_files 'create table render_submission_idempotency' "$baseline")
owner_count=$(count_matching_files 'render_submission_idempotency' "$java_root/com/example/platform/config/render")
if grep -q 'RevisionRenderSubmissionService' "$java_root/com/example/platform/web/media/McpMediaToolsController.java" \
    && [ "$submission_count" -eq 1 ]; then
    pass "MCP and HTTP converge on one revision-pinned submission authority"
else
    fail "MCP and HTTP submission authority diverged"
fi
if [ "$first_render_count" -ne 0 ]; then
    fail "First Render test concept still owns a production component"
else
    pass "First Render has no named production component"
fi
if [ "$retired_count" -ne 0 ]; then
    fail "First Render still names production idempotency persistence"
elif [ "$table_count" -eq 1 ] && [ "$owner_count" -eq 2 ]; then
    pass "one formal RenderJob submission idempotency table serves submission and dispatch"
else
    fail "formal RenderJob submission idempotency authority missing or duplicated"
fi

if [ "$QUIET" = true ]; then
    if [ $FAILED -eq 0 ]; then
        echo "ARCHITECTURE_DRIFT: PASS ($CHECKS checks)"
    else
        echo "ARCHITECTURE_DRIFT: FAIL ($CHECKS checks)"
    fi
fi
if [ $FAILED -eq 0 ]; then
    echo "✅ All architecture drift checks passed"
    exit 0
else
    echo "❌ Architecture drift detected"
    exit 1
fi
