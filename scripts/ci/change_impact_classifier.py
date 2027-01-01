#!/usr/bin/env python3
"""Platform-owned, fail-closed change-impact classification for CI policy."""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from dataclasses import dataclass
from fnmatch import fnmatchcase
from pathlib import Path, PurePosixPath
from typing import Iterable
import runpy

_layout = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'project_paths.py'))



CATEGORY_ORDER = (
    "governance",
    "docs",
    "frontend",
    "backend_test",
    "backend_verification",
    "backend_runtime",
    "build_graph",
    "container",
    "gitops",
    "semgrep",
    "formal_verification",
    "workflow",
    "ci_infrastructure",
    "unknown",
)

BACKEND_CATEGORIES = {"backend_verification", "backend_test", "backend_runtime", "build_graph", "container"}
FULL_CI_CATEGORIES = {"workflow", "ci_infrastructure", "unknown"}
RUNTIME_IMAGE_INPUT_CATEGORIES = {"backend_runtime", "build_graph", "container"}

CI_SCRIPT_NAMES = {
    "check-api-contract-governance.sh",
    "check-architecture-drift.sh",
    "check-document-governance.sh",
    "check-storage-identity-placement-m0-m1.py",
    "final-review-validate.sh",
    "infra-validate.sh",
    "local-docker-test.sh",
    "local-test.sh",
    "roadmap20-source-completeness-gate.sh",
    "test-check-storage-identity-placement-m0-m1.py",
    "validate-production-readiness.sh",
    "verify-egress-smoke-config.sh",
    "verify-oidc-jwt.sh",
    "verify-pfirr1-jooq-authority-fail-closed.sh",
}

STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS = {
    "scripts/dev/storage_guard.py", "scripts/dev/test_storage_guard.py",
    "scripts/dev/_local_validation/render_stack.py", "scripts/dev/test_render_entry.py", "scripts/dev/verify",
    "scripts/guards/validate-storage-object-identity-placement-migration-contract.py",
}

JOOQ_CI_INFRASTRUCTURE_PATHS = {
    "scripts/test_verify_jooq_generated_schema_parity.py",
    "scripts/verify-jooq-generated-schema-parity.py",
    "foundation/typed-schema-module/regenerate-jooq-schema.sh",
}

JOOQ_BUILD_GRAPH_PATHS = {
    "foundation/typed-schema-module/jooq-codegen.xml",
}

# The client effective-access factor contract is pinned by a platform-app guard test
# (EffectiveAccessFactorVocabularyConsistencyTest), so a change to it must also run backend
# verification (which hosts the authorization/effective-access guards job).
EFFECTIVE_ACCESS_FACTOR_CONTRACT_PATHS = {
    "frontend/src/foundation/effectiveAccess.tsx",
}


# Exact known entrypoints, not a blanket scripts/ exemption. Hosted runtime execution
# remains delegated; these selections are consumed by the existing local module runner.
AUTHORITY_GROUPS = ("identity", "observation", "billing", "execution", "outbox", "render-read")
AUTHORITY_TEST_ENTRYPOINT = "scripts/test-authority-modules.sh"
H8_GUARD_PATH = "scripts/guards/h8-operation-invocation-boundary-guard.py"
H7_V2_GUARD_PATH = "scripts/guards/h7-v2-architecture-guard.py"
KNOWN_BACKEND_VERIFICATION_PATHS = {AUTHORITY_TEST_ENTRYPOINT, H8_GUARD_PATH, H7_V2_GUARD_PATH}


LOCAL_GROUPS = (
    (("modules/access/identity-access-module/", "modules/delivery/delivery-module/", "modules/execution/workflow-module/"), ("identity",)),
    (("modules/operations/observability-module/", "modules/operations/audit-compliance-module/"), ("observation",)),
    (("modules/operations/billing-module/", "modules/access/entitlement-module/", "modules/intelligence/ai-module/"), ("billing",)),
    (("providers/provider-plugin-runtime-module/", "foundation/contracts/media-capability-contracts/"), ("execution", "identity", "billing")),
    (("providers/bmf-provider-module/", "modules/execution/worker-fabric-module/", "modules/execution/sandbox-isolation-module/"), ("execution",)),
    (("modules/delivery/outbox-event-module/", "modules/delivery/delivery-module/"), ("outbox",)),
    (("modules/assets/artifact-module/", "modules/assets/storage-module/", "modules/assets/media-module/", "applications/remote-render-worker/"), ("execution",)),
    (("modules/editing/timeline-module/", "modules/editing/operation-module/"), ("identity", "execution")),
    (("modules/rendering/render-module/",), ("identity", "execution", "outbox", "render-read")),
    (("applications/platform-app/",), AUTHORITY_GROUPS),
)
LOCAL_GROUP_OWNERS = tuple(prefix for prefixes, _ in LOCAL_GROUPS for prefix in prefixes)


def _under(path: str, prefix: str) -> bool:
    return path == prefix.rstrip("/") or path.startswith(prefix)


def _normalise_path(raw_path: str) -> str:
    path = raw_path.replace("\\", "/")
    while path.startswith("./"):
        path = path[2:]
    pure = PurePosixPath(path)
    if (
        not path
        or path.startswith("/")
        or "\x00" in path
        or "\n" in path
        or "\r" in path
        or any(part in {"", ".", ".."} for part in pure.parts)
    ):
        raise ValueError(f"unsafe or empty repository path: {raw_path!r}")
    return pure.as_posix()


def classify_path(raw_path: str) -> tuple[str, ...]:
    """Return all applicable categories for one repository-relative path."""
    try:
        path = _normalise_path(raw_path)
    except ValueError:
        return ("unknown",)

    if path.split('/')[0] in {'applications', 'modules', 'providers', 'foundation'}:
        if not any(path == folder or path.startswith(folder + '/') for folder in _layout['PROJECT_IDS']):
            return ('unknown',)
    categories: set[str] = set()
    basename = PurePosixPath(path).name

    if _under(path, ".github/workflows/"):
        categories.add("workflow")
    elif _under(path, ".semgrep/") or path == ".semgrepignore":
        categories.add("semgrep")
    elif (
        # Route reintroduction of forbidden entries through the instruction guard.
        basename.casefold() in {"agents.md", "claude.md", ".hermes.md", "agents.override.md", "codex.md"}
        or _under(path, ".kilo/agents/")
        or _under(path, "docs/architecture/governance/")
        or _under(path, "docs/architecture/current/")
        or _under(path, "contracts/governance/")
    ):
        categories.add("governance")
    elif _under(path, "docs/") or ("/" not in path and path.lower().endswith(".md")):
        categories.add("docs")

    if _under(path, "frontend/"):
        categories.add("frontend")

    if (path == "docs/api/openapi-preview-current.json"
            or _under(path, "frontend/src/contracts/")):
        categories.add("backend_verification")

    if path in EFFECTIVE_ACCESS_FACTOR_CONTRACT_PATHS:
        categories.add("backend_verification")

    if _under(path, "formal/") or _under(path, "scripts/formal/"):
        categories.add("formal_verification")

    if path in KNOWN_BACKEND_VERIFICATION_PATHS:
        categories.add("backend_verification")

    if "/src/test/" in f"/{path}" or _under(path, "scripts/test/"):
        categories.add("backend_test")

    if (path.partition('/src/main/')[0] in _layout['PROJECT_IDS'] and '/src/main/' in path) or re.match(r"^[^/]+/src/main(?:/|$)", path) or _under(path, "foundation/platform-algorithms/"):
        categories.add("backend_runtime")

    if not _under(path, "frontend/") and (
        path in {"settings.gradle.kts", "settings.gradle", "build.gradle.kts", "build.gradle", "gradle.properties", "gradlew", "gradlew.bat"}
        or path in JOOQ_BUILD_GRAPH_PATHS
        or _under(path, "gradle/")
        or basename in {"build.gradle.kts", "build.gradle"}
    ):
        categories.add("build_graph")

    if (
        basename == "Dockerfile"
        or basename.startswith("Dockerfile.")
        or path == ".dockerignore"
        or _under(path, "docker/")
        or path.startswith("docker-compose")
    ):
        categories.add("container")

    if (
        _under(path, "gitops/")
        or _under(path, "k8s/")
        or path in {
            "scripts/render-k8s-manifests.sh",
            "scripts/update-gitops-manifests.sh",
            "scripts/validate-production-readiness.sh",
            "scripts/verify-egress-smoke-config.sh",
        }
    ):
        categories.add("gitops")

    if (
        _under(path, "scripts/ci/")
        or _under(path, ".github/actions/")
        or (_under(path, "scripts/") and basename in CI_SCRIPT_NAMES)
        or _under(path, "scripts/dev/_local_validation/")
        or path in STORAGE_GOVERNANCE_CI_INFRASTRUCTURE_PATHS
        or path in JOOQ_CI_INFRASTRUCTURE_PATHS
        or path in {".github/CODEOWNERS", ".pre-commit-config.yaml"}
    ):
        categories.add("ci_infrastructure")

    if not categories:
        categories.add("unknown")
    return tuple(category for category in CATEGORY_ORDER if category in categories)


@dataclass(frozen=True)
class Classification:
    paths: tuple[str, ...]
    path_categories: dict[str, tuple[str, ...]]
    categories: tuple[str, ...]
    reason: str

    @classmethod
    def from_paths(cls, paths: Iterable[str], reason: str = "git_diff") -> "Classification":
        unique_paths = tuple(dict.fromkeys(paths))
        if not unique_paths:
            return cls.fail_closed("empty_change_set")
        path_categories = {path: classify_path(path) for path in unique_paths}
        present = {category for values in path_categories.values() for category in values}
        categories = tuple(category for category in CATEGORY_ORDER if category in present)
        return cls(unique_paths, path_categories, categories, reason)

    @classmethod
    def fail_closed(cls, reason: str) -> "Classification":
        sentinel = f"<fail-closed:{reason}>"
        return cls((sentinel,), {sentinel: ("unknown",)}, ("unknown",), reason)

    def policy(self) -> dict[str, bool]:
        categories = set(self.categories)
        full_ci = bool(categories & FULL_CI_CATEGORIES)
        return {
            "full_ci": full_ci,
            "backend_ci": full_ci or bool(categories & BACKEND_CATEGORIES),
            "frontend_ci": full_ci or "frontend" in categories,
            "architecture_drift": full_ci
            or bool(categories & {"governance", "frontend", "backend_runtime", "backend_verification", "build_graph"}),
            "gitops_validation": full_ci or "gitops" in categories,
            "semgrep_validation": full_ci
            or bool(categories & {"backend_runtime", "build_graph", "semgrep"}),
            "formal_verification": full_ci or "formal_verification" in categories,
            "runtime_image_publish": bool(categories & RUNTIME_IMAGE_INPUT_CATEGORIES),
        }

    def authority_test_groups(self) -> tuple[str, ...]:
        if self.policy()["full_ci"] or "build_graph" in self.categories:
            return AUTHORITY_GROUPS
        selected: set[str] = set()
        for raw in self.paths:
            path = _normalise_path(raw)
            if path == AUTHORITY_TEST_ENTRYPOINT or path.startswith(("foundation/shared-kernel/", "foundation/typed-schema-module/", "applications/platform-app/src/main/java/com/example/platform/security/")):
                return AUTHORITY_GROUPS
            if path.startswith("modules/access/identity-access-module/"):
                selected.add("render-read")
            if path in {H8_GUARD_PATH, H7_V2_GUARD_PATH}:
                selected.add("identity")
            for prefixes, groups in LOCAL_GROUPS:
                if path.startswith(prefixes): selected.update(groups)
            if ("/src/" in path and not path.startswith("frontend/")
                    and not any(path.startswith(prefix) for prefix in LOCAL_GROUP_OWNERS)):
                return AUTHORITY_GROUPS
        return tuple(group for group in AUTHORITY_GROUPS if group in selected)

    def as_dict(self) -> dict[str, object]:
        return {
            "schema_version": 1,
            "reason": self.reason,
            "changed_path_count": len(self.paths),
            "paths": list(self.paths),
            "path_categories": {path: list(values) for path, values in self.path_categories.items()},
            "categories": list(self.categories),
            "policy": self.policy(),
            "authority_test_groups": list(self.authority_test_groups()),
        }


def changed_paths_from_git(root: Path, base: str, head: str) -> tuple[str, ...]:
    revision = re.compile(r"^[0-9a-fA-F]{7,40}$")
    if not revision.fullmatch(base) or not revision.fullmatch(head) or set(base) == {"0"}:
        raise ValueError("base/head must be non-zero Git revisions")
    result = subprocess.run(
        ["git", "diff", "--name-status", "-z", "--find-renames", "--diff-filter=ACDMRTUXB", base, head, "--"],
        cwd=root, capture_output=True, check=False,
    )
    if result.returncode != 0:
        raise RuntimeError("git diff failed: " + result.stderr.decode("utf-8", errors="replace").strip())
    fields = result.stdout.split(b"\x00")
    paths: list[str] = []
    index = 0
    while index < len(fields) and fields[index]:
        status = fields[index].decode("ascii"); index += 1
        count = 2 if status.startswith(("R", "C")) else 1
        if index + count > len(fields) or any(not field for field in fields[index:index + count]):
            raise ValueError("malformed git name-status output")
        paths.extend(field.decode("utf-8", errors="surrogateescape") for field in fields[index:index + count])
        index += count
    return tuple(dict.fromkeys(paths))


def local_changes(root: Path, base: str, head: str) -> Classification:
    """Include both endpoints of renames, the index, unstaged and untracked files."""
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=root)
    paths = list(changed_paths_from_git(root, base, head))
    if git("rev-parse", "--verify", head + "^{commit}") != git("rev-parse", "HEAD"):
        raise ValueError("the tested checkout must match head")
    for data in (git("diff", "--no-renames", "--name-only", "-z", "HEAD", "--"),
                 git("ls-files", "--others", "--exclude-standard", "-z")):
        paths.extend(row.decode() for row in data.split(b"\0") if row)
    if not paths:
        raise ValueError("empty local diff cannot prove affected coverage")
    return Classification.from_paths([_normalise_path(p) for p in paths], "local")


def task_filters(root: Path, groups):
    """Union class filters by task. A whole task dominates its individual filters."""
    filters = {}
    for group in groups:
        if group not in AUTHORITY_GROUPS:
            raise ValueError("unknown authority group")
        raw = subprocess.check_output(["bash", AUTHORITY_TEST_ENTRYPOINT, "--describe", group], cwd=root)
        args = raw.decode().split("\0")
        if args[:2] != ["--no-daemon", "--console=plain"] or args[-1] or len(args) < 4:
            raise ValueError("missing group command")
        i = 2
        while i < len(args) - 1:
            match = re.fullmatch(r":([\w-]+(?::[\w-]+)*):test", args[i])
            if not match:
                raise ValueError("unexpected task or context")
            module, i = match[1], i + 1
            patterns = set()
            while args[i] == "--tests":
                if not args[i+1]:
                    raise ValueError("missing filter")
                patterns.add(args[i+1])
                i += 2
            if not patterns:
                filters[module] = None
            elif filters.get(module, set()) is not None:
                filters.setdefault(module, set()).update(patterns)
    return filters


def local_plan(root: Path, change: Classification, inventory):
    """Return Gradle classes and distinct controlled shards without weakening hosted policy."""
    if change.reason != "local" or not change.paths or "unknown" in change.categories:
        raise ValueError("unresolved local impact requires full verification")
    filters = task_filters(root, change.authority_test_groups())
    exact = {}
    broad = change.policy()["full_ci"] or "build_graph" in change.categories
    for path in change.paths:
        file = root / path
        if not file.is_file() or file.is_symlink():
            broad = True
            continue
        directory = path.partition("/src/")[0]
        module = _layout['PROJECT_IDS'].get(directory)
        if path.startswith("testing/test-conformance-support/src/test/"):
            # Shared test source set in the root build, not a Gradle project.
            filters.update({"sandbox-isolation-module": None, "platform-app": None})
        elif path.startswith(("foundation/shared-kernel/", "foundation/typed-schema-module/", "contracts/", "frontend/src/contracts/")):
            broad = True
        elif "/src/" in path and not path.startswith("frontend/"):
            if module is None:
                raise ValueError("unmapped source project " + directory)
            if "/src/test/java/" in path and path.endswith(".java"):
                name = path.split("/src/test/java/", 1)[1][:-5].replace("/", ".")
                text = file.read_text()
                if re.search(r"\babstract\s+class\s+" + re.escape(file.stem) + r"\b", text):
                    # Abstract fixtures contribute inherited cases, never a test task of their own.
                    if name == "com.example.platform.migration.CanonicalRevisionTransactions":
                        exact.setdefault(module, set()).add("com.example.platform.H7V2CanonicalOwnershipInvariantTest")
                    else:
                        broad = True
                    continue
                if re.search(r"@(?:\w+\.)*(?:Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\b", file.read_text()):
                    exact.setdefault(module, set()).add(name)
                    continue
            # These two contracts publish types and have no local test source set.
            # Include all test-bearing projects, including their actual consumers.
            if module in {"audit-contract-module", "render-plan-contracts"} and not (
                    root / directory / "src/test/java").is_dir():
                broad = True
                continue
            filters[module] = None
            if directory not in {prefix.rstrip("/") for prefix in LOCAL_GROUP_OWNERS} or "/src/test" in path:
                broad = True
    if broad:
        for name, base in _layout['test_roots'](root):
            if any(base.rglob("*.java")):
                filters[name] = None
    classes, pg = {}, set()
    for module in sorted(set(filters) | set(exact)):
        base = root / _layout['PROJECT_PATHS'][module] / "src/test/java"
        available = {p.relative_to(base).with_suffix("").as_posix().replace("/", ".") for p in base.rglob("*.java")}
        if not available:
            raise ValueError("missing test sources: " + module)
        patterns = filters.get(module, set())
        selected = set(exact.get(module, ()))
        for pattern in patterns or ():
            hits = {name for name in available if fnmatchcase(name, pattern)}
            if not hits:
                raise ValueError("obsolete test selector: " + module + " " + pattern)
            selected.update(hits)
        if patterns is None:
            selected.update(available)
        delegated = {target for target in inventory if target.partition("#")[0] in selected}
        pg.update(delegated)
        classes[module] = (None if patterns is None else
                           sorted(selected - {target.partition("#")[0] for target in delegated}))
    return {m: v for m, v in classes.items() if v != []}, [t for t in inventory if t in pg]


def write_github_output(path: Path, classification: Classification) -> None:
    data = classification.as_dict()
    policy = classification.policy()
    outputs = {
        **{name: str(value).lower() for name, value in policy.items()},
        "categories": ",".join(classification.categories),
        "changed_path_count": str(data["changed_path_count"]),
        "reason": classification.reason,
        "authority_test_groups": " ".join(classification.authority_test_groups()),
    }
    with path.open("a", encoding="utf-8") as output:
        for name, value in outputs.items():
            output.write(f"{name}={value}\n")


def write_summary(path: Path, classification: Classification) -> None:
    policy = classification.policy()
    with path.open("a", encoding="utf-8") as summary:
        summary.write("## Change-impact CI policy\n\n")
        summary.write(f"Reason: `{classification.reason}`  \n")
        summary.write(f"Categories: `{', '.join(classification.categories)}`  \n")
        summary.write(f"Changed paths: `{len(classification.paths)}`\n\n")
        summary.write(f"Local authority test groups: `{' '.join(classification.authority_test_groups()) or 'none'}`\n\n")
        summary.write("| Decision | Run |\n|---|---|\n")
        for name, enabled in policy.items():
            summary.write(f"| `{name}` | `{'true' if enabled else 'false'}` |\n")


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base")
    parser.add_argument("--head")
    parser.add_argument("--path", action="append", dest="paths", default=[])
    parser.add_argument("--paths-file", type=Path)
    parser.add_argument("--github-output", type=Path)
    parser.add_argument("--summary", type=Path)
    parser.add_argument("--json", action="store_true")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv or sys.argv[1:])
    root = Path(__file__).resolve().parents[2]
    try:
        paths = list(args.paths)
        if args.paths_file:
            paths.extend(line for line in args.paths_file.read_text(encoding="utf-8").splitlines() if line)
        if paths:
            classification = Classification.from_paths(paths, "explicit_paths")
        elif args.base and args.head:
            classification = Classification.from_paths(
                changed_paths_from_git(root, args.base, args.head), "git_diff"
            )
        else:
            classification = Classification.fail_closed("missing_diff_range")
    except Exception as exc:  # The safe fallback is policy, not a skipped pipeline.
        classification = Classification.fail_closed(type(exc).__name__)
        print(f"change-impact classifier fell back to full CI: {exc}", file=sys.stderr)

    if args.github_output:
        write_github_output(args.github_output, classification)
    if args.summary:
        write_summary(args.summary, classification)
    if args.json or not args.github_output:
        print(json.dumps(classification.as_dict(), indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
