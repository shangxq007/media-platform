"""Exercise the real static runtime checks on disposable copies."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import runtime_readiness as checks

ROOT = Path(__file__).resolve().parents[1]
ALLOW = "infra/egress/allowed-domains.txt"
OVERLAY = "infra/egress/compose.yml"
DEV = "docker-compose.dev.yml"
RENDERER = "remote-render-worker/src/main/resources/application.yml"
PROD = "platform-app/src/main/resources/application-prod.yml"
PROBE = {"EGRESS_PROXY_SMOKE_ENABLED": "true", "EGRESS_PROXY_SMOKE_URL": "https://probe.example.org/"}


class ReadinessTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.paths = ["infra/egress/sandbox-check.py", DEV, PROD, RENDERER, OVERLAY, ALLOW, "infra/egress/squid.conf", "Dockerfile",
                      "remote-render-worker/healthcheck.sh",
                      "remote-render-worker/Dockerfile", "sandbox-worker/Dockerfile",
                      "platform-app/src/main/resources/application.yml"]
        for name in self.paths:
            (self.root / name).parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(ROOT / name, self.root / name)

    def test_complete_and_strict(self):
        checks.validate(self.root, {})
        with self.assertRaises(checks.Invalid):
            checks.validate(self.root, PROBE, True)
        (self.root / ALLOW).write_text(".example.org\n")
        checks.validate(self.root, PROBE, True)

    def test_missing_and_empty_inputs(self):
        for name in self.paths:
            with self.subTest(path=name):
                p = self.root / name
                p.unlink()
                with self.assertRaises(checks.Invalid):
                    checks.validate(self.root, {})
                p.touch()
                with self.assertRaises(checks.Invalid):
                    checks.validate(self.root, {})
                shutil.copyfile(ROOT / name, p)

    def test_smoke_denials(self):
        for value in ("", "http://probe.example.org", "https://localhost", "https://169.254.169.254/",
                      "https://probe.example.org.bad/", "https://user@probe.example.org/", "https://evil-example.org",
                      "https://probe.example.org:22/", "https://probe.example.org/?x=1"):
            with self.subTest(value=value), self.assertRaises(checks.Invalid):
                checks.smoke(dict(PROBE, EGRESS_PROXY_SMOKE_URL=value), [".example.org"], True)
        for name in (".", "*", "*.example.org", ".com", "127.0.0.1", "foo.local", "a.b\n.a.b", "# empty"):
            with self.subTest(name=name), self.assertRaises(checks.Invalid):
                checks.domains(name, True)

    def test_mutated_real_inputs(self):
        for path, old, new in [
            (DEV, "services:", "include: [other.yml]\nservices:"),
            (OVERLAY, "services:", "include: [other.yml]\nservices:"),
            (OVERLAY, "  deploy:", "  deploy:\n    replicas: 0"),
            (OVERLAY, "internal: true", "internal: false"),
            (OVERLAY, "networks: [sandbox]", "networks: [api-proxy]"),
            (OVERLAY, "read_only: true", "read_only: false"),
            (OVERLAY, "no-new-privileges", "no-new-privileges:false"),
            (OVERLAY, "cap_drop: [ALL]", "cap_drop: []"),
            (OVERLAY, "http://egress-proxy:3128", "http://bad:8081"),
            (OVERLAY, "6.6-22.04_stable", "latest"),
            (OVERLAY, "13:13", "0:0"),
            (OVERLAY, "squid -Nz", "squid -N"),
            (OVERLAY, "&& exec", "; exec"),
            (OVERLAY, "&& exec", "&&"),
            (OVERLAY, "squid.conf &&", "other.conf &&"),
            (OVERLAY, "size=160m,uid=13", "size=160m,uid=0"),
            (OVERLAY, '"-k", "check"', '"-k", "shutdown"'),
            (OVERLAY, "create_host_path: false", "create_host_path: true"),
            (OVERLAY, "pids_limit: 256", "pids_limit: 256\n  pids_limit: 25"),
            (DEV, "SANDBOX_WORKER_MAX_OUTPUT_BYTES", "HTTP_PROXY"),
            (DEV, 'render-worker:\n    build:',
             'render-worker:\n    user: "0"\n    build:'),
            (DEV, 'source: /opt/media-platform/ffmpeg-v2',
             'source: /opt/media-platform/other'),
            (DEV, 'target: /opt/media-platform/ffmpeg-v2',
             'target: /opt/media-platform/ffmpeg-v2-typo'),
            (DEV, 'target: /opt/media-platform/ffmpeg-v2\n        read_only: true',
             'target: /opt/media-platform/ffmpeg-v2\n        read_only: false'),
            (DEV, 'target: /opt/media-platform/ffmpeg-v2\n        read_only: true\n        bind:\n          create_host_path: false',
             'target: /opt/media-platform/ffmpeg-v2\n        read_only: true\n        bind:\n          create_host_path: true'),
            (DEV, 'dockerfile: remote-render-worker/Dockerfile\n      target: development',
             'dockerfile: remote-render-worker/Dockerfile\n      target: runtime'),
            (DEV, '["CMD", "sh", "/app/healthcheck.sh"]',
             '["CMD", "true"]'),
            ('remote-render-worker/Dockerfile', 'ENTRYPOINT ["sh", "/app/healthcheck.sh", "--start"]',
             'ENTRYPOINT ["java", "-jar", "/app/app.jar"]'),
            ('remote-render-worker/Dockerfile', 'EXPOSE 8090',
             'EXPOSE 8081'),
            (DEV, 'APP_REMOTE_WORKER_INCARNATION_ID: ${APP_REMOTE_WORKER_INCARNATION_ID:?Supply a fresh local worker incarnation}',
             'APP_REMOTE_WORKER_INCARNATION_ID: static'),
            (DEV, 'APP_REMOTE_WORKER_API_KEY: ${APP_REMOTE_WORKER_API_KEY:?Supply a private local worker key}',
             'APP_REMOTE_WORKER_API_KEY: ""'),
            ('remote-render-worker/healthcheck.sh', 'X-Worker-Api-Key:',
             'Missing-Worker-Key:'),
            (DEV, 'APP_REMOTE_WORKER_RUNTIME_ID: local-transcode',
             'APP_REMOTE_WORKER_RUNTIME_ID: other'),
            ('infra/egress/compose.yml', 'networks: [render-proxy]',
             'networks: [render-proxy]\n    healthcheck: {disable: true}'),
            ('infra/egress/compose.yml', 'networks: [render-proxy]',
             'networks: [render-proxy]\n    tmpfs: ["/app:rw"]'),
            (OVERLAY, "networks: [sandbox]", "networks: [sandbox, outbound]"),
            (OVERLAY, "networks: [sandbox]", "networks: [sandbox]\n    tmpfs: ['/input:rw']"),
            (DEV, "  sandbox-worker:", "  sandbox-worker:\n    command: ['--server.port=8081']"),
            (DEV, "  sandbox-worker:", "  sandbox-worker:\n    volumes: ['/tmp:/input']"),
            (DEV, "8091:8091", "8081:8091"),
            (DEV, "SANDBOX_WORKER_MAX_OUTPUT_BYTES:", "JAVA_TOOL_OPTIONS: -Dserver.port=8090\n      SANDBOX_WORKER_MAX_OUTPUT_BYTES:"),
            (DEV, "PLATFORM_RUNTIME_ROLE: API", "PLATFORM_RUNTIME_ROLE: API\n      SANDBOX_ENABLED: 'true'"),
            (DEV, "POSTGRES_USER:", "APP_SANDBOX_WORKER_API_KEY_FILE: /input/key\n      POSTGRES_USER:"),
            (DEV, "8090:8090", "8081:8090"),
            (RENDERER, "port: 8090", "port: 8081"),
            (RENDERER, "server:", "server.port: 8081\nserver:"),
            (DEV, "APP_REMOTE_WORKER_API_KEY:", "SERVER_PORT: 8081\n      APP_REMOTE_WORKER_API_KEY:"),
            (DEV, "  render-worker:", "  render-worker:\n    command: ['--server.port=8081']"),
            (OVERLAY, "networks: [render-proxy]\n    environment:",
             "networks: [render-proxy]\n    environment:\n      JAVA_TOOL_OPTIONS: -Dserver.port=8081"),
            (PROD, "dev-auth-endpoint: false", "dev-auth-endpoint: true"),
            (PROD, "${APP_JWT_SECRET}", "unsafe"),
            ("infra/egress/squid.conf", "http_access deny all", "http_access allow all"),
            ("Dockerfile", "USER spring:spring", "USER root"),
        ]:
            with self.subTest(path=path, value=old):
                original = (ROOT / path).read_text()
                self.assertIn(old, original)
                (self.root / path).write_text(original.replace(old, new, 1))
                with self.assertRaises((ValueError, KeyError, IndexError)):
                    checks.validate(self.root, {})
                (self.root / path).write_text(original)

    def test_comparison_environment_is_role_scoped(self):
        import runpy
        build = runpy.run_path(str(self.root / "infra/egress/sandbox-check.py"))["service_environment"]
        sandbox = build("sandbox-worker", {"PWD": "/ignored"})
        self.assertEqual(set(sandbox), {"PATH", "LANG", "HOME", "SANDBOX_WORKER_MAX_EXECUTION_SECONDS",
                                        "SANDBOX_WORKER_MAX_OUTPUT_BYTES"})
        for key in ("HTTPS_PROXY", "http_proxy", "JAVA_TOOL_OPTIONS", "SPRING_DATASOURCE_PASSWORD",
                    "SERVER_PORT", "APP_JWT_SECRET", "APP_STORAGE_LOCAL_ROOT", "SANDBOX_WORKER_MAX_OUTPUT_BYTES"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                build("sandbox-worker", {key: "unreviewed"})
        with self.assertRaises(ValueError):
            build("api", {})
        api = dict.fromkeys(("SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_PASSWORD", "APP_JWT_SECRET",
                             "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI", "APP_SECURITY_OAUTH2_AUDIENCE",
                             "APP_STORAGE_LOCAL_ROOT", "TEMPORAL_TARGET", "TEMPORAL_NAMESPACE"), "fixture")
        self.assertEqual(build("api", api)["SPRING_DATASOURCE_USERNAME"], "mp_api")
        for key in ("SANDBOX_WORKER_API_KEY_FILE", "APP_SANDBOX_ENABLED", "JDK_JAVA_OPTIONS", "PLATFORM_RUNTIME_ROLE"):
            with self.assertRaises(ValueError):
                build("api", dict(api, **{key: "unreviewed"}))

    def test_private_comparison_is_opt_in(self):
        launcher = self.root / "infra/egress/sandbox-check.py"
        for role in ("api", "sandbox-worker", "renderer", "proxy", "workflow", "media"):
            with self.subTest(role=role):
                result = subprocess.run(["/usr/bin/python3", "-IB", launcher, role],
                                        env={}, capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stderr, b"Private sandbox comparison refused\n")
        launcher.write_bytes(launcher.read_bytes() + b"\n")
        with self.assertRaises(checks.Invalid):
            checks.validate(self.root, {})

    def test_worker_launch_bytes(self):
        for name in ("remote-render-worker/healthcheck.sh", "remote-render-worker/Dockerfile"):
            with self.subTest(name=name):
                source = (ROOT / name).read_bytes()
                self.assertIn(b"\n", source)
                (self.root / name).write_bytes(source.replace(b"\n", b"\r\n"))
                with self.assertRaises(checks.Invalid):
                    checks.validate(self.root, {})
                (self.root / name).write_bytes(source)

    def test_real_entry_exit_status(self):
        for name in ("validate-production-readiness.sh", "verify-egress-smoke-config.sh"):
            for args, path, success in (([], os.defpath, True), (["--strict"], os.defpath, False),
                                        (["unexpected"], os.defpath, False), ([], "/missing", False)):
                r = subprocess.run(["/bin/bash", str(ROOT / "scripts" / name), *args], env={"PATH": path},
                                   cwd=self.root, capture_output=True)
                self.assertEqual(r.returncode == 0, success, (name, args, r.stderr[:130]))


if __name__ == "__main__":
    unittest.main()
