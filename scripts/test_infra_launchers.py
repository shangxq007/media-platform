"""Offline launcher tests. Requires PyYAML. No engine, HTTP or database access."""
import os
from pathlib import Path
import re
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


# Commands are resolved only in a private allowlisted PATH. A new, unstubbed
# program in a launcher must fail in this fixture rather than run on the host.
DOCKER = r'''
if [[ $1 == compose ]]; then
    [[ $* == "compose --env-file /dev/null -p mp-config -f "*" config --quiet" ]]
    [[ -f $7 && $POSTGRES_PASSWORD == test-db && -z ${COMPOSE_FILE-} ]]
    [[ ! -f "$bin/bad-config" ]] || exit 19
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
        echo "$project|$PWD/docker-compose.dev.yml|$service" ;;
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

    def launch(self, script, *args, expected=0, **env):
        self.trace.write_text("")
        result = subprocess.run([self.repo / "scripts" / (script + ".sh"), *args], cwd=self.cwd,
                                env={"PATH": str(self.bin), "HOME": str(self.cwd), "PYTHONDONTWRITEBYTECODE": "1",
                                     "CDPATH": "/unused", **INPUTS, **env}, capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, expected, result.stderr)
        self.assertNotIn(INPUTS["POSTGRES_PASSWORD"], result.stdout + result.stderr)
        calls = self.trace.read_text()
        for token in (" down", " prune", " rm ", " logs ", " -v ", " POST", " --data "):
            self.assertNotIn(token, calls)
        return calls

    def test_default_is_config_only_from_another_directory(self):
        calls = self.launch("local-docker-test", COMPOSE_FILE="elsewhere")
        lines = [line for line in calls.splitlines() if line.startswith("docker ")]
        self.assertEqual(len(lines), 6)
        self.assertTrue(all(line.endswith(" config --quiet") for line in lines))
        self.assertIn("-f docker-compose.dev.yml --profile s3 config --quiet", calls)
        (self.bin / "bad-config").touch()
        self.launch("infra-validate", expected=19)

    def test_canonical_generator_exit_propagates(self):
        calls = self.launch("generate-jooq", expected=37)
        self.assertEqual(calls.strip(), "regenerate-jooq-schema.sh")

    def test_refuse_non_local_or_existing_environment(self):
        for name in ("DOCKER_HOST", "DOCKER_CONTEXT", "COMPOSE_PROJECT_NAME", "COMPOSE_FILE",
                     "COMPOSE_REMOVE_ORPHANS", "BUILDKIT_HOST", "SPRING_PROFILES_ACTIVE"):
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

    def test_changed_container_id_refuses_cleanup(self):
        (self.bin / "drift").touch()
        calls = self.launch("local-docker-test", "--run", expected=1)
        self.assertIn("curl ", calls)
        self.assertNotIn(" stop ", calls)

    def test_only_verified_ids_stopped_on_success_or_failure(self):
        calls = self.launch("local-docker-test", "--run")
        self.assertEqual(calls.count(" container stop "), 2)
        self.assertIn("curl --disable", calls)
        (self.bin / "bad-up").touch()
        calls = self.launch("local-docker-test", "--run", expected=23)
        self.assertEqual(calls.count(" container stop "), 2)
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
