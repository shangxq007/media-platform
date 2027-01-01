"""Repository-root admission and local staged-content checks."""
import argparse
import os
import re
import subprocess
import sys

# Each policy change needs review by the consumer's owner. Review the matching fixtures with the policy.
REQUIRED = {
    # Repository maintainers: instruction and project discovery
    "AGENTS.md": "100644",
    "README.md": "100644",
    ".gitignore": "100644",
    # Build maintainers: Gradle project and wrapper
    "build.gradle.kts": "100644",
    "settings.gradle.kts": "100644",
    "gradle.properties": "100644",
    "gradlew": "100755",
    # Runtime maintainers: root build context, example and distinct Compose entry points
    ".dockerignore": "100644",
    ".env.example": "100644",
    "Dockerfile": "100644",
    "docker-compose.yml": "100644",
    "docker-compose.dev.yml": "100644",
    "docker-compose.authentik.yml": "100644",
    "docker-compose.local-postgres.yml": "100644",
}
CONDITIONAL = {
    ".sdkmanrc": "100644",  # Developer tooling: sdk env
    ".tool-versions": "100644",  # Developer tooling: asdf
    "flake.nix": "100644",  # Developer tooling: nix develop
    ".pre-commit-config.yaml": "100644",  # Local verification: pre-commit
    "renovate.json": "100644",  # Dependency maintainers: Renovate discovery
}
# Owners review changes with the path owner in CODEOWNERS. The build checks
# these paths against settings.gradle.kts, including the nested graph project.
PROJECT_PATHS = {
    "ai-module": "modules/intelligence/ai-module",
    "artifact-module": "modules/assets/artifact-module",
    "audio-module": "modules/editing/audio-module",
    "audit-compliance-module": "modules/operations/audit-compliance-module",
    "audit-contract-module": "foundation/contracts/audit-contract-module",
    "billing-module": "modules/operations/billing-module",
    "bmf-provider-module": "providers/bmf-provider-module",
    "bmf-provider-plugin-module": "providers/bmf-provider-plugin-module",
    "color-image-module": "modules/rendering/color-image-module",
    "composition-module": "modules/editing/composition-module",
    "delivery-module": "modules/delivery/delivery-module",
    "entitlement-module": "modules/access/entitlement-module",
    "ffmpeg-provider-module": "providers/ffmpeg-provider-module",
    "font-text-module": "modules/rendering/font-text-module",
    "identity-access-module": "modules/access/identity-access-module",
    "media-capability-contracts": "foundation/contracts/media-capability-contracts",
    "media-execution-plan-module": "modules/rendering/media-execution-plan-module",
    "media-module": "modules/assets/media-module",
    "observability-module": "modules/operations/observability-module",
    "operation-module": "modules/editing/operation-module",
    "outbox-event-module": "modules/delivery/outbox-event-module",
    "platform-algorithms:graph": "foundation/platform-algorithms/graph",
    "platform-app": "applications/platform-app",
    "platform-distribution": "applications/platform-distribution",
    "policy-governance-module": "modules/access/policy-governance-module",
    "prompt-module": "modules/intelligence/prompt-module",
    "provider-plugin-runtime-module": "providers/provider-plugin-runtime-module",
    "remote-render-worker": "applications/remote-render-worker",
    "render-module": "modules/rendering/render-module",
    "render-plan-contracts": "foundation/contracts/render-plan-contracts",
    "sandbox-isolation-module": "modules/execution/sandbox-isolation-module",
    "sandbox-worker": "applications/sandbox-worker",
    "secrets-config-module": "foundation/secrets-config-module",
    "shared-kernel": "foundation/shared-kernel",
    "social-publish-module": "modules/delivery/social-publish-module",
    "storage-module": "modules/assets/storage-module",
    "timeline-module": "modules/editing/timeline-module",
    "typed-schema-module": "foundation/typed-schema-module",
    "usage-contract-module": "foundation/contracts/usage-contract-module",
    "user-analytics-module": "modules/operations/user-analytics-module",
    "worker-fabric-module": "modules/execution/worker-fabric-module",
    "workflow-module": "modules/execution/workflow-module",
}
MAPPINGS = {**PROJECT_PATHS, "platform-algorithms": "foundation/platform-algorithms"}
GROUPS = {"applications", "modules", "providers", "foundation", "testing"}
LEAVES = {*PROJECT_PATHS.values(), "testing/test-assets", "testing/test-conformance-support"}
DIRECTORIES = GROUPS | {
    ".github", ".semgrep", ".vscode", "contracts", "docs", "formal", "frontend", "gitops",
    "governance", "gradle", "infra", "k8s", "policies", "scripts",
}


def admitted(path):
    return (path.partition("/")[0] not in GROUPS
            or path == "foundation/platform-algorithms/README.md"
            or any(path.startswith(leaf + "/") for leaf in LEAVES))


EDITOR = {".vscode/extensions.json", ".vscode/settings.example.json"}


def validate_policy():
    names = [*REQUIRED, *CONDITIONAL, *DIRECTORIES]
    if (len(set(n.casefold() for n in names)) != len(names)
            or any(not re.fullmatch(r"[A-Za-z0-9_.-]+", n)
                   or n in {".", "..", ".git", ".gradle", "build", ".env"}
                   or n.endswith(".class") or (n.startswith(".env.") and n != ".env.example")
                   for n in names)):
        raise ValueError("ambiguous or unsafe root policy")


SECRET = re.compile(rb"AKIA[0-9A-Z]{16}|-{5}BEGIN[^\n]*PRIVATE KEY-----")
WARN = re.compile(rb"OpenCue[ ]Provider|Remotion[ ]production|Spring AI[ ]active|Artifact DAG[ ]runtime")


def git(*args):
    return subprocess.check_output(["git", "--no-replace-objects", *args])


def records(*args):
    parts = git(*args).split(b"\0")
    if parts.pop():
        raise ValueError("truncated Git inventory")
    return parts


def inventory(commit):
    if commit is None:
        rows = records("ls-files", "--stage", "--full-name", "-z")
    else:
        if not re.fullmatch(r"[a-f0-9]{40}(?:[a-f0-9]{24})?", commit):
            raise ValueError("expected full commit ID")
        if git("rev-parse", "--verify", "HEAD^{commit}").strip() != commit.encode():
            raise ValueError("commit differs from checkout")
        rows = records("ls-tree", "--full-tree", "-r", "-t", "-z", commit)
    for row in rows:
        meta, name = row.split(b"\t", 1)
        mode, second, third = meta.decode("ascii").split()
        if commit is None:
            if third != "0":
                raise ValueError("unmerged index entry " + ascii(name))
            oid = second
        else:
            if second == "tree":
                if mode != "040000" or os.fsdecode(name.partition(b"/")[0]) not in DIRECTORIES:
                    raise ValueError("unexpected directory " + ascii(name))
                continue
            if second != "blob":
                raise ValueError("unexpected object " + ascii(name))
            oid = third
        yield os.fsdecode(name), mode, oid


def safe_example(data):
    for line in data.decode("utf-8").splitlines():
        commented = line.lstrip().startswith("#")
        text = line.lstrip("# \t")
        if not text or (commented and "=" not in text):
            continue
        pair = re.fullmatch(r"([A-Z][A-Z0-9_]*)=([^\s]*)", text)
        if not pair:
            return False
        key, value = pair.groups()
        if re.search("PASSWORD|PASSWD|PASS|PWD|KEY|SECRET|TOKEN|CREDENTIAL|AUTH|COOKIE|SIGNATURE", key):
            if not value or value in {"change-me-in-local-env", "change-me-local-dev-only"}:
                continue
            if commented and (key, value) in {("EXAMPLE_API_KEY", "your-api-key-here"),
                                             ("EXAMPLE_SECRET", "your-secret-here")}:
                continue
            return False
    return True


BASELINE_OID = "f39de95612f501e7b0d27e7c7915214988d4a9e5"
BASELINE = "applications/platform-app/src/main/resources/db/migration/V1__baseline.sql"


def changed_paths(commit):
    if commit is None:
        compare = ["--cached"]
    else:
        base = os.environ.get("GITHUB_BASE_SHA")
        if not base or not base.strip("0"):
            parents = git("rev-list", "-1", "--parents", commit).split()[1:]
            if not parents:
                return set()
            base = parents[0].decode()
        if not re.fullmatch(r"[a-f0-9]{40}(?:[a-f0-9]{24})?", base):
            raise ValueError("invalid event base")
        compare = [base, commit]
    return {os.fsdecode(p) for p in records("diff", *compare, "--name-only", "--no-renames", "-z", "--")}


def read_blob(process, oid):
    process.stdin.write(oid.encode() + b"\n")
    process.stdin.flush()
    identity, kind, size = process.stdout.readline().split()
    if kind != b"blob" or identity.decode() != oid:
        raise ValueError("unexpected blob")
    data = process.stdout.read(int(size))
    if len(data) != int(size) or process.stdout.read(1) != b"\n":
        raise ValueError("truncated blob")
    return data


def check(commit):
    with subprocess.Popen(["git", "--no-replace-objects", "cat-file", "--batch"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
        result = inspect(commit, process)
        process.stdin.close()
        if process.wait():
            raise ValueError("blob read failed")
        return result


def inspect(commit, process):
    validate_policy()
    policy = {**REQUIRED, **CONDITIONAL}
    entries = list(inventory(commit))
    changed = changed_paths(commit)
    root = set()
    directories = set()
    paths = set()
    errors = []
    baselines = [(p, m, oid) for p, m, oid in entries if p.endswith("/V1__baseline.sql")]
    if baselines != [(BASELINE, "100644", BASELINE_OID)]:
        errors.append("protected Flyway baseline")
    for path, mode, oid in entries:
        name = path.rsplit("/", 1)[-1]
        top = name == path
        paths.add(path)
        if not top:
            directory = path.partition("/")[0]
            directories.add(directory)
            if (directory not in DIRECTORIES or not admitted(path) or mode not in {"100644", "100755"}
                    or (directory == ".vscode" and (path not in EDITOR or mode != "100644"))
                    or name.endswith(".class") or name == ".env"
                    or (name.startswith(".env.") and path not in {
                        "frontend/.env.oidc.example", "infra/lab/rustfs/.env.example"})):
                errors.append("unexpected path or mode " + ascii(path))
                continue
        if top:
            root.add(path)
            if policy.get(path) != mode:
                errors.append("unapproved name or mode " + ascii(path))
                continue
        elif (name in {"AGENT_TASK.md", "ARCHITECTURE_MAP_LINKS.md"}
              or (path in changed and name.startswith(".env."))):
            errors.append("protected path " + ascii(path))
            continue
        elif commit is None and path not in changed:
            continue
        data = read_blob(process, oid)
        if top:
            text = data.decode("utf-8")
            if path == "settings.gradle.kts":
                configured = [p.lstrip(":") for block in re.findall(r"(?m)^\s*include\s*\(([^)]*)\)", text)
                              for p in re.findall(r'"([^"]+)"', block)]
                mappings = re.findall(r'(?m)^project\(":(.*?)"\)\.projectDir = file\("(.*?)"\)$', text)
                if (sorted(configured) != sorted(PROJECT_PATHS)
                        or sorted(mappings) != sorted(MAPPINGS.items())
                        or text.count("projectDir") != len(mappings)
                        or re.search(r"\binclude(?:Build|Flat)\b", text)):
                    errors.append("review project roots against Gradle includes")
            if (b"\0" in data or re.search(rb"://[^\s/]+:[^\s/]+@", data)
                    or (path == ".env.example" and not safe_example(data))):
                errors.append("unsafe root content " + ascii(path))
        elif b"\0" in data:
            continue
        if (top or ("test" not in path.lower() and not path.endswith(".md"))) and SECRET.search(data):
            errors.append("possible credential in " + ascii(path))
        if (path in changed and not path.endswith((".md", ".txt"))
                and "semgrep" not in path.lower() and WARN.search(data)):
            print("Review wording in", ascii(path), file=sys.stderr)
    errors.extend("missing " + ascii(path) for path in sorted(REQUIRED.keys() - root))
    errors.extend("stale directory " + ascii(name) for name in sorted(DIRECTORIES - directories))
    builds = {p for p in paths if p.rsplit("/", 1)[-1] in {"build.gradle", "build.gradle.kts"}}
    expected = {"build.gradle.kts"} | {p + "/build.gradle.kts" for p in PROJECT_PATHS.values()}
    errors.extend("unexpected or missing build " + ascii(p) for p in sorted(builds ^ expected))
    if not commit:
        for entry in os.scandir("."):
            if entry.name != ".git" and entry.name not in root and entry.name not in directories:
                print("Local only (ignored or untracked)", ascii(entry.name), file=sys.stderr)
    for error in errors:
        print(error, file=sys.stderr)
    print("Root and local guards", "BLOCKED" if errors else "PASS")
    return int(bool(errors))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(allow_abbrev=False)
    parser.add_argument("--commit")
    args = parser.parse_args()
    try:
        sys.exit(check(args.commit))
    except (ValueError, subprocess.CalledProcessError, OSError):
        sys.exit("Cannot verify repository inventory or content")
