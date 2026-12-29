#!/usr/bin/env bash
# Offline source checks and Docker Compose v2 config only. Do not load a
# developer's .env, select a live project or print expanded configuration.
set -euo pipefail
unset CDPATH
cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
if (( $# )); then
    echo "Usage: scripts/infra-validate.sh" >&2
    exit 2
fi

for script in scripts/{generate-jooq,local-docker-test,infra-validate,smoke-local}.sh; do
    bash -n "$script"
done
for file in Dockerfile remote-render-worker/Dockerfile sandbox-worker/Dockerfile \
            frontend/Dockerfile infra/docker/Dockerfile.ffmpeg-worker; do
    [[ -f "$file" && ! -L "$file" ]] || { echo "Unsafe Dockerfile" >&2; exit 1; }
    grep -q '^FROM ' "$file" || { echo "Missing FROM in $file" >&2; exit 1; }
done
for file in .dockerignore frontend/.dockerignore .env.example \
            infra/opentofu/environments/local/{main.tf,variables.tf,terraform.tfvars.example}; do
    [[ ! -L "$file" && -f "$file" && -s "$file" ]] || { echo "Missing or unsafe $file" >&2; exit 1; }
done
grep -Eq 'change-me|EXAMPLE_|your-' .env.example || { echo "Check example placeholders" >&2; exit 1; }
for file in .env .env.local infra/lab/rustfs/.env; do
    git check-ignore -q -- "$file" || { echo "Check ignore rules for $file" >&2; exit 1; }
done

# Keep the effective configuration in memory. Run only version/config, with no
# user config, inherited overrides, default engine socket or project .env.
exec python3 -I -B - <<'PY'
from fnmatch import fnmatchcase
import json
import os
import posixpath
from pathlib import Path
import re
import shlex
import stat
import subprocess
import sys
import tempfile

try:
    import yaml
except ImportError:
    sys.exit("PyYAML required for offline input checks")

ROOT = Path.cwd()
PROJECT = "mp-config"
APP = "docker-compose.yml"
DEV = "docker-compose.dev.yml"
PG = "docker-compose.local-postgres.yml"
AUTH = "docker-compose.authentik.yml"
LAB = "infra/lab/rustfs/docker-compose.yml"
CASES = ((APP, False), (DEV, False), (DEV, True), (PG, False), (AUTH, False), (LAB, False))
# Reuse the Authentik default alongside three separately named, remapped
# projects. Ask Compose to expand those overrides, without binding a socket.
PORT_KEYS = {5432: "POSTGRES_PORT", 9000: "RUSTFS_API_PORT", 9001: "RUSTFS_CONSOLE_PORT"}
JOINT = (
    (DEV, True, "mp-joint-dev", {9000: 9100}),
    (PG, False, "mp-joint-pg", {5432: 55432}),
    (LAB, False, "mp-joint-lab", {9000: 9200, 9001: 9201}),
)
INPUTS = dict(
    POSTGRES_PASSWORD="test-db", SPRING_FLYWAY_PASSWORD="test-migration",
    SPRING_DATASOURCE_PASSWORD="test-api", WORKER_DATASOURCE_PASSWORD="test-worker",
    APP_JWT_SECRET="test-jwt", STRIPE_WEBHOOK_SECRET="test-webhook",
    SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI="https://issuer.invalid/",
    APP_REMOTE_WORKER_API_KEY="test-remote", APP_REMOTE_WORKER_INCARNATION_ID="test-id",
    RUSTFS_ACCESS_KEY="test-access", RUSTFS_SECRET_KEY="test-secret",
    AUTHENTIK_POSTGRESQL__PASSWORD="test-auth-db", AUTHENTIK_SECRET_KEY="test-auth-server",
)


class Invalid(Exception):
    """Only static, non-sensitive diagnostics cross this boundary."""


def require(ok, reason):
    if not ok:
        raise Invalid(reason)


def compose(home, *args, **overrides):
    env = dict(INPUTS, PATH=os.environ["PATH"], HOME=home, DOCKER_CONFIG=home,
               DOCKER_HOST="unix://" + home + "/unused.sock", COMPOSE_DISABLE_ENV_FILE="1", **overrides)
    try:
        result = subprocess.run(["docker", "compose", *args], env=env, capture_output=True,
                                stdin=subprocess.DEVNULL, timeout=30)
    except FileNotFoundError:
        raise Invalid("Docker CLI with Compose v2 required") from None
    if result.returncode:
        print("Compose command failed (output withheld)", file=sys.stderr)
        sys.exit(result.returncode if result.returncode > 0 else 128 - result.returncode)
    return result.stdout


def source(path, directory=False):
    # lstat every checkout component before following any of its children.
    item = ROOT
    for part in Path(path).parts:
        require(part not in ("/", ".."), "unsafe source")
        item /= part
        try:
            metadata = item.lstat()
        except FileNotFoundError:
            raise Invalid("missing source") from None
        require(not stat.S_ISLNK(metadata.st_mode), "symlink in source")
    if directory:
        require(stat.S_ISDIR(metadata.st_mode), "expected mount directory")
    else:
        require(stat.S_ISREG(metadata.st_mode) and metadata.st_nlink == 1 and metadata.st_size,
                "expected nonempty, unaliased regular file")
    return item


# Consult the decoded YAML before giving a path to Compose. These self-contained
# files need neither includes nor host-file imports. Check even inactive services.
SERVICE_FIELDS = {"image", "build", "profiles", "ports", "environment", "healthcheck",
                  "command", "entrypoint", "volumes", "depends_on", "networks"}


def check_manifest(path):
    try:
        document = yaml.compose(source(path).read_text(), Loader=yaml.SafeLoader)
    except (yaml.YAMLError, ValueError, RecursionError):
        raise Invalid("invalid Compose YAML") from None

    seen = set()

    def inspect(node):
        # Do not follow aliases, merge keys, custom tags or ambiguous mappings.
        require(id(node) not in seen, "indirect input")
        seen.add(id(node))
        if isinstance(node, yaml.MappingNode):
            require(node.tag == "tag:yaml.org,2002:map", "indirect input")
            keys = set()
            for key, value in node.value:
                require(isinstance(key, yaml.ScalarNode) and key.tag == "tag:yaml.org,2002:str"
                        and key.value not in keys and "$" not in key.value and key.value not in
                        {"env_file", "label_file", "include", "extends", "configs", "secrets", "file"},
                        "indirect input")
                keys.add(key.value)
                inspect(value)
        elif isinstance(node, yaml.SequenceNode):
            require(node.tag == "tag:yaml.org,2002:seq", "indirect input")
            for child in node.value:
                inspect(child)
        else:
            require(isinstance(node, yaml.ScalarNode) and node.tag in
                    {"tag:yaml.org,2002:" + name for name in ("str", "null", "bool", "int")}
                    and ".env" not in node.value, "indirect input")

    inspect(document)
    require(isinstance(document, yaml.MappingNode), "invalid Compose YAML")
    top = {key.value: value for key, value in document.value}
    require(set(top) == {"services", "volumes"} and isinstance(top["services"], yaml.MappingNode),
            "indirect input")
    if path == DEV:
        services = yaml.safe_load(source(path).read_text())["services"]
        runtime = "/opt/media-platform/ffmpeg-v2"
        role = services.get("render-worker")
        require(isinstance(role, dict) and role.get("volumes") == [
            dict(type="bind", source=runtime, target=runtime, read_only=True, bind={"create_host_path": False})
        ] and role["volumes"][0]["read_only"] is True
            and role["volumes"][0]["bind"]["create_host_path"] is False, "wrong declared Worker runtime mount")
    for _, service in top["services"].value:
        require(isinstance(service, yaml.MappingNode) and
                all(key.value in SERVICE_FIELDS for key, _ in service.value),
                "unsafe service override")


WORKER_FILE = "infra/docker/Dockerfile.ffmpeg-worker"


class Stage(dict):
    """Keep source order alongside the per-instruction values."""

    def __init__(self):
        super().__init__()
        self.order = []

    def add(self, op, value):
        self.setdefault(op, []).append(value)
        # Adjacent runtime metadata can be rearranged without moving a
        # WORKDIR, USER, COPY, RUN or the command across it.
        if op in {"EXPOSE", "ENV", "HEALTHCHECK"}:
            if self.order[-1:] == ["META"]:
                return
            op = "META"
        self.order.append(op)

    def check_order(self, recipe):
        require(self.order == recipe.split(), "unsafe Dockerfile instruction order")


def docker_stages(path):
    # Parse only the instruction forms used by the checked-in Dockerfiles.
    # Comments and unrelated stages cannot satisfy a runtime contract.
    require(not os.path.lexists(path + ".dockerignore"), "unexpected Dockerfile ignore override")
    stages = {}
    current = None
    preamble = []
    physical = source(path).read_text().splitlines()
    require(not any(re.match(r"\s*#\s*(syntax|escape)\s*=", line, re.I) for line in physical),
            "unsupported Dockerfile directive")
    lines = [line.strip() for line in physical if line.strip() and not line.lstrip().startswith("#")]
    # Never infer an ENV or shell separator when the Dockerfile actually
    # joins two words. Accept only whitespace-delimited continuations.
    require(all(re.fullmatch(r"[^\\]*(?:[ \t]\\)?", line) for line in lines),
            "invalid standalone Temporal FFmpeg worker continuation" if path == WORKER_FILE
            else "unsupported Dockerfile continuation")
    for line in "\n".join(lines).replace("\\\n", " ").splitlines():
        parts = line.split(None, 1)
        require(len(parts) == 2, "unsupported Dockerfile instruction")
        op, value = parts[0].upper(), parts[1]
        if op == "FROM":
            match = re.fullmatch(r"(\S+)(?:\s+AS\s+([\w-]+))?", value, re.I)
            require(match and match[2] not in stages, "ambiguous build stage")
            current = stages[match[2]] = Stage()
            value = match[1]
        elif current is None and op == "ARG":
            preamble.append(value)
            continue
        require(current is not None and op in {"FROM", "ARG", "ENV", "USER", "WORKDIR", "RUN", "COPY",
                                               "EXPOSE", "HEALTHCHECK", "ENTRYPOINT", "CMD"},
                "unsupported Dockerfile instruction")
        current.add(op, value)
    if path == WORKER_FILE:
        require(len(preamble) == 1 and re.fullmatch(
            r"BASE_IMAGE=docker\.io/library/eclipse-temurin@sha256:[0-9a-f]{64}", preamble[0]),
            "invalid standalone Temporal FFmpeg worker base")
    else:
        require(not preamble, "unsupported build argument")
    return stages


def check_runtime(stage, user, ports, entry, command="ENTRYPOINT"):
    require(stage.get("USER", [])[-1:] == [user] and stage.get("EXPOSE", []) == ports
            and len(stage.get(command, [])) == 1 and json.loads(stage[command][0]) == entry
            and not ({"CMD", "ENTRYPOINT"} - {command}).intersection(stage),
            "wrong runtime user, ports or command")


def build_environment(stage, reason="unsupported ENV instruction"):
    pairs = [pair.partition("=") for line in stage.get("ENV", []) for pair in shlex.split(line)]
    env = {key: value for key, _, value in pairs}
    require(len(env) == len(pairs) and all(key and sep for key, sep, _ in pairs), reason)
    return env


def check_preparation(stage, commands):
    # Match the supported preparation steps as data. The process user
    # and artifacts must be ready before ownership or privilege changes.
    require([line.split() for line in stage.get("RUN", [])] == [line.split() for line in commands],
            "wrong container preparation steps")


def check_backend_steps(build, runtime, module):
    install = "apt-get update && apt-get install -y --no-install-recommends "
    cleanup = " ".join(("&&", "rm", "-rf", "/var/lib/apt/*"))
    if module == "platform-app":
        build.check_order("FROM WORKDIR RUN COPY RUN")
        require(build["RUN"][0].split() == (install + "gcc libc6-dev && command -v cc "
                + " ".join(("&&", "rm", "-rf", "/var/lib/apt/lists/*"))).split(), "missing native compiler")
        runtime.check_order("FROM WORKDIR RUN RUN RUN USER COPY META ENTRYPOINT")
        check_preparation(runtime, [
            install + "curl ffmpeg bubblewrap && chmod 0755 /usr/bin/bwrap "
            "&& test -x /usr/bin/ffprobe && test -x /usr/bin/ffmpeg "
            "&& /usr/bin/bwrap --version " + cleanup,
            "groupadd --gid 10001 spring && useradd --uid 10001 --gid 10001 spring",
            "install -d -m 0750 -o spring -g spring /data/storage /data/platform",
        ])
        probe = "curl -f http://localhost:8080/healthz || exit 1"
    elif module == "remote-render-worker":
        build.check_order("FROM WORKDIR COPY RUN")
        runtime.check_order("FROM RUN RUN WORKDIR COPY RUN COPY USER META ENTRYPOINT")
        check_preparation(runtime, [
            install + "curl " + cleanup,
            "groupadd -g 10002 worker && useradd -u 10002 -g 10002 -d /app worker",
            "chown root:root /app /app/app.jar && chmod 0755 /app && chmod 0644 /app/app.jar",
        ])
        probe = '["sh", "/app/healthcheck.sh"]'
    else:
        build.check_order("FROM WORKDIR COPY RUN")
        runtime.check_order("FROM RUN RUN WORKDIR COPY RUN USER META ENTRYPOINT")
        check_preparation(runtime, [
            "groupadd --gid 10003 sandbox && useradd --uid 10003 --gid 10003 sandbox",
            install + "python3 bubblewrap && chmod 0755 /usr/bin/bwrap "
            "&& ln -sf /usr/bin/python3 /usr/bin/python " + cleanup,
            "mkdir -p /tmp/sandbox && chown -R sandbox:sandbox /tmp/sandbox",
        ])
        probe = """python3 -c "import urllib.request; urllib.request.urlopen('http://localhost:8091/v1/sandbox/healthz')" || exit 1"""
    checks = runtime.get("HEALTHCHECK", [])
    timing = "--interval=10s --timeout=3s --retries=3"
    if module != "remote-render-worker":
        timing += " --start-period=" + ("30s" if module == "platform-app" else "15s")
    require(len(checks) == 1 and " ".join(checks[0].split()) == f"{timing} CMD {probe}",
            "wrong image health command")


def check_builds():
    for path, module, user, port in (("Dockerfile", "platform-app", "spring:spring", "8080"),
                                     ("remote-render-worker/Dockerfile", "remote-render-worker", "worker", "8090"),
                                     ("sandbox-worker/Dockerfile", "sandbox-worker", "sandbox:sandbox", "8091")):
        stages = docker_stages(path)
        remote = module == "remote-render-worker"
        order = ["build", "dev-tools", "runtime", "provisioned", "development", "release"] if remote else ["build", None]
        require(list(stages) == order, "wrong build stages")
        build = stages["build"]
        require(build["FROM"][0].startswith("gradle:") and build.get("WORKDIR") == ["/workspace"] and build.get("COPY") == [". ."] and
                build.get("RUN", [])[-1:] == [f"./gradlew :{module}:stageContainerJar --no-daemon"],
                "wrong build module")
        runtime = stages["runtime" if remote else None]
        sandbox = module == "sandbox-worker"
        jar = "app.jar" if sandbox else "/app/app.jar"
        copies = [f"--from=build /workspace/{module}/build/container/app.jar {jar}"]
        if remote:
            copies.append("remote-render-worker/healthcheck.sh /app/healthcheck.sh")
        base_env = {"JAVA_OPTS": "", "SPRING_PROFILES_ACTIVE": "preview"} if module == "platform-app" else {}
        require(re.fullmatch(r"eclipse-temurin:[\w.-]+-jre-[\w.-]+", runtime["FROM"][0])
                and runtime.get("WORKDIR") == ["/app"] and runtime.get("COPY") == copies
                and build_environment(runtime) == base_env,
                "wrong runtime artifact or role")
        check_runtime(runtime, user, [port], ["java", "-jar", "/app/app.jar"] if sandbox else
                      ["sh", "/app/healthcheck.sh", "--start"] if remote else
                      ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"])
        check_backend_steps(build, runtime, module)
        if remote:
            dev = stages["provisioned"]
            tools = stages["dev-tools"]
            require(tools["FROM"] == ["build"] and
                    tools.get("RUN") == ["./gradlew :ffmpeg-provider-module:jar --no-daemon"]
                    and stages["development"] == {"FROM": ["provisioned"]}
                    and stages["release"] == {"FROM": ["provisioned"]} and dev["FROM"] == ["runtime"]
                    and dev.get("USER", [])[-1:] == ["worker"] and set(dev) <= {"FROM", "USER", "RUN", "COPY", "ENV"}
                    and dev.get("COPY") == [
                        "--from=dev-tools /workspace/ffmpeg-provider-module/build/libs/ffmpeg-provider-plugin-1.4.0.jar /app/plugins/",
                        "--from=dev-tools /workspace/ffmpeg-provider-module/src/main/resources/ffmpeg-runtime-v2.sha256 /app/ffmpeg-runtime-v2.sha256"]
                    and build_environment(dev) == {
                        "APP_REMOTE_WORKER_PLUGINS_DIRECTORY": "/app/plugins",
                        "APP_REMOTE_WORKER_EXECUTABLES_MEDIA_TRANSCODE_FFMPEG":
                            "/opt/media-platform/ffmpeg-v2/ffmpeg",
                        "APP_REMOTE_WORKER_FONT": "/opt/media-platform/ffmpeg-v2/font.otf"},
                    "wrong remote development role")
            tools.check_order("FROM RUN")
            dev.check_order("FROM USER RUN COPY COPY META USER")
            require(dev["USER"] == ["root", "worker"], "wrong development user")
            check_preparation(dev, ["apt-get update && apt-get install -y --no-install-recommends bubblewrap "
                                    "&& chmod 0755 /usr/bin/bwrap " +
                                    " ".join(("&&", "rm", "-rf", "/var/lib/apt/lists/*"))])
    frontend = docker_stages("frontend/Dockerfile")
    require(list(frontend) == [None] and frontend[None]["FROM"][0].startswith("node:"), "wrong frontend context")
    require(frontend[None].get("COPY") == ["package.json package-lock.json ./", "--chown=node:node . ."]
            and frontend[None].get("RUN", [])[:1] == ["npm ci --no-audit --no-fund"],
            "wrong frontend build inputs")
    check_runtime(frontend[None], "node", ["3000"], ["npm", "run", "dev", "--", "--host", "0.0.0.0"], "CMD")
    frontend[None].check_order("FROM WORKDIR COPY RUN COPY RUN USER META CMD")
    require(frontend[None]["WORKDIR"] == ["/app"] and not build_environment(frontend[None])
            and "HEALTHCHECK" not in frontend[None],
            "wrong frontend workspace")
    check_preparation(frontend[None], ["npm ci --no-audit --no-fund", "chown node:node /app /app/node_modules"])
    check_worker()


def check_worker():
    # Only the existing non-web worker recipe is supported. Reject additional
    # launch inputs (including JVM options, Spring JSON, config or class paths)
    # even if PLATFORM_RUNTIME_ROLE itself still says WORKER.
    reason = "invalid standalone Temporal FFmpeg worker"
    stages = docker_stages(WORKER_FILE)
    require(list(stages) == [None], "wrong FFmpeg stages")
    worker = stages[None]
    check_runtime(worker, "spring:spring", [], ["java", "-jar", "/app/platform-ffmpeg-worker.jar"])
    require(set(worker) == {"FROM", "ARG", "USER", "RUN", "COPY", "ENV", "ENTRYPOINT"}
            and worker["FROM"] == ["${BASE_IMAGE}"] and worker["USER"] == ["0", "spring:spring"]
            and worker["COPY"] == ["platform-ffmpeg-worker.jar /app/platform-ffmpeg-worker.jar"], reason)
    require(len(worker["ARG"]) == 2 and all(
        re.fullmatch(key + r"=[a-zA-Z0-9.:+_~-]+", arg)
        for key, arg in zip(("FFMPEG_VERSION", "BUBBLEWRAP_VERSION"), worker["ARG"])), reason)
    require(build_environment(worker, reason) == {
        "SPRING_PROFILES_ACTIVE": "dev,temporal,ffmpeg-worker",
        "SPRING_MAIN_WEB_APPLICATION_TYPE": "none",
        "SPRING_TEMPORAL_START_WORKERS": "true",
        "PLATFORM_RUNTIME_ROLE": "WORKER",
        "APP_TEMPORAL_TASK_QUEUE": "media-platform-tasks",
        "FFMPEG_WORKER_BWRAP_PATH": "/usr/bin/bwrap",
        "FFMPEG_WORKER_FFMPEG_PATH": "/usr/bin/ffmpeg",
        "FFMPEG_WORKER_FFPROBE_PATH": "/usr/bin/ffprobe",
    }, reason)
    # Compare the three preparation commands as data. A later RUN could
    # otherwise replace java, the JAR, or application configuration.
    require([line.split() for line in worker["RUN"]] == [
        ["apt-get", "update", "&&", "apt-get", "install", "-y", "--no-install-recommends",
         "ffmpeg=${FFMPEG_VERSION}", "bubblewrap=${BUBBLEWRAP_VERSION}",
         "&&", "rm", "-rf", "/var/lib/apt/lists/*", "/var/cache/apt/*",
         "&&", "test", "-x", "/usr/bin/ffmpeg", "&&", "test", "-x", "/usr/bin/ffprobe",
         "&&", "test", "-x", "/usr/bin/bwrap"],
        ["groupadd", "--system", "spring", "&&", "useradd", "--system", "--gid", "spring", "--uid", "10001", "spring"],
        ["chown", "spring:spring", "/app/platform-ffmpeg-worker.jar"],
    ], reason)
    worker.check_order("FROM USER ARG ARG RUN RUN COPY RUN USER META ENTRYPOINT")


def ignore_rules(path):
    # Linux Docker ignore files clean each pattern, including the path
    # following a negation. Preserve order and limit syntax to these recipes.
    result = []
    for raw in source(path).read_text(encoding="utf-8-sig").split("\n"):
        if raw.startswith("#") or not raw.strip():
            continue
        pattern = raw.strip()
        negate = pattern.startswith("!")
        if negate:
            pattern = pattern[1:].strip()
        require(pattern and not any(c in pattern for c in "\\[]\0"),
                "unsupported Docker ignore syntax")
        pattern = posixpath.normpath(pattern).lstrip("/")
        if pattern in ("", "."):
            continue
        require(not pattern.startswith("!") and all(
            part != ".." and (part == "**" or "**" not in part) for part in pattern.split("/")),
            "unsupported Docker ignore path")
        result.append(("!" if negate else "") + pattern)
    return result


def matches_path_or_parent(pattern, path):
    # A bare ** can consume zero or more components, including a middle
    # segment (gradle/**/wrapper). * and ? never cross a separator.
    parts = path.split("/")
    lengths = {0}
    tokens = pattern.split("/")
    for index, token in enumerate(tokens):
        if token == "**":
            # A trailing slash and ** need a child. A file matching only
            # the preceding segment has no children to exclude.
            first = min(lengths) + int(index == len(tokens) - 1)
            lengths = set(range(first, len(parts) + 1))
        else:
            lengths = {n + 1 for n in lengths if n < len(parts) and fnmatchcase(parts[n], token)}
        if not lengths:
            return False
    return True


# The Gradle builders COPY the repository root. The provider script and the
# two ledgers are read during configuration, before stageContainerJar runs.
ROOT_INPUTS = {
    "gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties",
    "gradle.properties", "settings.gradle.kts", "build.gradle.kts", "gradle/provider-implementation.gradle.kts",
    "governance/TEST_EXECUTION_TOPOLOGY_LEDGER.tsv", "governance/TEST_EXECUTION_CANDIDATE_ENROLLMENT.tsv",
    "remote-render-worker/healthcheck.sh", "bmf-provider-module/src/main/c/picture_sampling.c",
    "sandbox-isolation-module/src/main/java/com/example/platform/sandbox/SandboxCancellation.java",
    "contracts/composition/version-range-v1.json",
    "platform-app/src/main/java/com/example/platform/PlatformApplication.java",
    "platform-app/src/main/java/com/example/platform/DatabaseMigration.java",
    "platform-app/src/main/resources/static/index.html",
    "remote-render-worker/src/main/java/com/example/platform/remoterender/RemoteRenderWorkerApplication.java",
    "sandbox-worker/src/main/java/com/example/platform/sandbox/worker/SandboxWorkerApplication.java",
    "ffmpeg-provider-module/src/main/java/com/example/platform/ffmpeg/FfmpegProviderPlugin.java",
    "ffmpeg-provider-module/src/main/resources/plugin.properties",
    "ffmpeg-provider-module/src/main/resources/ffmpeg-runtime-v2.sha256",
}
# Roots named by Gradle invocations in these Dockerfiles. Follow project
# dependencies from them, including API, compile-only and runtime edges.
GRADLE_ROOTS = {"platform-app", "remote-render-worker", "sandbox-worker", "ffmpeg-provider-module",
                "bmf-provider-module"}


def gradle_inputs():
    # Read only the literal default includes and project references used by
    # this checkout. Do not evaluate Kotlin or resolve external dependencies.
    settings = source("settings.gradle.kts").read_text()
    settings = re.sub(r"//[^\n]*", "", settings)
    settings = re.sub(r"\bif\s*\(includeHoldModules\)\s*\{[^{}]*\}", "", settings)
    name = r'[a-zA-Z0-9_-]+(?::[a-zA-Z0-9_-]+)*'
    includes = re.findall(r"\binclude\s*\(([^()]*)\)", settings)
    require(len(includes) == len(re.findall(r"\binclude\s*\(", settings)), "unsupported project inclusion")
    projects = set()
    for group in includes:
        for item in group.rstrip().removesuffix(",").split(","):
            match = re.fullmatch(r'":?(' + name + r')"', item.strip())
            require(match, "unsupported project inclusion")
            projects.add(match[1].replace(":", "/"))

    # Gradle configures all declared projects. Only production dependencies
    # need their main source trees for the selected container tasks.
    required = ROOT_INPUTS | {module + "/build.gradle.kts" for module in projects}
    visited = set()
    pending = GRADLE_ROOTS.copy()
    project = re.compile(r'\bproject\s*\(\s*(?:path\s*=\s*)?":(' + name + r')"\s*\)')
    while pending:
        module = pending.pop()
        require(module in projects, "missing project declaration")
        visited.add(module)
        build = source(module + "/build.gradle.kts").read_text()
        code = re.sub(r"//[^\n]*", "", build)
        code = re.sub(r"(?m)^[ \t]*test\w*\s*\([^\n]*", "", code)
        require(not re.search(r"\bproject\s*\(", project.sub("", code)), "unsupported project reference")
        pending.update({ref.replace(":", "/") for ref in project.findall(code)} - visited)
    # These non-module resources enter processResources from the repo root.
    resources = ["contracts/editor/editorial-templates", "contracts/editor/editorial-vocabularies"]
    return required, [module + "/src/main" for module in sorted(visited)] + resources


FRONTEND_INPUTS = {
    "package.json", "package-lock.json", "index.html", "src/main.tsx", "vite.config.ts",
    "tsconfig.json", "postcss.config.js", "tailwind.config.js",
}


def context_inputs(prefix, required, source_dirs):
    # Check the direct named inputs even if deleted. For COPY . ., also
    # check production source/resource paths present in the staged modules.
    # Only inspect names under these roots, never load workspace env files.
    def unreadable(_error):
        raise Invalid("unreadable build input directory")

    for name in required:
        source(prefix + name)
    inputs = set(required)
    for folder in source_dirs:
        tree = source(prefix + folder, directory=True)
        for parent, dirs, files in os.walk(tree, onerror=unreadable):
            dirs[:] = [p for p in dirs if not p.startswith(".") and p != "node_modules"]
            require(not any((Path(parent) / p).is_symlink() for p in dirs), "symlink in build inputs")
            for name in files:
                if name.startswith(".") or (prefix == "frontend/" and (".test." in name or ".spec." in name)):
                    continue
                # Compiled sources and packaged resources (including fonts,
                # service descriptors and licenses) need no extension allowlist.
                file = Path(parent) / name
                require(not file.is_symlink(), "symlink in build inputs")
                inputs.add(file.relative_to(ROOT / prefix).as_posix())
    return inputs


def check_included(rules, inputs, allowed_exceptions, diagnostic, *, allow_example=False):
    # Evaluate matches against each input and its parents in file order.
    # Only exact named inputs can be restored. Broad exceptions could also
    # re-include private files or local build output.
    included = set(inputs)
    for i, rule in enumerate(rules):
        if allow_example and rule == "!.env.example":
            require("**/.env.*" in rules[i + 1:], diagnostic)
        elif rule.startswith("!"):
            require(rule[1:] in allowed_exceptions, diagnostic)
            included.add(rule[1:])
        else:
            included = {path for path in included if not matches_path_or_parent(rule, path)}
    require(included == inputs, diagnostic)


def check_entry_inputs():
    # Inspect the scripts supplied by these contexts without invoking them.
    launcher = source("gradlew")
    require(launcher.stat().st_mode & stat.S_IXUSR, "non-executable Gradle launcher")
    lines = [line.strip() for line in launcher.read_text().splitlines()
             if line.strip() and not line.lstrip().startswith("#")]
    launch = ["set -- \\", '"-Dorg.gradle.appname=$APP_BASE_NAME" \\',
              '-jar "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \\', '"$@"']
    require(lines and lines[-1] == 'exec "$JAVACMD" "$@"' and
            [line for line in lines if line.startswith("exec ")] == lines[-1:] and
            lines.count(launch[0]) == 1 and lines[lines.index(launch[0]):][:len(launch)] == launch,
            "wrong Gradle launcher entry")
    probe = source("remote-render-worker/healthcheck.sh").read_text()
    require([line.strip() for line in probe.splitlines() if line.strip() and not line.lstrip().startswith("#")] == [
        'set -eu',
        'test -x /usr/bin/bwrap',
        'test -r /app/plugins/ffmpeg-provider-plugin-1.4.0.jar',
        'test -r /app/ffmpeg-runtime-v2.sha256',
        'test -x /opt/media-platform/ffmpeg-v2/ffmpeg',
        'test -x /opt/media-platform/ffmpeg-v2/ffprobe',
        'test -r /opt/media-platform/ffmpeg-v2/font.otf',
        'test -x /opt/media-platform/ffmpeg-v2/lib/ld-linux-x86-64.so.2',
        'test -x /opt/media-platform/ffmpeg-v2/lib/ffmpeg.bin',
        'test -x /opt/media-platform/ffmpeg-v2/lib/ffprobe.bin',
        'test ! -w /app',
        'test ! -w /app/plugins',
        'test ! -w /app/plugins/ffmpeg-provider-plugin-1.4.0.jar',
        'test ! -w /app/ffmpeg-runtime-v2.sha256',
        'runtime=/opt/media-platform/ffmpeg-v2',
        'test "$APP_REMOTE_WORKER_FONT" = "$runtime/font.otf"',
        'test "$APP_REMOTE_WORKER_EXECUTABLES_MEDIA_TRANSCODE_FFMPEG" = "$runtime/ffmpeg"',
        'test "$APP_REMOTE_WORKER_PLUGINS_DIRECTORY" = /app/plugins',
        'awk -v root="$runtime" \'$5 == root { count++ } $5 == root && $6 ~ /(^|,)ro(,|$)/ { ok++ } index($5, root "/") == 1 { nested++ } END { exit !(count == 1 && ok == 1 && !nested) }\' /proc/self/mountinfo',
        'echo "0ca0f89789b21fa8f3173cd2afa922781ccc49fc633e44703a27680bd37d61aa  /app/ffmpeg-runtime-v2.sha256" | sha256sum --check --strict --status',
        '(',
        'cd "$runtime"',
        'test "$(pwd -P)" = "$runtime"',
        'test -d lib',
        'entries=$(find . -mindepth 1 -printf x)',
        'expected=$(wc -l < /app/ffmpeg-runtime-v2.sha256)',
        'test "${#entries}" -eq "$((expected + 1))"',
        'invalid=$(find . -mindepth 1 ! -type f ! -path ./lib -printf x)',
        'test -z "$invalid"',
        'test ! -L lib',
        'sha256sum --check --strict --status /app/ffmpeg-runtime-v2.sha256',
        ')',
        'test -n "${APP_REMOTE_WORKER_API_KEY:-}" || exit 1',
        'if [ "${1:-}" = "--start" ]; then',
        'exec java ${JAVA_OPTS:-} -jar /app/app.jar',
        'fi',
        'test "$#" -eq 0',
        'case "${SERVER_SSL_ENABLED:-false}" in',
        'true)',
        'test -f "${APP_REMOTE_WORKER_HEALTH_CA:?missing health trust anchor}"',
        'test -r "$APP_REMOTE_WORKER_HEALTH_CA"',
        'set -- --cacert "$APP_REMOTE_WORKER_HEALTH_CA" https://127.0.0.1:8090/actuator/health ;;',
        'false) set -- http://127.0.0.1:8090/actuator/health ;;',
        '*) exit 1 ;;',
        'esac',
        'status=$(printf \'X-Worker-Api-Key: %s\\n\' "$APP_REMOTE_WORKER_API_KEY" |',
        'curl -q -fsS --noproxy \'*\' --max-time 2 --header @- --output /dev/null --write-out \'%{http_code}\' "$@")',
        'test "$status" = 200',
    ], "wrong authenticated health script")
    package = json.loads(source("frontend/package.json").read_text(), object_pairs_hook=unique_fields)
    scripts = package.get("scripts") if isinstance(package, dict) else None
    require(isinstance(scripts, dict) and scripts.get("dev") == "vite"
            and not {"predev", "postdev"}.intersection(scripts), "wrong frontend dev command")
    page = re.sub(r"<!--.*?-->", "", source("frontend/index.html").read_text(), flags=re.S)
    require(re.findall(r"<script\b[^>]*>.*?</script>", page, re.I | re.S) == [
        '<script src="/config.js"></script>', '<script type="module" src="/src/main.tsx"></script>',
    ], "wrong frontend module entry")


def check_ignore():
    root = ignore_rules(".dockerignore")
    require({"**/.env", "**/.env.*", "**/*.tfstate*", "**/*.tfvars", "**/*.jar",
             "!gradle/wrapper/gradle-wrapper.jar"} <= set(root), "missing root ignore rule")
    required, source_dirs = gradle_inputs()
    inputs = context_inputs("", required, source_dirs)
    check_entry_inputs()
    check_included(root, inputs, required, "unsafe root ignore order or excluded build input", allow_example=True)

    frontend = ignore_rules("frontend/.dockerignore")
    require({".env", ".env.*", ".npmrc", "node_modules"} <= set(frontend), "unsafe frontend ignore scope")
    inputs = context_inputs("frontend/", FRONTEND_INPUTS, ["src"])
    check_included(frontend, inputs, FRONTEND_INPUTS, "unsafe frontend ignore scope")
    # check_worker verifies the only COPY in the separate FFmpeg staging
    # context. Neither checkout ignore file applies to its staged worker JAR.


def check_roles(services, path):
    def inputs(*keys, **values):
        return {**values, **{key: INPUTS[key] for key in keys}}

    def health(name, expected):
        probe = services[name]["healthcheck"]
        require(not probe.get("disable") and probe["test"] == expected, "wrong health check")

    def depends(name, **conditions):
        edges = services[name]["depends_on"]
        require(set(edges) == set(conditions) and all(
            edges[key]["condition"] == value and edges[key].get("required", True) is True
            for key, value in conditions.items()), "unsafe dependency order")

    jdbc = "jdbc:postgresql://db:5432/platform"
    env = {}
    commands = {}
    if path in (APP, DEV, PG):
        db = "postgres" if path == PG else "db"
        env[db] = inputs("POSTGRES_PASSWORD", "SPRING_FLYWAY_PASSWORD", "SPRING_DATASOURCE_PASSWORD",
                         "WORKER_DATASOURCE_PASSWORD", POSTGRES_DB="platform", POSTGRES_USER="platform",
                         COMBINED_DATASOURCE_PASSWORD="")
        health(db, ["CMD-SHELL", "pg_isready -h 127.0.0.1 -U platform -d platform"])
    if path in (APP, DEV):
        env["migrate"] = inputs("SPRING_FLYWAY_PASSWORD", SPRING_FLYWAY_URL=jdbc,
                                SPRING_FLYWAY_USER="mp_migrator")
        require(services["migrate"]["entrypoint"] == [
            "java", "-Dloader.main=com.example.platform.DatabaseMigration", "-cp", "/app/app.jar",
            "org.springframework.boot.loader.launch.PropertiesLauncher"], "wrong migration entry")
        depends("migrate", db="service_healthy")
        depends("app", migrate="service_completed_successfully")
        env["app"] = inputs("SPRING_DATASOURCE_PASSWORD", "APP_JWT_SECRET", PLATFORM_RUNTIME_ROLE="API",
                            SPRING_DATASOURCE_USERNAME="mp_api", SPRING_DATASOURCE_URL=jdbc)
        if path == APP:
            env["app"].update(inputs("STRIPE_WEBHOOK_SECRET", "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI",
                                     SPRING_PROFILES_ACTIVE="prod", APP_STORAGE_LOCAL_ROOT="/data/storage"))
        else:
            env["app"].update(SPRING_PROFILES_ACTIVE="dev", APP_STORAGE_LOCAL_ROOT="/data/platform",
                              SPRING_FLYWAY_ENABLED="true", APP_SECURITY_ENABLED="true",
                              APP_SECURITY_OAUTH2_ENABLED="false")
            env["render-worker"] = inputs("APP_REMOTE_WORKER_API_KEY", "APP_REMOTE_WORKER_INCARNATION_ID",
                                          APP_REMOTE_WORKER_RUNTIME_KIND="EPHEMERAL_TASK",
                                          APP_REMOTE_WORKER_RUNTIME_ID="local-transcode",
                                          APP_REMOTE_WORKER_PHYSICAL_HOST_ID="local-cpu")
            env["sandbox-worker"] = dict(SANDBOX_WORKER_MAX_EXECUTION_SECONDS="5",
                                         SANDBOX_WORKER_MAX_OUTPUT_BYTES="1048576")
            health("render-worker", ["CMD", "sh", "/app/healthcheck.sh"])
            health("sandbox-worker", ["CMD", "python3", "-c",
                   "import urllib.request; urllib.request.urlopen('http://localhost:8091/v1/sandbox/healthz')"])
    if path == AUTH:
        env["authentik-postgres"] = dict(POSTGRES_DB="authentik", POSTGRES_USER="authentik",
                                        POSTGRES_PASSWORD=INPUTS["AUTHENTIK_POSTGRESQL__PASSWORD"])
        health("authentik-postgres", ["CMD-SHELL", "pg_isready -h 127.0.0.1 -U authentik -d authentik"])
        commands["authentik-redis"] = ["redis-server", "--save", "60", "1", "--loglevel", "warning"]
        for role in ("server", "worker"):
            name = "authentik-" + role
            commands[name] = [role]
            env[name] = inputs("AUTHENTIK_SECRET_KEY", "AUTHENTIK_POSTGRESQL__PASSWORD",
                               AUTHENTIK_REDIS__HOST="authentik-redis", AUTHENTIK_POSTGRESQL__HOST="authentik-postgres",
                               AUTHENTIK_POSTGRESQL__USER="authentik", AUTHENTIK_POSTGRESQL__NAME="authentik")
            depends(name, **{"authentik-postgres": "service_healthy", "authentik-redis": "service_started"})
        env["authentik-server"]["AUTHENTIK_HOST"] = "http://localhost:9000"
    for name in ("rustfs", "object-storage"):
        if name in services:
            env[name] = inputs("RUSTFS_ACCESS_KEY", "RUSTFS_SECRET_KEY")
            commands[name] = ["/data"]
    for name, service in services.items():
        require(service.get("environment", {}) == env.get(name, {}), "role or credential mismatch")
        require(service.get("command") == commands.get(name) and
                (name == "migrate" or service.get("entrypoint") is None), "unexpected command override")


def check_topology(model, remap, concurrent):
    # Compose v2 may serialize the implicit default network with empty IPAM.
    default = {"name": model["name"] + "_default"}
    require(model["networks"] in ({"default": default}, {"default": {**default, "ipam": {}}}),
            "unsafe network")
    builds = {"app": ("Dockerfile", None), "migrate": ("Dockerfile", None),
              "render-worker": ("remote-render-worker/Dockerfile", "development"),
              "sandbox-worker": ("sandbox-worker/Dockerfile", None)}
    identity = "ghcr.io/goauthentik/server:2024.10.4"
    images = {"db": "postgres:18-alpine", "postgres": "postgres:18-alpine",
              "authentik-postgres": "postgres:16-alpine", "authentik-redis": "redis:7-alpine",
              "authentik-server": identity, "authentik-worker": identity,
              "object-storage": "rustfs/rustfs:latest", "rustfs": "rustfs/rustfs:latest"}
    # Default scenarios are alternatives. The joint run reserves published
    # host ports across all participating projects, independent of targets.
    ports = {"db": [5432], "postgres": [5432], "app": [8080], "render-worker": [8090],
             "sandbox-worker": [8091], "authentik-server": [9000],
             "object-storage": [9000, 9001], "rustfs": [9000, 9001]}
    reserved = set()
    for name, service in model["services"].items():
        require(service.get("profiles", []) == (["s3"] if name == "object-storage" else []),
                "unexpected service profile")
        # Reject any additional service control, including pid/ipc/uts, userns_mode,
        # device mappings, extra_hosts, privileged mode and host capabilities.
        require(set(service) <= SERVICE_FIELDS and service["networks"] in ({"default": None}, {"default": {}}),
                "unsafe network or isolation override")
        if name in builds:
            build = service["build"]
            require(build["context"] == str(ROOT) and (build.get("dockerfile", "Dockerfile"),
                    build.get("target")) == builds[name] and not service.get("image") and
                    not set(build).difference({"context", "dockerfile", "target"}),
                    "wrong build context, Dockerfile or stage")
        else:
            require("build" not in service and service["image"] == images[name], "wrong role image")
        targets = []
        for port in service.get("ports", []):
            target = int(port["target"])
            published = int(port["published"])
            require(str(target) == str(port["target"]) and str(published) == str(port["published"])
                    and port["host_ip"] == "127.0.0.1" and port.get("protocol", "tcp") == "tcp"
                    and port.get("mode", "ingress") == "ingress", "unsafe port mapping")
            require(published not in reserved, "host port collision")
            require(published not in concurrent, "simultaneous host port collision")
            require(published == remap.get(target, target), "wrong published port or ignored override")
            reserved.add(published)
            targets.append(target)
        require(sorted(targets) == ports.get(name, []), "wrong published ports")
    return reserved


def target_access(item, uid, gid, bits, label):
    # Direct Linux bind, no user namespace remap, supplemental groups or ACLs.
    # Only the mounted subtree is visible to this UID. Checkout ancestors are
    # traversed by the host resolver in source(), not by the image's process.
    info = item.lstat()
    mode = stat.S_IMODE(info.st_mode)
    shift = 6 if info.st_uid == uid else 3 if info.st_gid == gid else 0
    require((mode >> shift) & bits == bits,
            f"{label} mode {mode:04o} denies required access for {uid}:{gid}")


def check_mounts(model, path):
    named = {
        "db": ("pgdata18", "/var/lib/postgresql"),
        "postgres": ("media-platform-postgres18-data", "/var/lib/postgresql"),
        "app": ("app-storage", "/data/storage") if path == APP else ("mediadata", "/data/platform"),
        "authentik-postgres": ("authentik-pg", "/var/lib/postgresql/data"),
        "authentik-redis": ("authentik-redis", "/data"),
        "object-storage": ("objectdata", "/data"), "rustfs": ("rustfs-data", "/data"),
    }
    used = set()
    for name, service in model["services"].items():
        mounts = service.get("volumes", [])
        if name in named:
            volume, target = named[name]
            used.add(volume)
            data = [m for m in mounts if m["target"] == target]
            require(len(data) == 1 and data[0]["type"] == "volume" and data[0]["source"] == volume
                    and data[0].get("read_only", False) is False and not data[0].get("volume"),
                    "wrong persistent data volume or access")
            mounts = [m for m in mounts if m["target"] != target]
        if path == DEV and name == "render-worker":
            runtime = "/opt/media-platform/ffmpeg-v2"
            target = dict(type="bind", source=runtime, target=runtime, read_only=True)
            require(len(mounts) == 1 and isinstance(mounts[0], dict)
                    and mounts[0].get("read_only") is True and mounts[0] in (
                        target, dict(target, bind={}), dict(target, bind={"create_host_path": False}))
                    and mounts[0].get("bind", {}).get("create_host_path", False) is False,
                    "wrong effective Worker runtime mount")
            continue
        sql = name in ("db", "postgres")
        if not sql and name not in ("authentik-server", "authentik-worker"):
            require(not mounts, "unexpected mount")
            continue
        if sql:
            origin = "scripts/database/compose-roles.sql"
            target = "/docker-entrypoint-initdb.d/010_roles.sql"
        else:
            origin, target = "docs/authentik", "/blueprints/custom"
        item = source(origin, directory=not sql)
        # compose-go may omit the false create_host_path field. Short syntax
        # normalizes to true and would silently create a missing directory.
        require(len(mounts) == 1 and mounts[0]["type"] == "bind" and mounts[0]["source"] == str(item)
                and mounts[0]["target"] == target and mounts[0].get("read_only") is True
                and mounts[0].get("bind", {}) in ({}, {"create_host_path": False}),
                "unsafe bootstrap bind")
        # Assumed image accounts for postgres:18-alpine and Authentik 2024.10.4.
        # This checks mode bits only. Image identity and runtime access need a host check.
        if sql:
            target_access(item, 70, 70, 4, "role SQL")
        else:
            target_access(item, 1000, 1000, 5, "blueprint directory")
            blueprint = source(origin + "/blueprint-media-platform-claims.yaml")
            target_access(blueprint, 1000, 1000, 4, "blueprint")
    declared = model["volumes"]
    # Some v2 releases retain the declaration for the inactive profile.
    optional = {"objectdata"} if path == DEV else set()
    require(used <= set(declared) <= used | optional, "missing or unexpected volume")
    for key, definition in declared.items():
        require(definition == {"name": model["name"] + "_" + key}, "shared or overridden volume identity")


def validate(model, path, s3, project, remap, concurrent):
    require(model.get("name") == project, "wrong project")
    expected = {
        APP: {"db", "migrate", "app"},
        DEV: {"db", "migrate", "app", "render-worker", "sandbox-worker"},
        PG: {"postgres"},
        AUTH: {"authentik-postgres", "authentik-redis", "authentik-server", "authentik-worker"},
        LAB: {"rustfs"},
    }[path]
    if s3:
        expected.add("object-storage")
    require(set(model["services"]) == expected, "wrong service set or profile")
    check_roles(model["services"], path)
    reserved = check_topology(model, remap, concurrent)
    check_mounts(model, path)
    return reserved


def unique_fields(pairs):
    fields = dict(pairs)
    require(len(fields) == len(pairs), "duplicate configuration field")
    return fields


def main(home):
    source("scripts/database/compose-roles.sql")
    source("docs/authentik", directory=True)
    source("docs/authentik/blueprint-media-platform-claims.yaml")
    for path in dict.fromkeys(path for path, _ in CASES):
        check_manifest(path)
    version = compose(home, "version", "--short").decode().strip()
    match = re.fullmatch(r"v?(2\.\d+\.\d+)(?:[-+][\w.+-]+)?", version)
    require(match, "Docker Compose v2 required")
    print("Docker Compose", match.group(1))
    check_builds()
    check_ignore()
    failures = 0
    concurrent = set()
    defaults = [(path, s3, PROJECT, {}) for path, s3 in CASES]
    for path, s3, project, remap in (*defaults, *JOINT):
        profile = ["--profile", "s3"] if s3 else []
        label = " ".join([path, *profile]) + (" (joint)" if remap else "")
        try:
            overrides = {PORT_KEYS[target]: str(port) for target, port in remap.items()}
            data = compose(home, "--env-file", "/dev/null", "-p", project, "-f", path,
                           *profile, "config", "--format", "json", **overrides)
            model = json.loads(data, object_pairs_hook=unique_fields)
            joint = path == AUTH or bool(remap)
            reserved = validate(model, path, s3, project, remap, concurrent if joint else set())
            if joint:
                concurrent.update(reserved)
            print("Checked", label)
        except Invalid as exc:
            failures += 1
            print("Rejected", label, exc, file=sys.stderr)
        except (OSError, ValueError, KeyError, TypeError, AttributeError, IndexError, RecursionError, OverflowError):
            failures += 1
            print("Rejected", label, "missing source or invalid configuration", file=sys.stderr)
    return int(bool(failures))


try:
    with tempfile.TemporaryDirectory(prefix="mp-config-") as home:
        sys.exit(main(home))
except Invalid as exc:
    sys.exit(str(exc))
except (OSError, ValueError, RecursionError, OverflowError, subprocess.SubprocessError):
    sys.exit("Offline configuration check unavailable")
PY
