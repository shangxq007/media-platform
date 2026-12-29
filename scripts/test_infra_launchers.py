"""Offline launcher tests. Requires PyYAML. No engine, HTTP or database access."""
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import tempfile
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[1]
APP = "docker-compose.yml"
DEV = "docker-compose.dev.yml"
PG = "docker-compose.local-postgres.yml"
OIDC = "docker-compose.authentik.yml"
LAB = "infra/lab/rustfs/docker-compose.yml"
INPUTS = {k: "fixture-" + k.lower() for k in """
    POSTGRES_PASSWORD SPRING_FLYWAY_PASSWORD SPRING_DATASOURCE_PASSWORD
    WORKER_DATASOURCE_PASSWORD APP_JWT_SECRET STRIPE_WEBHOOK_SECRET
    SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI APP_REMOTE_WORKER_API_KEY
    APP_REMOTE_WORKER_INCARNATION_ID AUTHENTIK_POSTGRESQL__PASSWORD
    AUTHENTIK_SECRET_KEY RUSTFS_ACCESS_KEY RUSTFS_SECRET_KEY
""".split()}


def config(path, **overrides):
    """Expand the two simple scalar forms used here, independently of Compose."""
    values = {**INPUTS, **overrides}

    def value(match):
        key, operator, fallback = match.groups()
        if values.get(key):
            return values[key]
        if operator == "?":
            raise ValueError(key)
        return fallback

    def expand(obj):
        if isinstance(obj, dict):
            return {k: expand(v) for k, v in obj.items()}
        if isinstance(obj, list):
            return [expand(v) for v in obj]
        if isinstance(obj, str):
            text = re.sub(r"\$\{(\w+):([?-])([^}]*)\}", value, obj)
            if "${" in text:
                raise ValueError("Unsupported interpolation")
            return text
        return obj

    return expand(yaml.safe_load((ROOT / path).read_text()))


class ComposeInputs(unittest.TestCase):
    def test_application_db_migration_and_storage(self):
        dbs = []
        for path, role, volume in ((APP, "db", "pgdata18"), (DEV, "db", "pgdata18"),
                                   (PG, "postgres", "media-platform-postgres18-data")):
            data = config(path)
            db = data["services"][role]
            dbs.append(db)
            self.assertIn(volume, data["volumes"])
            self.assertEqual(db["image"], "postgres:18-alpine")
            self.assertEqual(db["volumes"][0], volume + ":/var/lib/postgresql")
            self.assertEqual(db["volumes"][1], {
                "type": "bind", "source": "./scripts/database/compose-roles.sql",
                "target": "/docker-entrypoint-initdb.d/010_roles.sql",
                "bind": {"create_host_path": False}, "read_only": True,
            })
            self.assertIn("-h 127.0.0.1", db["healthcheck"]["test"][1])
            for key in ("POSTGRES_PASSWORD", "SPRING_FLYWAY_PASSWORD",
                        "SPRING_DATASOURCE_PASSWORD", "WORKER_DATASOURCE_PASSWORD"):
                self.assertEqual(db["environment"][key], INPUTS[key])
                with self.assertRaisesRegex(ValueError, key):
                    config(path, **{key: ""})
            self.assertEqual(db["environment"]["COMBINED_DATASOURCE_PASSWORD"], "")
            self.assertEqual(db["environment"], dbs[0]["environment"])
        self.assertEqual(set(config(PG)["services"]), {"postgres"})
        self.assertEqual(config(APP)["services"]["migrate"], config(DEV)["services"]["migrate"])
        for path, profile, mount in ((APP, "prod", "app-storage:/data/storage"),
                                     (DEV, "dev", "mediadata:/data/platform")):
            services = config(path)["services"]
            migrate, api = services["migrate"], services["app"]
            self.assertEqual(migrate["depends_on"], {"db": {"condition": "service_healthy"}})
            self.assertEqual(api["depends_on"], {"migrate": {"condition": "service_completed_successfully"}})
            self.assertIn("-Dloader.main=com.example.platform.DatabaseMigration", migrate["entrypoint"])
            self.assertEqual(migrate["environment"]["SPRING_FLYWAY_USER"], "mp_migrator")
            self.assertEqual(migrate["environment"]["SPRING_FLYWAY_PASSWORD"], INPUTS["SPRING_FLYWAY_PASSWORD"])
            env = api["environment"]
            self.assertEqual(env["SPRING_DATASOURCE_URL"], "jdbc:postgresql://db:5432/platform")
            self.assertEqual(migrate["environment"]["SPRING_FLYWAY_URL"], env["SPRING_DATASOURCE_URL"])
            self.assertEqual(env["SPRING_DATASOURCE_USERNAME"], "mp_api")
            self.assertEqual(env["SPRING_DATASOURCE_PASSWORD"], INPUTS["SPRING_DATASOURCE_PASSWORD"])
            self.assertNotIn("SPRING_FLYWAY_PASSWORD", env)
            self.assertEqual((env["SPRING_PROFILES_ACTIVE"], env["PLATFORM_RUNTIME_ROLE"]), (profile, "API"))
            self.assertEqual(env["APP_JWT_SECRET"], INPUTS["APP_JWT_SECRET"])
            self.assertEqual(api["volumes"], [mount])
            self.assertEqual(env["APP_STORAGE_LOCAL_ROOT"], mount.split(":")[1])

    def test_identity_and_storage_stay_separate(self):
        identity = config(OIDC)
        pg = identity["services"]["authentik-postgres"]
        self.assertEqual(pg["image"], "postgres:16-alpine")
        self.assertEqual(pg["volumes"], ["authentik-pg:/var/lib/postgresql/data"])
        for name in ("authentik-server", "authentik-worker"):
            role = identity["services"][name]
            self.assertEqual(role["environment"]["AUTHENTIK_POSTGRESQL__PASSWORD"],
                             pg["environment"]["POSTGRES_PASSWORD"])
            self.assertEqual(role["environment"]["AUTHENTIK_SECRET_KEY"], INPUTS["AUTHENTIK_SECRET_KEY"])
            self.assertTrue(role["volumes"][0]["read_only"])
            self.assertTrue((ROOT / role["volumes"][0]["source"]).is_dir())
        for path in (APP, DEV, PG):
            self.assertTrue(set(identity["volumes"]).isdisjoint(config(path)["volumes"]))
        lab = config(LAB)["services"]["rustfs"]
        s3 = config(DEV)["services"]["object-storage"]
        self.assertEqual(s3["profiles"], ["s3"])
        self.assertNotEqual(lab["volumes"], s3["volumes"])
        self.assertEqual(lab["environment"], s3["environment"])
        for path, key in ((OIDC, "AUTHENTIK_SECRET_KEY"), (OIDC, "AUTHENTIK_POSTGRESQL__PASSWORD"),
                          (LAB, "RUSTFS_ACCESS_KEY"), (DEV, "RUSTFS_SECRET_KEY"), (DEV, "APP_JWT_SECRET"),
                          (APP, "STRIPE_WEBHOOK_SECRET"), (APP, "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI")):
            with self.assertRaisesRegex(ValueError, key):
                config(path, **{key: ""})

    def test_loopback_and_competing_host_ports(self):
        def ports(path, **values):
            published = []
            for service in config(path, **values)["services"].values():
                for mapping in service.get("ports", []):
                    host, port, target = mapping.split(":")
                    self.assertEqual(host, "127.0.0.1")
                    self.assertTrue(target.isdigit())
                    published.append(int(port))
            self.assertEqual(len(published), len(set(published)))
            return set(published)
        self.assertEqual(ports(APP) & ports(PG), {5432})
        self.assertEqual(ports(APP) & ports(DEV), {5432, 8080})
        self.assertEqual(ports(OIDC) & ports(DEV) & ports(LAB), {9000})
        self.assertEqual(ports(LAB) & ports(DEV), {9000, 9001})
        stacks = [ports(DEV, RUSTFS_API_PORT="9100"), ports(OIDC), ports(PG, POSTGRES_PORT="55432"),
                  ports(LAB, RUSTFS_API_PORT="9200", RUSTFS_CONSOLE_PORT="9201")]
        self.assertEqual(sum(map(len, stacks)), len(set.union(*stacks)))

    def test_contexts_and_runtime_roles(self):
        services = config(DEV)["services"]
        for service, dockerfile, module in (
            ("app", "Dockerfile", "platform-app"), ("migrate", "Dockerfile", "platform-app"),
            ("render-worker", "remote-render-worker/Dockerfile", "remote-render-worker"),
            ("sandbox-worker", "sandbox-worker/Dockerfile", "sandbox-worker"),
        ):
            build = services[service]["build"]
            self.assertEqual((build["context"], build["dockerfile"]), (".", dockerfile))
            self.assertIn(f":{module}:stageContainerJar", (ROOT / dockerfile).read_text())
        self.assertEqual(services["render-worker"]["build"]["target"], "development")
        self.assertEqual(services["render-worker"]["healthcheck"]["test"], ["CMD", "sh", "/app/healthcheck.sh"])
        self.assertIn("8091/v1/sandbox/healthz", services["sandbox-worker"]["healthcheck"]["test"][-1])
        ignore = (ROOT / ".dockerignore").read_text().splitlines()
        for item in ("**/.env", "**/*.tfstate*", "**/*.tfvars", "**/*.jar", "!gradle/wrapper/gradle-wrapper.jar"):
            self.assertIn(item, ignore)
        worker = (ROOT / "infra/docker/Dockerfile.ffmpeg-worker").read_text()
        for item in ("COPY platform-ffmpeg-worker.jar ", "SPRING_MAIN_WEB_APPLICATION_TYPE=none",
                     "SPRING_TEMPORAL_START_WORKERS=true", "PLATFORM_RUNTIME_ROLE=WORKER"):
            self.assertIn(item, worker)
        self.assertNotIn("EXPOSE ", worker)
        self.assertNotIn("frontend", services)
        vite = (ROOT / "frontend/vite.config.ts").read_text()
        for item in ("react()", "port: 3000", "http://localhost:8088", "../platform-app/src/main/resources/static"):
            self.assertIn(item, vite)
        self.assertTrue((ROOT / "platform-app/src/main/resources/static/index.html").is_file())
        self.assertIn("node_modules", (ROOT / "frontend/.dockerignore").read_text())

    def test_no_unconsumed_tfvars_assignments(self):
        folder = ROOT / "infra/opentofu/environments/local"
        declared = set(re.findall(r'variable "(\w+)"', (folder / "variables.tf").read_text()))
        consumed = set(re.findall(r'\bvar\.(\w+)', (folder / "main.tf").read_text()))
        self.assertEqual(declared, {"environment", "project_name"})
        self.assertFalse(declared & consumed)
        example = (folder / "terraform.tfvars.example").read_text()
        self.assertFalse([s for s in example.splitlines() if s.strip() and not s.startswith("#")])


# Model the v2 JSON *shape* for offline parser tests only. These fixtures
# never establish that an installed v2 CLI accepts or expands a manifest.
CASES = ((APP, False), (DEV, False), (DEV, True), (PG, False), (OIDC, False), (LAB, False))
JOINT = (
    (DEV, True, "mp-joint-dev", {"RUSTFS_API_PORT": "9100"}),
    (PG, False, "mp-joint-pg", {"POSTGRES_PORT": "55432"}),
    (LAB, False, "mp-joint-lab", {"RUSTFS_API_PORT": "9200", "RUSTFS_CONSOLE_PORT": "9201"}),
)
SYNTHETIC = dict(
    POSTGRES_PASSWORD="test-db", SPRING_FLYWAY_PASSWORD="test-migration",
    SPRING_DATASOURCE_PASSWORD="test-api", WORKER_DATASOURCE_PASSWORD="test-worker",
    APP_JWT_SECRET="test-jwt", STRIPE_WEBHOOK_SECRET="test-webhook",
    SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI="https://issuer.invalid/",
    APP_REMOTE_WORKER_API_KEY="test-remote", APP_REMOTE_WORKER_INCARNATION_ID="test-id",
    RUSTFS_ACCESS_KEY="test-access", RUSTFS_SECRET_KEY="test-secret",
    AUTHENTIK_POSTGRESQL__PASSWORD="test-auth-db", AUTHENTIK_SECRET_KEY="test-auth-server",
)


def resolved_fixture(root, path, s3, project="mp-config", **ports):
    model = config(path, **SYNTHETIC, **ports)
    model.update(name=project, networks={"default": {"name": project + "_default"}})
    if path == DEV and not s3:
        del model["services"]["object-storage"]
    model["volumes"] = {key: {"name": project + "_" + key} for key in model["volumes"]}
    for service in model["services"].values():
        service["networks"] = {"default": None}
        if "build" in service:
            service["build"]["context"] = str(root)
        if "command" in service:
            service["command"] = shlex.split(service["command"])
        for dep in service.get("depends_on", {}).values():
            dep["required"] = True
        for index, mapping in enumerate(service.get("ports", [])):
            host, published, target = mapping.split(":")
            service["ports"][index] = dict(host_ip=host, published=published, target=int(target),
                                           mode="ingress", protocol="tcp")
        for index, mapping in enumerate(service.get("volumes", [])):
            if isinstance(mapping, str):
                name, target = mapping.split(":")
                service["volumes"][index] = dict(type="volume", source=name, target=target, volume={})
            else:
                mapping["source"] = str(root / mapping["source"])
                if not s3:
                    mapping["bind"] = {}  # false omitted
    return model


# Commands are resolved only in a private allowlisted PATH. A new, unstubbed
# program in a launcher must fail in this fixture rather than run on the host.
DOCKER = r'''
if [[ $1 == compose ]]; then
    [[ $POSTGRES_PASSWORD == test-db && $HOME != "${bin%/*}" && $DOCKER_CONFIG == "$HOME" ]]
    [[ $DOCKER_HOST == "unix://$HOME/unused.sock" && ! -e "$HOME/unused.sock" ]]
    [[ $COMPOSE_DISABLE_ENV_FILE == 1 && -z ${COMPOSE_FILE-} && -z ${COMPOSE_PROFILES-} ]]
    [[ -z ${COMPOSE_ENV_FILES-} && -z ${DOCKER_CONTEXT-} ]]
    [[ -z ${SPRING_PROFILES_ACTIVE-} && -z ${COMPOSE_PROJECT_NAME-} ]]
    if [[ $* == "compose version --short" ]]; then
        [[ ! -e "$bin/bad-version" ]] || exit 17
        echo "$(<"$bin/version")"
        exit 0
    fi
    [[ $2 == --env-file && $3 == /dev/null && $4 == -p && $6 == -f && -f $7 ]]
    key=${7//\//_}
    allocation="${POSTGRES_PORT-}|${RUSTFS_API_PORT-}|${RUSTFS_CONSOLE_PORT-}"
    case "$5" in
        mp-config) [[ $allocation == "||" ]] ;;
        mp-joint-dev) [[ $7 == docker-compose.dev.yml && $8 == --profile && $allocation == "|9100|" ]] ;;
        mp-joint-pg) [[ $7 == docker-compose.local-postgres.yml && $allocation == "55432||" ]] ;;
        mp-joint-lab) [[ $7 == infra/lab/rustfs/docker-compose.yml && $allocation == "|9200|9201" ]] ;;
        *) exit 97 ;;
    esac
    if [[ $5 != mp-config ]]; then key+=.joint; fi
    if [[ $8 == --profile ]]; then
        [[ $7 == docker-compose.dev.yml && $9 == s3 ]]
        key+=.s3
        shift 2
    fi
    shift 7
    [[ $* == "config --format json" ]]
    echo "private-cli-diagnostic" >&2
    [[ ! -e "$bin/bad-config" ]] || exit 19
    [[ -s "$bin/$key.json" ]]
    echo "$(<"$bin/$key.json")"
    exit 0
fi
[[ $1 == --host && $2 == unix:///var/run/docker.sock ]]
shift 2
if [[ $1 == compose ]]; then
    [[ $2 == --env-file && $3 == /dev/null && $4 == -p && $5 =~ ^mp-smoke-[0-9a-f]{32}$ ]]
    [[ $6 == -f && $7 == "$PWD/docker-compose.dev.yml" ]]
    echo "$5" > "$bin/project"
    shift 7
    case "$*" in
        "config --quiet") ;;
        "up --build --wait --wait-timeout 120 app") [[ ! -f "$bin/bad-up" ]] || exit 23 ;;
        "port app 8080") echo 127.0.0.1:8080 ;;
        *) exit 91 ;;
    esac
    exit 0
fi
project=$(<"$bin/project")
printf -v app '%064d' 1
printf -v db '%064d' 2
case "$*" in
    "container ls --quiet --no-trunc --filter label=com.docker.compose.project=$project")
        if [[ -f "$bin/drift" && -f "$bin/probed" ]]; then printf -v db '%064d' 3; fi
        printf '%s\n' "$app" "$db" ;;
    "container ls "*|"volume ls "*|"network ls "*)
        if [[ -f "$bin/existing" && $* == "volume ls --quiet --filter name=$project" ]]; then echo retained; fi ;;
    "container inspect --format "*)
        if [[ ${!#} == "$app" ]]; then service=app; else service=db; fi
        if [[ $service == db && -f "$bin/foreign" ]]; then project=other; fi
        file="$PWD/docker-compose.dev.yml"
        if [[ $service == db && -f "$bin/wrong-file" ]]; then file="$PWD/docker-compose.yml"; fi
        echo "$project|$file|$service" ;;
    "container stop $app"|"container stop $db") [[ ! -f "$bin/bad-stop" ]] || exit 33 ;;
    *) exit 92 ;;
esac
'''
CURL = r'''
[[ $1 == --disable && $2 == --noproxy && $3 == "*" && ${!#} == http://127.0.0.1:* ]]
: > "$bin/probed"
case "${!#}" in
    */readyz|*/healthz)
        status=ok
        if [[ ${!#} == */readyz && -f "$bin/degraded" ]]; then status=degraded; fi
        printf '{"status":"%s"}\n200' "$status" ;;
    */metrics/summary|*/api/*)
        if [[ -f "$bin/unprotected" ]]; then echo 200; else echo 401; fi ;;
    *) echo 200 ;;
esac
'''


class LauncherTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.cwd = Path(temp.name)
        self.repo = self.cwd / "mini repo"
        self.bin = self.cwd / "bin"
        self.bin.mkdir()
        self.trace = self.bin / "calls"
        for name in ("bash", "dirname", "env", "grep", "python3"):
            (self.bin / name).symlink_to(shutil.which(name))
        files = [APP, DEV, PG, OIDC, LAB, ".env.example", ".dockerignore", "Dockerfile",
                 "remote-render-worker/Dockerfile", "sandbox-worker/Dockerfile", "frontend/Dockerfile",
                 "frontend/.dockerignore", "infra/docker/Dockerfile.ffmpeg-worker",
                 "scripts/database/compose-roles.sql", "docs/authentik/blueprint-media-platform-claims.yaml"]
        files.extend("infra/opentofu/environments/local/" + name
                     for name in ("main.tf", "variables.tf", "terraform.tfvars.example"))
        files.extend("scripts/" + name + ".sh" for name in
                     ("generate-jooq", "infra-validate", "local-docker-test", "smoke-local"))
        for file in files:
            target = self.repo / file
            target.parent.mkdir(exist_ok=True, parents=True)
            shutil.copy(ROOT / file, target)
        # Read the checkout's default build declarations as data. Represent
        # module contents by tiny files, never invoke Gradle, npm or a JAR.
        settings = (ROOT / "settings.gradle.kts").read_text()
        modules = set(re.findall(r'(?m)^    "([a-z0-9-]+)",?$', settings))
        modules.add("platform-algorithms/graph")
        for module in modules:
            tree = self.repo / module / "src/main"
            tree.mkdir(parents=True)
            (tree / "Fixture.java").write_text("fixture\n")
            shutil.copy(ROOT / module / "build.gradle.kts", self.repo / module / "build.gradle.kts")
        for name in ("settings.gradle.kts", "remote-render-worker/healthcheck.sh", "frontend/package.json",
                     "frontend/index.html"):
            target = self.repo / name
            target.parent.mkdir(exist_ok=True, parents=True)
            shutil.copy(ROOT / name, target)
        backend = (
            "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties",
            "gradle.properties", "build.gradle.kts", "gradle/provider-implementation.gradle.kts",
            "governance/TEST_EXECUTION_TOPOLOGY_LEDGER.tsv", "governance/TEST_EXECUTION_CANDIDATE_ENROLLMENT.tsv",
            "bmf-provider-module/src/main/c/picture_sampling.c",
            "platform-app/src/main/java/com/example/platform/PlatformApplication.java",
            "platform-app/src/main/java/com/example/platform/DatabaseMigration.java",
            "platform-app/src/main/resources/static/index.html",
            "remote-render-worker/src/main/java/com/example/platform/remoterender/RemoteRenderWorkerApplication.java",
            "sandbox-worker/src/main/java/com/example/platform/sandbox/worker/SandboxWorkerApplication.java",
            "sandbox-isolation-module/src/main/java/com/example/platform/sandbox/SandboxCancellation.java",
            "platform-algorithms/graph/src/main/java/com/example/platform/graph/api/GraphAlgorithms.java",
            "shared-kernel/src/main/java/com/example/platform/shared/time/FrameRate.java",
            "ffmpeg-provider-module/src/main/java/com/example/platform/ffmpeg/FfmpegProviderPlugin.java",
            "ffmpeg-provider-module/src/main/resources/plugin.properties",
            "ffmpeg-provider-module/src/main/resources/ffmpeg-runtime-v2.sha256",
            "workflow-module/src/main/resources/META-INF/spring.factories",
            "font-text-module/src/main/resources/subtitle-cue-v1/N18-SERIF.md",
            "contracts/composition/version-range-v1.json", "contracts/editor/editorial-templates/garden-cuts.v1.json",
            "contracts/editor/editorial-vocabularies/garden-expo.v1.json",
        )
        frontend = ("package-lock.json", "src/main.tsx", "vite.config.ts", "tsconfig.json",
                    "postcss.config.js", "tailwind.config.js", "src/app/routeTree.tsx")
        apps = ("platform-app", "remote-render-worker", "sandbox-worker")
        inputs = [*backend, *("frontend/" + name for name in frontend),
                  *(module + "/src/main/resources/application.yml" for module in apps)]
        for name in inputs:
            self.assertTrue((ROOT / name).is_file(), name)
            item = self.repo / name
            item.parent.mkdir(exist_ok=True, parents=True)
            item.write_text("fixture\n")
        (self.repo / "gradlew").write_text(
            '#!/bin/sh\nset -- \\\n    "-Dorg.gradle.appname=$APP_BASE_NAME" \\\n'
            '    -jar "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \\\n    "$@"\nexec "$JAVACMD" "$@"\n')
        (self.repo / "gradlew").chmod(0o700)
        # Only the disposable miniature checkout gets fixture permissions.
        (self.repo / "scripts/database/compose-roles.sql").chmod(0o644)
        (self.repo / "docs/authentik").chmod(0o755)
        (self.repo / "docs/authentik/blueprint-media-platform-claims.yaml").chmod(0o644)
        (self.bin / "version").write_text("v2.32.4")
        for path, s3 in CASES:
            self.model_file(path, s3).write_text(json.dumps(resolved_fixture(self.repo, path, s3)))
        for path, s3, project, ports in JOINT:
            model = resolved_fixture(self.repo, path, s3, project, **ports)
            self.model_file(path, s3, joint=True).write_text(json.dumps(model))
        self.stub(self.bin / "docker", DOCKER)
        self.stub(self.bin / "curl", CURL)
        self.stub(self.bin / "git", '[[ $1 == check-ignore && ! -f "$bin/unignored" ]]')
        self.stub(self.repo / "typed-schema-module/regenerate-jooq-schema.sh", "exit 37")

    def stub(self, path, body):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('''#!/usr/bin/env bash
set -eu
bin=$PATH
echo "${0##*/} $*" >> "$bin/calls"
if [[ ${0##*/} != curl ]]; then [[ $PWD == "${bin%/*}/mini repo" ]]; fi
''' + body + "\n")
        path.chmod(0o700)

    def launch(self, script, *args, expected=0, diagnostic=None, **env):
        self.trace.write_text("")
        result = subprocess.run([self.repo / "scripts" / (script + ".sh"), *args], cwd=self.cwd,
                                env={"PATH": str(self.bin), "HOME": str(self.cwd), "TMPDIR": str(self.cwd),
                                     "PYTHONDONTWRITEBYTECODE": "1", "CDPATH": "/unused", **INPUTS, **env}, capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, expected, result.stderr)
        for value in (INPUTS["POSTGRES_PASSWORD"], "test-db", "test-auth-server", "private-cli-diagnostic",
                      "private-dotenv", str(self.repo)):
            self.assertNotIn(value, result.stdout + result.stderr)
        if diagnostic:
            self.assertIn(diagnostic, result.stderr)
        calls = self.trace.read_text()
        for token in (" down", " prune", " rm ", " logs ", " -v ", " --volumes",
                      " --remove-orphans", " POST", " --data "):
            self.assertNotIn(token, calls)
        return calls

    def model_file(self, path, s3=False, joint=False):
        name = path.replace("/", "_") + (".joint" if joint else "")
        return self.bin / (name + (".s3" if s3 else "") + ".json")

    def test_default_is_config_only_from_another_directory(self):
        (self.repo / ".env").write_text("POSTGRES_PASSWORD=private-dotenv\n")
        self.assertEqual(self.launch("infra-validate", "--run", expected=2), "")
        calls = self.launch("local-docker-test", COMPOSE_FILE="elsewhere", COMPOSE_PROFILES="s3",
                            COMPOSE_ENV_FILES="private", DOCKER_CONTEXT="other",
                            COMPOSE_PROJECT_NAME="shared", SPRING_PROFILES_ACTIVE="other",
                            POSTGRES_PORT="9999", DOCKER_HOST="tcp://invalid", DOCKER_CONFIG="shared")
        lines = [line for line in calls.splitlines() if line.startswith("docker ")]
        expected = ["docker compose version --short"]
        for path, s3 in CASES:
            profile = " --profile s3" if s3 else ""
            expected.append(f"docker compose --env-file /dev/null -p mp-config -f {path}{profile} config --format json")
        for path, s3, project, _ in JOINT:
            profile = " --profile s3" if s3 else ""
            expected.append(f"docker compose --env-file /dev/null -p {project} -f {path}{profile} config --format json")
        self.assertEqual(lines, expected)
        (self.bin / "bad-config").touch()
        self.launch("infra-validate", expected=19)

    def test_joint_stacks_validate_resolved_host_ports(self):
        # Valid remapping keeps container targets unchanged while host ports differ.
        self.launch("infra-validate")
        fixture = self.model_file(LAB, joint=True)
        model = json.loads(fixture.read_text())
        for port in ("9000", "9100", "9001", "55432", "8080", "9400"):
            with self.subTest(port=port):
                model["services"]["rustfs"]["ports"][0]["published"] = port
                fixture.write_text(json.dumps(model))
                reason = "wrong published port" if port == "9400" else "simultaneous host port collision"
                self.launch("infra-validate", expected=1, diagnostic=reason)

    def test_default_network_ipam_may_only_be_an_empty_object(self):
        fixture = self.model_file(APP)
        model = json.loads(fixture.read_text())
        network = model["networks"]["default"]
        network["ipam"] = {}
        fixture.write_text(json.dumps(model))
        self.launch("infra-validate")
        for invalid in (None, [], False, {"driver": "default"}, {"config": []}):
            with self.subTest(ipam=invalid):
                network["ipam"] = invalid
                fixture.write_text(json.dumps(model))
                self.launch("infra-validate", expected=1, diagnostic="unsafe network")
        network["ipam"] = {}
        network["external"] = False
        fixture.write_text(json.dumps(model))
        self.launch("infra-validate", expected=1, diagnostic="unsafe network")
        del network["external"]
        model["networks"]["alias"] = dict(network)
        fixture.write_text(json.dumps(model))
        self.launch("infra-validate", expected=1, diagnostic="unsafe network")

    def test_joint_projects_cannot_alias_storage_or_network(self):
        fixture = self.model_file(PG, joint=True)
        valid = fixture.read_text()
        model = json.loads(valid)
        model["volumes"]["media-platform-postgres18-data"]["name"] = "mp-config_authentik-pg"
        fixture.write_text(json.dumps(model))
        self.launch("infra-validate", expected=1, diagnostic="overridden volume identity")
        model = json.loads(valid)
        model["networks"]["default"]["name"] = "mp-config_default"
        fixture.write_text(json.dumps(model))
        self.launch("infra-validate", expected=1, diagnostic="unsafe network")

    def test_version_and_malformed_output_fail_closed(self):
        version = self.bin / "version"
        for value in ("1.29.2", "v3.0.0", "", "Podman 2.32.4"):
            version.write_text(value)
            self.assertNotIn(" config ", self.launch("infra-validate", expected=1))
        version.write_text("2.32.4-desktop.1")
        for data in ("private-cli-diagnostic", "{}", "null", '{"name":"mp-config","services":{}}'):
            self.model_file(APP).write_text(data)
            self.launch("infra-validate", expected=1)
        (self.bin / "bad-version").touch()
        self.launch("infra-validate", expected=17)

    def test_reject_effective_changes_even_when_cli_succeeds(self):
        cases = (
            (APP, False, ("services", "app", "environment", "SPRING_DATASOURCE_USERNAME"), "mp_migrator"),
            (APP, False, ("services", "app", "environment", "SPRING_DATASOURCE_PASSWORD"), "test-worker"),
            (APP, False, ("services", "migrate", "depends_on", "db", "required"), False),
            (DEV, False, ("services", "app", "depends_on", "migrate", "condition"), "service_started"),
            (DEV, False, ("services", "migrate", "entrypoint"), ["java", "-jar", "/app/app.jar"]),
            (DEV, False, ("services", "render-worker", "build", "target"), "release"),
            (DEV, False, ("services", "sandbox-worker", "build", "context"), str(self.cwd)),
            (DEV, False, ("services", "app", "build", "dockerfile"), "infra/docker/Dockerfile.ffmpeg-worker"),
            (DEV, False, ("services", "sandbox-worker", "networks"), {"public": None}),
            (DEV, False, ("services", "render-worker", "network_mode"), "host"),
            (DEV, False, ("services", "sandbox-worker", "pid"), "host"),
            (APP, False, ("services", "app", "ipc"), "host"),
            (DEV, False, ("services", "render-worker", "uts"), "host"),
            (OIDC, False, ("services", "authentik-worker", "userns_mode"), "host"),
            (PG, False, ("services", "postgres", "user"), "0:0"),
            (PG, False, ("services", "postgres", "group_add"), ["1000"]),
            (DEV, False, ("services", "sandbox-worker", "devices"), ["/dev/test:/dev/test"]),
            (DEV, False, ("services", "sandbox-worker", "device_cgroup_rules"), ["a *:* rwm"]),
            (APP, False, ("services", "app", "extra_hosts"), {"db": "127.0.0.1"}),
            (APP, False, ("services", "app", "privileged"), True),
            (DEV, True, ("services", "object-storage", "profiles"), ["wrong"]),
            (DEV, True, ("services", "object-storage", "ports", 0, "host_ip"), "0.0.0.0"),
            (DEV, True, ("services", "object-storage", "ports", 1),
             dict(host_ip="127.0.0.1", target=9000, published="9000")),
            (PG, False, ("services", "postgres", "image"), "postgres:16-alpine"),
            (PG, False, ("services", "postgres", "volumes", 0, "source"), "authentik-pg"),
            (DEV, False, ("services", "render-worker", "volumes", 0, "source"), "/tmp/ffmpeg"),
            (DEV, True, ("services", "render-worker", "volumes", 0, "target"), "/tmp/ffmpeg"),
            (DEV, True, ("services", "render-worker", "volumes", 0, "bind"), {"create_host_path": True}),
            (DEV, False, ("services", "render-worker", "volumes", 0, "read_only"), False),
            (DEV, True, ("services", "render-worker", "volumes"), []),
            (PG, False, ("services", "postgres", "volumes", 0, "read_only"), True),
            (OIDC, False, ("volumes", "authentik-pg", "name"), "mp-config_pgdata18"),
            (OIDC, False, ("services", "authentik-worker", "command"), ["server"]),
            (OIDC, False, ("services", "authentik-postgres", "environment", "POSTGRES_PASSWORD"), "test-db"),
            (LAB, False, ("volumes", "rustfs-data", "external"), True),
            (LAB, False, ("services", "rustfs", "ports", 0, "published"), "5432"),
            (APP, False, ("services", "db", "volumes", 1, "read_only"), False),
            (APP, False, ("services", "db", "volumes", 1, "source"), str(self.cwd / "other.sql")),
            (APP, False, ("services", "db", "volumes", 1, "source"),
             str(self.repo / "scripts/../scripts/database/compose-roles.sql")),
            (PG, False, ("services", "postgres", "volumes", 1, "bind"), {"create_host_path": True}),
            (OIDC, False, ("services", "authentik-server", "volumes"), []),
            (OIDC, False, ("services", "authentik-worker", "volumes", 0, "target"), "/wrong"),
        )
        for path, s3, keys, value in cases:
            with self.subTest(path=path, keys=keys):
                fixture = self.model_file(path, s3)
                original = fixture.read_text()
                try:
                    item = model = json.loads(original)
                    for key in keys[:-1]:
                        item = item[key]
                    item[keys[-1]] = value
                    fixture.write_text(json.dumps(model))
                    self.launch("infra-validate", expected=1, diagnostic="Rejected " + path)
                finally:
                    fixture.write_text(original)

    def test_profile_filter_and_ignore_precedence(self):
        default = self.model_file(DEV)
        with_s3 = self.model_file(DEV, True)
        baseline = default.read_text()
        default.write_text(with_s3.read_text())
        self.launch("infra-validate", expected=1, diagnostic="wrong service set")
        default.write_text(baseline)
        (self.repo / "remote-render-worker/Dockerfile.dockerignore").write_text("!.env\n")
        self.launch("infra-validate", expected=1, diagnostic="ignore override")

    def test_build_stages_and_active_runtime_instructions(self):
        worker = "infra/docker/Dockerfile.ffmpeg-worker"
        cases = (
            ("Dockerfile", "RUN ./gradlew :platform-app:stageContainerJar --no-daemon",
             "# RUN ./gradlew :platform-app:stageContainerJar --no-daemon\nRUN true", "wrong build module"),
            ("Dockerfile", "COPY --from=build /workspace/platform-app",
             "COPY --from=build /workspace/sandbox-worker", "wrong runtime artifact"),
            ("Dockerfile", 'ENV JAVA_OPTS=""', 'ENV JAVA_OPTS="-Dplatform.runtime.role=WORKER"',
             "wrong runtime artifact"),
            ("sandbox-worker/Dockerfile", "FROM eclipse-temurin:25-jre-jammy", "FROM build",
             "wrong runtime artifact"),
            ("remote-render-worker/Dockerfile", "FROM provisioned AS release",
             "FROM runtime AS release", "wrong remote development role"),
            ("remote-render-worker/Dockerfile", "FROM provisioned AS development",
             "FROM build AS development", "wrong remote development role"),
            ("remote-render-worker/Dockerfile", "/app/plugins/", "/app/other/", "wrong remote development role"),
            ("sandbox-worker/Dockerfile", "USER sandbox:sandbox", "USER root", "wrong runtime user"),
            ("frontend/Dockerfile", "EXPOSE 3000", "# EXPOSE 3000\nEXPOSE 8080", "wrong runtime user"),
            (worker, "ENTRYPOINT ", "ENV PLATFORM_RUNTIME_ROLE=API\nENTRYPOINT ", "invalid standalone Temporal"),
            (worker, "ENTRYPOINT ", "EXPOSE 8080\nENTRYPOINT ", "wrong runtime user"),
            (worker, "ENTRYPOINT ", "# ENTRYPOINT ", "wrong runtime user"),
        )
        for name, before, after, reason in cases:
            with self.subTest(name=name, change=after):
                file = self.repo / name
                original = file.read_text()
                self.assertIn(before, original)
                try:
                    file.write_text(original.replace(before, after))
                    self.launch("infra-validate", expected=1, diagnostic=reason)
                finally:
                    file.write_text(original)
        with (self.repo / worker).open("a") as file:
            file.write("\n# EXPOSE 8080\n# USER root\n")
        self.launch("infra-validate")

    def test_stage_inputs_and_privileges_must_precede_their_consumers(self):
        cases = (
            ("Dockerfile", "COPY . .", "RUN ./gradlew"),
            ("Dockerfile", "RUN install -d", "USER spring:spring"),
            ("sandbox-worker/Dockerfile", "COPY . .", "RUN ./gradlew"),
            ("sandbox-worker/Dockerfile", "RUN mkdir -p", "USER sandbox:sandbox"),
            ("remote-render-worker/Dockerfile", "WORKDIR /workspace", "COPY . ."),
            ("remote-render-worker/Dockerfile", "COPY --from=build", "RUN chown"),
            ("remote-render-worker/Dockerfile", "USER root", "COPY --from=dev-tools"),
            ("frontend/Dockerfile", "COPY package.json", "RUN npm ci"),
            ("frontend/Dockerfile", "RUN chown", "USER node"),
            ("frontend/Dockerfile", "EXPOSE 3000", "CMD "),
            ("infra/docker/Dockerfile.ffmpeg-worker", "COPY platform-ffmpeg-worker", "RUN chown"),
        )
        for name, first, second in cases:
            with self.subTest(name=name, first=first, second=second):
                file = self.repo / name
                original = file.read_text()
                lines = original.splitlines()
                a = next(i for i, line in enumerate(lines) if line.startswith(first))
                b = next(i for i, line in enumerate(lines) if line.startswith(second))
                self.assertLess(a, b)
                lines[a], lines[b] = lines[b], lines[a]
                try:
                    file.write_text("\n".join(lines) + "\n")
                    self.launch("infra-validate", expected=1, diagnostic="unsafe Dockerfile instruction order")
                finally:
                    file.write_text(original)
        # Metadata order and blank lines do not move build or privilege steps.
        file = self.repo / "Dockerfile"
        original = file.read_text()
        changed = original.replace('EXPOSE 8080\nENV JAVA_OPTS=""', 'ENV JAVA_OPTS=""\n\n# docs\nEXPOSE 8080')
        self.assertNotEqual(original, changed)
        file.write_text(changed)
        self.launch("infra-validate")

    def test_startup_commands_and_script_entries(self):
        cases = (
            ("frontend/package.json", '"dev": "vite"', '"dev": "other"', "wrong frontend dev command"),
            ("frontend/index.html", "/src/main.tsx", "/src/other.tsx", "wrong frontend module entry"),
            ("frontend/index.html", '/config.js', '/ignored.js', "wrong frontend module entry"),
            ("frontend/index.html", '<script type="module" src="/src/main.tsx"></script>',
             '<!-- <script type="module" src="/src/main.tsx"></script> -->', "wrong frontend module entry"),
            ("gradlew", "gradle-wrapper.jar", "other.jar", "wrong Gradle launcher entry"),
            ("gradlew", "set --", "exec true\nset --", "wrong Gradle launcher entry"),
            ("gradlew", "gradle-wrapper.jar\"", "gradle-wrapper.jar\" --help", "wrong Gradle launcher entry"),
            ("frontend/Dockerfile", "EXPOSE 3000", "HEALTHCHECK NONE\nEXPOSE 3000", "wrong frontend workspace"),
            ("sandbox-worker/Dockerfile", "HEALTHCHECK --interval", "HEALTHCHECK NONE --interval",
             "wrong image health"),
            ("sandbox-worker/Dockerfile", "python3 bubblewrap", "python3\\\nbubblewrap",
             "unsupported Dockerfile continuation"),
            ("Dockerfile", "curl ffmpeg bubblewrap", "curl ffmpeg", "wrong container preparation steps"),
            ("Dockerfile", "0755 /usr/bin/bwrap", "4755 /usr/bin/bwrap", "wrong container preparation steps"),
            ("Dockerfile", "test -x /usr/bin/ffprobe", "true", "wrong container preparation steps"),
            ("Dockerfile", "/usr/bin/bwrap --version", "true", "wrong container preparation steps"),
            ("remote-render-worker/healthcheck.sh", "--cacert", "--insecure", "wrong authenticated health script"),
            ("remote-render-worker/healthcheck.sh", "https://127", "http://127", "wrong authenticated health script"),
            ("remote-render-worker/healthcheck.sh", 'test "$status" = 200', "true", "wrong authenticated health script"),
            ("remote-render-worker/healthcheck.sh", "X-Worker-Api-Key", "wrong", "wrong authenticated health script"),
            ("remote-render-worker/healthcheck.sh", "/lib/ffmpeg.bin", "/lib/ffmpeg.old", "wrong authenticated health script"),
            ("remote-render-worker/healthcheck.sh", "count == 1", "count >= 1", "wrong authenticated health script"),
            ("remote-render-worker/healthcheck.sh", "sha256sum --check", "true", "wrong authenticated health script"),
            ("remote-render-worker/Dockerfile", "chown root:root", "chown worker:worker", "wrong container preparation steps"),
            ("remote-render-worker/Dockerfile", '"--start"', '"--skip"', "wrong runtime user"),
            ("remote-render-worker/Dockerfile", '["sh", "/app/healthcheck.sh"]', '["true"]', "wrong image health"),
            ("sandbox-worker/Dockerfile", "8091/v1/sandbox/healthz", "8090/healthz", "wrong image health"),
            ("Dockerfile", "curl -f http://localhost:8080/healthz", "true", "wrong image health"),
            ("frontend/Dockerfile", "WORKDIR /app", "WORKDIR /other", "wrong frontend workspace"),
            ("Dockerfile", "RUN groupadd", "RUN true && groupadd", "wrong container preparation"),
        )
        for name, before, after, reason in cases:
            with self.subTest(name=name, before=before):
                file = self.repo / name
                original = file.read_text()
                self.assertIn(before, original)
                try:
                    file.write_text(original.replace(before, after))
                    self.launch("infra-validate", expected=1, diagnostic=reason)
                finally:
                    file.write_text(original)

    def test_build_graph_keeps_direct_transitive_and_packaged_resources(self):
        ignore = self.repo / ".dockerignore"
        original = ignore.read_text()
        for rule in ("sandbox-isolation-module", "**/SandboxCancellation.java", "shared-kernel/**/FrameRate.java",
                     "platform-algorithms/graph", "**/GraphAlgorithms.java", "provider-plugin-runtime-module/src",
                     "media-execution-plan-module/build.gradle.kts", "worker-fabric-module/src/main",
                     "workflow-module/**/spring.factories", "typed-schema-module/src/main", "**/N18-SERIF.md",
                     "contracts/composition/version-range-v1.json", "contracts/editor/editorial-templates",
                     "contracts/editor/editorial-vocabularies/*.json"):
            with self.subTest(rule=rule):
                ignore.write_text(original + "\n" + rule + "\n")
                self.launch("infra-validate", expected=1, diagnostic="excluded build input")
        ignore.write_text(original + "\nspring-ai-adapter\n**/src/test/**\n")
        self.launch("infra-validate")

    def test_new_transitive_module_is_derived_from_declarations(self):
        settings = self.repo / "settings.gradle.kts"
        original = settings.read_text()
        settings.write_text(original + '\ninclude(":sample:transitive")\n')
        module = self.repo / "sample/transitive"
        (module / "src/main").mkdir(parents=True)
        (module / "build.gradle.kts").write_text('plugins { id("java-library") }\n')
        (module / "src/main/Sample.java").write_text("fixture\n")
        with (self.repo / ".dockerignore").open("a") as ignore:
            ignore.write("\nsample/transitive/src\n")
        build = self.repo / "sandbox-isolation-module/build.gradle.kts"
        code = build.read_text()
        build.write_text(code + '\ndependencies {\n    testImplementation(project(":sample:transitive"))\n}\n')
        self.launch("infra-validate")
        build.write_text(code + '\ndependencies {\n    api(project(":sample:transitive"))\n}\n')
        self.launch("infra-validate", expected=1, diagnostic="excluded build input")
        settings.write_text(original)
        self.launch("infra-validate", expected=1, diagnostic="missing project declaration")

    def test_worker_rejects_indirect_launch_overrides(self):
        file = self.repo / "infra/docker/Dockerfile.ffmpeg-worker"
        original = file.read_text()
        for line in (
            "ENV JAVA_TOOL_OPTIONS=-Dplatform.runtime.role=API",
            'ENV JDK_JAVA_OPTIONS="-Dspring.main.web-application-type=servlet"',
            "ENV _JAVA_OPTIONS=-Dspring.temporal.start-workers=false",
            "ENV JAVA_TOOL_OPTIONS -Dplatform.runtime.role=API",
            """ENV SPRING_APPLICATION_JSON='{"platform.runtime.role":"API"}'""",
            "ENV SPRING_CONFIG_LOCATION=file:/other/",
            "ENV PATH=/other/bin",
            "ENV APP_TEMPORAL_TASK_QUEUE=other",
            "ENV FFMPEG_WORKER_FFMPEG_PATH=/other/tool",
            "ENV PLATFORM_RUNTIME_ROLE=WORKER",
            "ARG JAVA_TOOL_OPTIONS=other",
            "WORKDIR /other",
            "RUN true",
        ):
            with self.subTest(instruction=line):
                file.write_text(original + "\n" + line + "\n")
                self.launch("infra-validate", expected=1, diagnostic="invalid standalone Temporal")
        # Quoting an existing value and mentioning an option in a comment are harmless.
        file.write_text(original.replace("PLATFORM_RUNTIME_ROLE=WORKER", 'PLATFORM_RUNTIME_ROLE="WORKER"')
                        + "\n# ENV JAVA_TOOL_OPTIONS=-Dplatform.runtime.role=API\n")
        self.launch("infra-validate")

    def test_worker_rejects_changes_inside_existing_instructions(self):
        file = self.repo / "infra/docker/Dockerfile.ffmpeg-worker"
        original = file.read_text()
        for before, after in (
            ("ARG BASE_IMAGE=", "ARG BASE_IMAGE=other\nARG BASE_IMAGE="),
            ("PLATFORM_RUNTIME_ROLE=WORKER", "PLATFORM_RUNTIME_ROLE=WORKER JAVA_TOOL_OPTIONS=-Dplatform.runtime.role=API"),
            ("APP_TEMPORAL_TASK_QUEUE=media-platform-tasks", "APP_TEMPORAL_TASK_QUEUE=other"),
            ("FFMPEG_WORKER_FFPROBE_PATH=/usr/bin/ffprobe", "FFMPEG_WORKER_FFPROBE_PATH=/other"),
            ("RUN chown ", "RUN true && chown "),
            ("SPRING_TEMPORAL_START_WORKERS=true ", "SPRING_TEMPORAL_START_WORKERS=true"),
        ):
            with self.subTest(instruction=before):
                self.assertIn(before, original)
                file.write_text(original.replace(before, after))
                self.launch("infra-validate", expected=1, diagnostic="invalid standalone Temporal")
        file.write_text("# escape=`\n" + original)
        self.launch("infra-validate", expected=1, diagnostic="unsupported Dockerfile directive")

    def test_ignore_order_rejects_reexcluded_wrapper_or_exposed_dotenv(self):
        ignore = self.repo / ".dockerignore"
        original = ignore.read_text()
        wrapper = "!gradle/wrapper/gradle-wrapper.jar"
        for invalid in (
            original + "\n**/*.jar\n",
            original + "\ngradle/wrapper/\n",
            original.replace("!.env.example", "").replace(wrapper, "!.env.example\n" + wrapper),
            original.replace(wrapper, "!**/.env\n" + wrapper),
        ):
            ignore.write_text(invalid)
            self.launch("infra-validate", expected=1, diagnostic="unsafe root ignore order")
        ignore.write_text(original + "\n# **/*.jar\n**/*.tmp\n")
        self.launch("infra-validate")
        with (self.repo / "frontend/.dockerignore").open("a") as frontend:
            frontend.write("\n!.env\n")
        self.launch("infra-validate", expected=1, diagnostic="unsafe frontend ignore scope")

    def test_ignore_normalizes_paths_before_ordered_matching(self):
        ignore = self.repo / ".dockerignore"
        original = ignore.read_text()
        for pattern in (
            "./gradle/wrapper/gradle-wrapper.jar",
            "  /gradle//wrapper/./gradle-wrapper.jar/  ",
            "gradle/unused/../wrapper/",
            "other/../gradle/.",
            "gradle/**/wrapper/*.jar",
            "**/gradle/**/wrapper/gradle-?rapper.jar",
            "gradle/wrapper/**",
            "!./.env",
            "! /other/../.env.*",
        ):
            with self.subTest(pattern=pattern):
                ignore.write_text(original + "\n" + pattern + "\n")
                self.launch("infra-validate", expected=1, diagnostic="unsafe root ignore order")
        # A later equivalent exception restores the wrapper. Other paths stay excluded.
        ignore.write_text("\ufeff" + original + "\n./gradle//wrapper/gradle-wrapper.jar\n"
                          "! ./gradle/tmp/../wrapper/gradle-wrapper.jar\n./other/**/*.jar\n")
        self.launch("infra-validate")
        frontend = self.repo / "frontend/.dockerignore"
        frontend.write_text(frontend.read_text() + "\n!./tmp/../.env\n")
        self.launch("infra-validate", expected=1, diagnostic="unsafe frontend ignore scope")

    def test_root_ignore_keeps_each_backend_build_input(self):
        ignore = self.repo / ".dockerignore"
        original = ignore.read_text()
        for rule in (
            "gradlew", "/./gradle?", "gradle/wrapper/gradle-wrapper.properties",
            "gradle/**/provider-implementation.gradle.kts", "gradle.properties",
            "settings.gradle.kts", "build.gradle.kts", "governance/TEST_EXECUTION_*.tsv",
            "platform-app", "remote-render-worker/healthcheck.sh", "./remote-render-worker//*.sh",
            "remote-render-worker/src", "sandbox-worker/build.gradle.kts", "sandbox-worker/**/application.yml",
            "**/DatabaseMigration.java", "**/src/main/resources/static/**", "bmf-provider-module/src/main/c",
            "ffmpeg-provider-module/**/plugin.properties", "gradlew\n!gradlew\n./gradlew",
        ):
            with self.subTest(rule=rule):
                ignore.write_text(original + "\n" + rule + "\n")
                self.launch("infra-validate", expected=1, diagnostic="unsafe root ignore order")
        ignore.write_text(original + "\ngradlew\n!./gradlew\nremote-render-worker/*.sh\n"
                          "!remote-render-worker/healthcheck.sh\nfrontend/package-lock.json\n"
                          "platform-ffmpeg-worker.jar\ngradlew/**\nremote-render-worker/other/healthcheck.sh\n")
        self.launch("infra-validate")

    def test_frontend_ignore_is_relative_to_frontend_context(self):
        ignore = self.repo / "frontend/.dockerignore"
        original = ignore.read_text()
        for rule in ("package.json", "package-lock.json", "package*.json", "./vite.config.ts",
                     "index.html", "src/", "**/main.tsx", "src/**/routeTree.tsx", "tsconfig.json",
                     "!.env.example\n**/.env.*", "package.json\n!package.json\npackage*.json"):
            with self.subTest(rule=rule):
                ignore.write_text(original + "\n" + rule + "\n")
                self.launch("infra-validate", expected=1, diagnostic="unsafe frontend ignore scope")
        ignore.write_text(original + "\npackage-lock.json\n!./package-lock.json\n"
                          "frontend/package.json\ngradlew\nremote-render-worker/healthcheck.sh\n")
        self.launch("infra-validate")

    def test_missing_direct_context_inputs_are_rejected(self):
        for name in ("gradlew", "remote-render-worker/healthcheck.sh", "frontend/package-lock.json"):
            with self.subTest(name=name):
                item = self.repo / name
                saved = item.rename(self.cwd / "removed")
                try:
                    self.launch("infra-validate", expected=1, diagnostic="missing source")
                finally:
                    saved.rename(item)
        (self.repo / "gradlew").chmod(0o600)
        self.launch("infra-validate", expected=1, diagnostic="non-executable Gradle launcher")

    def test_build_input_walk_rejects_aliased_source_directory(self):
        folder = self.repo / "sandbox-worker/src/main/resources"
        saved = folder.rename(self.cwd / "saved")
        folder.symlink_to(saved, target_is_directory=True)
        self.launch("infra-validate", expected=1, diagnostic="symlink in build inputs")
        self.assertTrue((saved / "application.yml").is_file())

    def test_frontend_build_must_copy_lockfile(self):
        dockerfile = self.repo / "frontend/Dockerfile"
        dockerfile.write_text(dockerfile.read_text().replace("package.json package-lock.json", "package.json"))
        self.launch("infra-validate", expected=1, diagnostic="wrong frontend build inputs")

    def test_ignore_refuses_unmodeled_patterns(self):
        ignore = self.repo / ".dockerignore"
        original = ignore.read_text()
        for rule in ("../gradle", "gradle/[w]rapper", r"gradle/wrapper/gradle-wrapper\.jar", "gradle/**jar"):
            with self.subTest(rule=rule):
                ignore.write_text(original + "\n" + rule + "\n")
                self.launch("infra-validate", expected=1, diagnostic="unsupported Docker ignore")

    def test_direct_bind_permissions_are_checked_as_image_users(self):
        sql = self.repo / "scripts/database/compose-roles.sql"
        sql.chmod(0o600)
        denied = sql.stat().st_uid != 70
        self.launch("infra-validate", expected=int(denied), diagnostic="role SQL mode 0600" if denied else None)
        self.assertEqual(sql.stat().st_mode & 0o777, 0o600)
        sql.chmod(0o644)
        # A private host ancestor of a single file bind isn't mounted.
        sql.parent.chmod(0o700)
        blueprint = self.repo / "docs/authentik/blueprint-media-platform-claims.yaml"
        blueprint.chmod(0o600)
        denied = blueprint.stat().st_uid != 1000
        self.launch("infra-validate", expected=int(denied), diagnostic="blueprint mode 0600" if denied else None)
        blueprint.chmod(0)
        self.launch("infra-validate", expected=1, diagnostic="blueprint mode 0000")
        blueprint.chmod(0o644)
        self.launch("infra-validate")
        # Unlike SQL, the mounted directory must be searchable and listable.
        blueprint.parent.chmod(0o111)
        try:
            self.launch("infra-validate", expected=1, diagnostic="blueprint directory mode 0111")
        finally:
            blueprint.parent.chmod(0o755)

    def test_reject_absent_source(self):
        (self.repo / "scripts/database/compose-roles.sql").rename(self.cwd / "saved.sql")
        self.launch("infra-validate", expected=1, diagnostic="missing source")

    def test_reject_directory_in_place_of_regular_file(self):
        sql = self.repo / "scripts/database/compose-roles.sql"
        sql.rename(self.cwd / "saved.sql")
        sql.mkdir()
        self.launch("infra-validate", expected=1, diagnostic="regular file")

    def test_reject_symlinked_source(self):
        sql = self.repo / "scripts/database/compose-roles.sql"
        stored = sql.rename(self.cwd / "saved.sql")
        sql.symlink_to(stored)
        self.launch("infra-validate", expected=1, diagnostic="symlink in source")

    def test_reject_symlinked_source_parent(self):
        directory = self.repo / "docs/authentik"
        actual = directory.rename(self.cwd / "blueprints")
        directory.symlink_to(actual, target_is_directory=True)
        self.launch("infra-validate", expected=1, diagnostic="symlink in source")
        self.assertTrue((actual / "blueprint-media-platform-claims.yaml").is_file())

    def test_reject_regular_file_in_place_of_blueprint_directory(self):
        directory = self.repo / "docs/authentik"
        directory.rename(self.cwd / "blueprints")
        directory.write_text("not a directory")
        self.launch("infra-validate", expected=1, diagnostic="expected mount directory")

    def test_refuse_indirect_input_before_compose_reads_it(self):
        manifest = self.repo / APP
        baseline = manifest.read_text()
        (self.repo / ".env").write_text("POSTGRES_PASSWORD=private-dotenv\n")
        for position, change in enumerate((
            baseline + "\n  env_file: .env\n",
            baseline.replace("  app:\n", '  app:\n    "env\\x5ffile": ["private"]\n'),
            baseline.replace("  app:\n", '  app:\n    "env\\u005ffile": {path: private}\n'),
            'services: {app: {image: "local#tag", env_file: [private]}}\nvolumes: {}',
            'services: {app: {<<: {label_file: private}}}\nvolumes: {}',
            'services: {app: {extends: {file: private}}}\nvolumes: {}',
            'services: {}\nvolumes: {}\n"incl\\u0075de": [private]\n',
        )):
            with self.subTest(case=position):
                manifest.write_text(change)
                calls = self.launch("infra-validate", expected=1, diagnostic="indirect input")
                self.assertNotIn(f"-f {APP} config", calls)
                self.assertNotIn("docker ", calls)
        # The same manifest in flow syntax with text in comments is safe.
        manifest.write_text("# env_file: .env\n" + json.dumps(yaml.safe_load(baseline)))
        self.launch("infra-validate")

    def test_refuse_ambiguous_or_malformed_yaml_without_echoing_values(self):
        for data in ("services: {}\nservices: {}\nvolumes: {}", "services: [private-dotenv",
                     "services: {}\nvolumes: {}\n---\ninclude: [private-dotenv]"):
            (self.repo / APP).write_text(data)
            self.assertNotIn("docker ", self.launch("infra-validate", expected=1))

    def test_canonical_generator_exit_propagates(self):
        calls = self.launch("generate-jooq", expected=37)
        self.assertEqual(calls.strip(), "regenerate-jooq-schema.sh")

    def test_refuse_non_local_or_existing_environment(self):
        for name in ("DOCKER_HOST", "DOCKER_CONTEXT", "COMPOSE_PROJECT_NAME", "COMPOSE_FILE",
                     "COMPOSE_PROFILES", "DOCKER_CONFIG", "COMPOSE_REMOVE_ORPHANS", "BUILDKIT_HOST", "SPRING_PROFILES_ACTIVE"):
            self.assertEqual(self.launch("local-docker-test", "--run", expected=2, **{name: "other"}), "")
        self.assertEqual(self.launch("local-docker-test", "--run", "other", expected=2), "")
        (self.bin / "existing").touch()
        calls = self.launch("local-docker-test", "--run", expected=1)
        self.assertNotIn(" up ", calls)
        self.assertNotIn(" stop ", calls)

    def test_ownership_failure_stops_nothing(self):
        (self.bin / "foreign").touch()
        calls = self.launch("local-docker-test", "--run", expected=1)
        self.assertEqual(calls.count(" container inspect "), 2)
        self.assertNotIn("curl ", calls)
        self.assertNotIn(" stop ", calls)

    def test_matching_project_with_foreign_manifest_stops_nothing(self):
        (self.bin / "wrong-file").touch()
        calls = self.launch("local-docker-test", "--run", expected=1)
        self.assertNotIn("curl ", calls)
        self.assertNotIn(" stop ", calls)

    def test_changed_container_id_refuses_cleanup(self):
        (self.bin / "drift").touch()
        calls = self.launch("local-docker-test", "--run", expected=1)
        self.assertIn("curl ", calls)
        self.assertNotIn(" stop ", calls)

    def test_only_verified_ids_stopped_on_success_or_failure(self):
        calls = self.launch("local-docker-test", "--run")
        self.assertEqual(calls.count(" container stop "), 2)
        self.assertEqual(calls.count(" volume "), 2)
        self.assertEqual(calls.count(" volume ls "), 2)
        self.assertIn("curl --disable", calls)
        (self.bin / "bad-up").touch()
        calls = self.launch("local-docker-test", "--run", expected=23)
        self.assertEqual(calls.count(" container stop "), 2)
        self.assertEqual(calls.count(" volume "), 2)
        self.assertEqual(calls.count(" volume ls "), 2)
        self.assertNotIn("curl ", calls)

    def test_stop_failure_and_unignored_env_are_fatal(self):
        (self.bin / "bad-stop").touch()
        self.launch("local-docker-test", "--run", expected=1)
        (self.bin / "unignored").touch()
        calls = self.launch("local-docker-test", "--run", expected=1)
        self.assertNotIn("docker ", calls)
        self.assertFalse((self.repo / ".gitignore").exists())

    def test_smoke_refuses_external_urls_and_rejects_degraded_http_200(self):
        for url in ("https://example.invalid", "http://localhost:80@host", "http://127.0.0.1:0",
                    "http://localhost:65536", "http://127.0.0.1:80/path", ""):
            self.assertEqual(self.launch("smoke-local", url, expected=2), "")
        calls = self.launch("smoke-local", "http://localhost:8088")
        self.assertIn("127.0.0.1:8088/readyz", calls)
        (self.bin / "unprotected").touch()
        self.launch("smoke-local", expected=1)
        (self.bin / "degraded").touch()
        calls = self.launch("smoke-local", expected=1)
        self.assertNotIn("/actuator/", calls)


if __name__ == "__main__":
    unittest.main()
