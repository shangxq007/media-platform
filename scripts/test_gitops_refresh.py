"""Offline only: python3 -B scripts/test_gitops_refresh.py (Linux, PyYAML).

All mutations, simulated faults, subprocesses and synthetic coordinates stay
inside throwaway miniature repositories. No workflow or service is started.
"""
import copy
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[1]
REGISTRY = "registry.invalid/media-platform"
TAG = "git-e22d903bfbfe"
UPDATE = "scripts/update-gitops-manifests.sh"
RENDER = "scripts/render-k8s-manifests.sh"
VALIDATE = "scripts/validate-production-readiness.sh"
EGRESS = "scripts/verify-egress-smoke-config.sh"
IMPLEMENTATION = "k8s/gitops_refresh.py"


def members(folder):
    result = {}
    for path in sorted(folder.rglob("*")):
        if path.is_symlink():
            value = "link"
        elif path.is_file():
            value = hashlib.sha256(path.read_bytes()).hexdigest()
        else:
            value = "directory"
        result[str(path.relative_to(folder))] = value
    return result


def raw_tree(folder):
    """Independent byte oracle. Include empty directories and refuse aliasing."""
    result = {}
    for path in folder.rglob("*"):
        key = path.relative_to(folder).as_posix()
        if path.is_symlink():
            result[key] = ("link", os.readlink(path))
        else:
            result[key] = path.read_bytes() if path.is_file() else None
    return result


def digest(folder):
    return hashlib.sha256(json.dumps(members(folder), sort_keys=True).encode()).hexdigest()


def documents(folder):
    index = yaml.safe_load((folder / "kustomization.yaml").read_bytes())
    names = index["resources"]
    if (len(names) != len(set(names)) or set(names) != {f.name for f in folder.glob("*.yaml")}
            - {"kustomization.yaml"} or any(Path(n).name != n for n in names)):
        raise ValueError("resource list")
    docs = {}
    for name in names:
        for doc in yaml.safe_load_all((folder / name).read_bytes()):
            key = doc["kind"], doc["metadata"]["name"]
            if key in docs:
                raise ValueError("duplicate identity")
            docs[key] = doc
    return docs


def findings(docs, namespace, settings, generated=True):
    """Independent YAML checks. External prerequisites remain unresolved."""
    errors = set()

    def check(condition, label):
        if not condition:
            errors.add(label)

    check(("Namespace", namespace) in docs, "namespace")
    by_role = {}
    for (kind, name), obj in docs.items():
        if kind != "Namespace":
            check(obj["metadata"].get("namespace") == namespace, "namespace")
        if kind == "Deployment":
            by_role[name] = obj
        if kind == "HorizontalPodAutoscaler":
            target = obj["spec"]["scaleTargetRef"]
            check((target["kind"], target["name"]) in docs, "autoscaler")
        if kind == "NetworkPolicy":
            for rule in obj["spec"].get("egress", []):
                for peer in rule.get("to", []):
                    if "namespaceSelector" in peer:
                        labels = peer["podSelector"]["matchLabels"]
                        want = "kube-system" if labels.get("k8s-app") == "kube-dns" else namespace
                        check(peer["namespaceSelector"]["matchLabels"] == {"kubernetes.io/metadata.name": want},
                              "policy namespace")

    # NetworkPolicy rules address Pod ports, not the Service front door.
    policy = docs["NetworkPolicy", "render-worker-egress-policy"]["spec"]
    api_peers = [rule for rule in policy["egress"] if any(
        peer.get("podSelector", {}).get("matchLabels", {}).get("component") == "api"
        for peer in rule["to"])]
    check(len(api_peers) == 1 and api_peers[0]["ports"] == [{"protocol": "TCP", "port": 8080}],
          "worker egress to API")
    for role, (external, internal) in {"api": (80, 8080), "render-worker": (80, 8090),
                                       "sandbox-worker": (8091, 8091), "egress-proxy": (3128, 3128)}.items():
        service = docs["Service", role]
        selector = service["spec"]["selector"]
        matches = [n for n, d in by_role.items()
                   if d["metadata"].get("namespace") == service["metadata"].get("namespace")
                   and selector.items() <= d["spec"]["template"]["metadata"]["labels"].items()]
        check(matches == [role], "selector")
        policy_name = role + ("-egress-policy" if role in ("api", "render-worker") else "-network-policy")
        network = docs["NetworkPolicy", policy_name]
        labels = network["spec"]["podSelector"]["matchLabels"]
        selected = [n for n, d in by_role.items()
                    if d["metadata"].get("namespace") == network["metadata"].get("namespace")
                    and labels.items() <= d["spec"]["template"]["metadata"]["labels"].items()]
        check(selected == [role], "policy selector")
        pod = by_role[role]["spec"]["template"]["spec"]
        container, = pod["containers"]
        port, = service["spec"]["ports"]
        declared = [p["containerPort"] for p in container["ports"]
                    if port["targetPort"] in (p.get("name"), p["containerPort"])
                    and p.get("protocol", "TCP") == port.get("protocol", "TCP")]
        check(port["port"] == external and declared == [internal], "service route")
        if role == "egress-proxy":
            check(container["image"] == "ubuntu/squid:6.6-22.04_stable", "proxy reference")
        elif generated:
            check(container["image"] == f"{REGISTRY}/platform-{role}:{TAG}", "core reference")
        for volume in pod.get("volumes", []):
            if "persistentVolumeClaim" in volume:
                check(("PersistentVolumeClaim", volume["persistentVolumeClaim"]["claimName"]) in docs, "volume")
            if "configMap" in volume:
                check(("ConfigMap", volume["configMap"]["name"]) in docs, "volume")
        if role not in ("api", "render-worker"):
            continue
        env = {}
        for source in container["envFrom"]:
            if "configMapRef" in source:
                env.update(docs["ConfigMap", source["configMapRef"]["name"]]["data"])
            else:
                check(("Secret", source["secretRef"]["name"]) in docs, "secret")
        env.update({row["name"]: row.get("value") for row in container["env"]})
        check(env["SERVER_PORT"] == str(internal), "effective process port")
        check(env["SPRING_PROFILES_ACTIVE"] == "prod" and env["APP_SECURITY_ENABLED"] == "true", "profile")
        check(env["SPRING_DATASOURCE_URL"] == f"jdbc:postgresql://postgresql.{namespace}.svc.cluster.local:5432/platform"
              and env["APP_REMOTE_WORKER_CALLBACK_URL"] == f"http://api.{namespace}.svc.cluster.local:80", "DNS")
        if role == "render-worker":
            binding, = [r["valueFrom"]["secretKeyRef"] for r in container["env"] if r["name"] == "APP_REMOTE_WORKER_API_KEY"]
            check(not binding.get("optional") and binding["key"] == "APP_REMOTE_WORKER_API_KEY"
                  and binding["key"] in docs["Secret", binding["name"]]["stringData"], "required key")
            for probe in ("readinessProbe", "livenessProbe"):
                check(container[probe].get("exec", {}).get("command") == ["sh", "/app/healthcheck.sh"], "worker probe")

    ingress = docs["Ingress", "api-ingress"]["spec"]
    rule, = ingress["rules"]
    tls, = ingress["tls"]
    service = rule["http"]["paths"][0]["backend"]["service"]
    check(service == {"name": "api", "port": {"number": 80}}, "ingress route")
    check(rule["host"] == settings["host"] and tls["hosts"] == [rule["host"]]
          and tls["secretName"] == settings["tlsSecret"], "TLS")
    return errors


# cp runs only in the miniature repo. Never substitute a program in the caller's PATH.
COPY_FAULT = """#!/bin/bash
set -eu
echo "$FAULT" > "$HOME/reached"
dest="${!#}"
case "$FAULT" in
  zero) exit 1 ;;
  empty) exit 0 ;;
  five|silent-five)
    /bin/cp -- "${@:1:5}" "$dest"
    test "$FAULT" = silent-five
    exit ;;
esac
/bin/cp -- "$@"
case "$FAULT" in
  corrupt) echo corrupt >> "$dest/hpa.yaml" ;;
  missing) unlink "$dest/service-api.yaml" ;;
  extra) echo extra > "$dest/extra.yaml" ;;
  duplicate) /bin/cp "$dest/hpa.yaml" "$dest/ingress.yaml" ;;
  linked) ln -s "$HOME/gitops/production/README.md" "$dest/README.md" ;;
  failed-write) exit 28 ;;
esac
"""

# Instrument the real atomic syscall only in a child interpreter running a
# copied implementation. SIGKILL prevents finally/cleanup from masking faults.
INTERRUPT = """
import ctypes, os, signal, subprocess, sys
from pathlib import Path
sys.path.insert(0, str(Path.cwd() / "k8s"))
import gitops_refresh as app
lib = ctypes.CDLL(None, use_errno=True)
real = lib.renameat2
calls = 0
def switch(*args):
    global calls
    calls += 1
    when = sys.argv[1]
    if when == "compete" and calls == 1:
        other = subprocess.run(["scripts/update-gitops-manifests.sh", "staging"], capture_output=True)
        assert other.returncode and b"BlockingIOError" in other.stderr
    if when == "unsupported":
        ctypes.set_errno(38)
        return -1
    if when == "before" or (when == "between" and calls == 2):
        os.kill(os.getpid(), signal.SIGKILL)
    result = real(*args)
    if when == "after" and calls == 2 and not result:
        os.kill(os.getpid(), signal.SIGKILL)
    return result
lib.renameat2 = switch
ctypes.CDLL = lambda *a, **kw: lib
app.refresh("update", "staging")
"""


# Fail the parent barrier only after observing the real switch. The child
# runs the copied CLI including its actual exception/exit handling.
RECOVERY_FAULT = """
import errno, os, runpy, signal, sys
from pathlib import Path
environment, role, fault, mode = sys.argv[1:]
parent = Path.cwd() / ("build/k8s" if role == "build" else "gitops")
live = parent / environment
before = live.stat().st_ino if live.exists() else None
sync = os.fsync
def inject(fd):
    if os.path.samestat(os.fstat(fd), parent.stat()):
        if fault == "eio" and live.exists() and live.stat().st_ino != before:
            raise OSError(errno.EIO, "injected after switch")
        if fault == "resume":
            os.kill(os.getpid(), signal.SIGKILL)
        if fault == "cleanup" and Path(f".gitops-refresh-{environment}.confirmed").exists():
            os.kill(os.getpid(), signal.SIGKILL)
    sync(fd)
os.fsync = inject
sys.argv = ["k8s/gitops_refresh.py", mode, environment]
runpy.run_path(sys.argv[0], run_name="__main__")
"""


class Refresh(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.repo = Path(tmp.name)
        for src in ("gitops", "k8s"):
            shutil.copytree(ROOT / src, self.repo / src)
        (self.repo / "scripts").mkdir()
        for entry in (UPDATE, RENDER, VALIDATE, EGRESS):
            shutil.copy2(ROOT / entry, self.repo / entry)
        self.assertEqual((ROOT / IMPLEMENTATION).read_bytes(), (self.repo / IMPLEMENTATION).read_bytes())
        self.stage = self.repo / "gitops/staging"
        self.prod = self.repo / "gitops/production"
        self.build = self.repo / "build/k8s/staging"
        (self.stage / "notes/empty").mkdir(parents=True)
        (self.stage / "notes/.private").write_bytes(b"\x00\xff")
        (self.stage / "owner.txt").write_bytes(b"preserve\n")
        self.unmanaged = self.other_files()
        shim = self.repo / "bin/cp"
        shim.parent.mkdir()
        shim.write_text(COPY_FAULT)
        shim.chmod(0o700)
        self.env = dict(HOME=str(self.repo), TMPDIR=str(self.repo), PATH=os.environ["PATH"],
                        REGISTRY=REGISTRY, IMAGE_TAG=TAG)

    def other_files(self):
        return {k: v for k, v in members(self.stage).items() if not k.endswith(".yaml")}

    def state(self):
        return {key: digest(folder) for key, folder in
                (("staging", self.stage), ("production", self.prod), ("artifact", self.build),
                 ("production_artifact", self.build.with_name("production")))}

    def protected(self):
        return (raw_tree(self.repo / "build"), raw_tree(self.repo / "gitops"),
                {p.name: p.read_bytes() for p in self.repo.glob(".gitops-refresh-*")})

    def refuse(self, label, environment, **env):
        before = self.protected()
        self.invoke(label, (UPDATE, environment), expected=1, **env)
        self.assertEqual(before, self.protected(), label)

    def invoke(self, case, command=(UPDATE, "staging"), expected=0, **env):
        before = self.state()
        marker = self.repo / "reached"
        marker.unlink(missing_ok=True)
        if "FAULT" in env:
            env["PATH"] = str(self.repo / "bin") + os.pathsep + self.env["PATH"]
        p = subprocess.run(command, cwd=self.repo, env={**self.env, **env},
                           text=True, capture_output=True, timeout=20)
        after = self.state()
        print(json.dumps(dict(case=case, exit=p.returncode, expected=expected,
                              copy_fault=marker.read_text().strip() if marker.exists() else None,
                              before=before, after=after), sort_keys=True))
        self.assertEqual(p.returncode, expected, case)
        if expected == 1:
            self.assertEqual(before, after, case)
        if "production" not in command:
            self.assertEqual(before["production"], after["production"], case)
        return p.stdout

    def test_copy_failures(self):
        self.invoke("seed", IMAGE_TAG="git-000000000001")
        for fault in ("zero", "five", "silent-five", "empty", "corrupt", "missing",
                      "extra", "duplicate", "linked", "failed-write"):
            with self.subTest(fault=fault):
                self.invoke(fault, expected=1, FAULT=fault)
                self.assertEqual((self.repo / "reached").read_text().strip(), fault)
                self.assertEqual(self.other_files(), self.unmanaged)
        self.invoke("retry")

    def test_preflight(self):
        for name in ("", "prod", "../production", "staging/", "staging\n"):
            self.invoke("environment", (UPDATE, name), expected=1)
        self.invoke("extra argument", (UPDATE, "staging", "production"), expected=1)
        for registry in ("", "a.invalid//path", "a.invalid/..", "r.invalid:99999", "a.invalid/a b",
                         "https://r.invalid", "r.invalid/a&b", "r.invalid\nx"):
            self.invoke("registry", REGISTRY=registry, expected=1)
        for tag in ("", "latest", "dev", "../production", "a&b", "-starts", "x" * 129):
            self.invoke("tag", IMAGE_TAG=tag, expected=1)
        self.assertFalse(self.build.exists())
        # The reference sentinel is not a valid known projection. Refuse it
        # during preflight, separately from the actual copy injections above.
        self.stage.rename(self.repo / "prior")
        self.stage.mkdir()
        (self.stage / "old-test.yaml").write_text("kind: Test\n")
        for fault in ("zero", "five"):
            self.invoke("unknown prior", expected=1, FAULT=fault)
            self.assertFalse((self.repo / "reached").exists())
        self.assertFalse(self.build.exists())

    def test_links_stale_and_readonly(self):
        self.stage.rename(self.repo / "prior")
        self.stage.symlink_to(self.prod)
        self.invoke("adjacent symlink", expected=1)
        self.stage.unlink()
        (self.repo / "prior").rename(self.stage)
        protected = self.prod / "README.md"
        for folder in (self.stage, self.repo / "k8s/base"):
            link = folder / "other"
            link.symlink_to(protected)
            self.invoke("member symlink", expected=1)
            link.unlink()
            os.link(protected, link)
            self.invoke("member hard link", expected=1)
            link.unlink()
        self.stage.chmod(0o555)
        self.invoke("read-only", expected=1)
        self.stage.chmod(0o755)
        self.build.parent.mkdir(parents=True)
        self.build.symlink_to(self.stage)
        self.invoke("overlap", expected=1)
        self.build.unlink()
        self.build.mkdir()
        (self.build / "stale.yaml").write_text("stale\n")
        self.invoke("stale folder", expected=1)

    def test_reverse_aliases(self):
        neighbour = self.build.with_name("production")
        neighbour.parent.mkdir(parents=True)
        neighbour.symlink_to(self.build)
        self.invoke("dangling reverse artifact", expected=1)
        self.assertFalse(self.build.exists())
        neighbour.unlink()
        self.invoke("complete original", IMAGE_TAG="git-000000000001")
        for other, target in ((self.prod, self.stage), (neighbour, self.build)):
            with self.subTest(other=other.parent.name):
                saved = self.repo / "unlinked"
                exists = other.exists()
                if exists:
                    other.rename(saved)
                other.symlink_to(target)
                self.invoke("reverse " + other.parent.name, expected=1)
                self.assertTrue(other.is_symlink())
                other.unlink()
                if exists:
                    saved.rename(other)
                else:
                    other.mkdir()
                (other / "cross-link").symlink_to(target / "service-api.yaml")
                self.invoke("reverse member " + other.parent.name, expected=1)
                (other / "cross-link").unlink()
        self.invoke("retry after removing aliases")

    def test_resource_closure(self):
        self.invoke("complete prior", IMAGE_TAG="git-000000000001")
        base = self.repo / "k8s/base"
        ingress_host = "api.media-platform.example.com"
        for role in ("api", "render-worker", "sandbox-worker", "egress-proxy"):
            path = base / f"service-{role}.yaml"
            original = path.read_text()
            for mutation, changed in (
                ("truncated", original.split("spec:\n")[0]),
                ("duplicate selector", original + "  selector:\n    app: other\n"),
                ("wrong selector", original.replace("  selector:\n    app: ", "  selector:\n    app: other-")),
                ("duplicate port", original + "  ports:\n    - port: 80\n      targetPort: 8080\n"),
                ("wrong port", original.replace("- port: ", "- port: 9")),
                ("wrong backend", original.replace("targetPort: ", "targetPort: 9")),
            ):
                with self.subTest(role=role, change=mutation):
                    self.assertNotEqual(original, changed)
                    path.write_text(changed)
                    self.invoke(role + " " + mutation, expected=1)
                    path.write_text(original)
        for case, stem, old, new in (
            ("single TLS suffix", "ingress", "- " + ingress_host, "- " + ingress_host + ".invalid"),
            ("single rule suffix", "ingress", "host: " + ingress_host, "host: " + ingress_host + ".invalid"),
            ("TLS Secret suffix", "ingress", "secretName: api-tls", "secretName: api-tls-old"),
            ("duplicate TLS Secret", "ingress", "secretName: api-tls", "secretName: api-tls\n      secretName: other"),
            ("extra TLS host", "ingress", "- " + ingress_host, "- " + ingress_host + "\n        - extra.invalid"),
            ("Ingress backend", "ingress", "name: api\n", "name: api-old\n"),
            ("Ingress port", "ingress", "number: 80", "number: 8080"),
            ("API Secret", "deployment-api", "name: app-secrets", "name: app-secrets-old"),
            ("worker Secret", "deployment-render-worker", "name: app-secrets", "name: app-secrets-old"),
            ("worker Secret key", "deployment-render-worker", "key: APP_REMOTE_WORKER_API_KEY",
             "key: APP_REMOTE_WORKER_API_KEY_OLD"),
            ("worker config", "deployment-render-worker", "name: app-config", "name: app-config-old"),
            ("duplicate override", "deployment-render-worker", 'value: "8090"',
             'value: "8090"\n            - name: SERVER_PORT\n              value: "8081"'),
            ("worker role", "deployment-render-worker", "component: render-worker", "component: api"),
            ("missing worker key", "secret", "APP_REMOTE_WORKER_API_KEY:", "OBSOLETE:"),
            ("wrong autoscaler", "hpa", "name: render-worker\n", "name: api\n"),
            ("wrong volume claim", "deployment-api", "claimName: app-data", "claimName: app-data-old"),
            ("wrong mount", "deployment-egress-proxy", "subPath: squid.conf", "subPath: squid.conf-old"),
            ("wrong proxy config", "deployment-egress-proxy", "name: egress-proxy-config", "name: missing"),
        ):
            with self.subTest(change=case):
                path = base / (stem + ".yaml")
                original = path.read_text()
                self.assertIn(old, original)
                path.write_text(original.replace(old, new))
                self.invoke(case, expected=1)
                path.write_text(original)
        # The check constrains business fields, not complete template bytes.
        proxy = base / "deployment-egress-proxy.yaml"
        proxy.write_text(proxy.read_text().replace('memory: "128Mi"', 'memory: "132Mi"'))
        self.invoke("valid independent sizing")
        self.assertIn('memory: "132Mi"', (self.stage / proxy.name).read_text())

    def test_ingress_header_terminators(self):
        source = self.repo / "k8s/base/ingress.yaml"
        original = source.read_bytes()
        key = "nginx.ingress.kubernetes.io/configuration-snippet"

        def snippet(data):
            return yaml.safe_load(data)["metadata"]["annotations"][key]

        lines = snippet(original).splitlines()
        self.assertEqual([line.endswith(";") for line in lines], [True, True, True, False])
        expected = lines[:3] + [lines[3] + ";"]
        self.assertTrue(all(line.startswith("add_header ") for line in expected))
        last = lines[3].encode()
        self.assertEqual(original.count(last), 1)
        terminated = original.replace(last, last + b";")
        environments = ("staging", "production")
        roots = [self.repo / folder / name for folder in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            self.invoke(name + " historical header input", (UPDATE, name))
            self.assertEqual(source.read_bytes(), original)
        for root in roots:
            self.assertEqual(snippet((root / source.name).read_bytes()).splitlines(), expected)
            (root / "owner.bin").write_bytes(b"\xff\x00")
        baseline = self.protected()

        source.write_bytes(terminated)
        for name in environments:
            for entry in (RENDER, UPDATE):
                self.invoke(name + " already terminated " + entry, (entry, name))
                self.assertEqual(source.read_bytes(), terminated)
                self.assertEqual(self.protected(), baseline)

        identities = [root.stat().st_ino for root in roots]
        for label, broken in (
            ("unrecognized unterminated input", original + b"# changed source\n"),
            ("missing earlier terminator", terminated.replace(b"always;", b"always", 1)),
            ("duplicate terminator", terminated.replace(last + b";", last + b";;")),
            ("extra directive", terminated.replace(last + b";", last + b";\n      include /tmp/unverified;")),
            ("altered header", terminated.replace(b"accelerometer=()", b"accelerometer=*")),
        ):
            self.assertNotEqual(broken, terminated)
            source.write_bytes(broken)
            for name in environments:
                for entry in (RENDER, UPDATE):
                    self.invoke(name + " " + label + " " + entry, (entry, name),
                                expected=1, IMAGE_TAG="git-222222222222")
                    self.assertEqual(source.read_bytes(), broken)
                    self.assertEqual(self.protected(), baseline)
                    self.assertEqual([root.stat().st_ino for root in roots], identities)
        source.write_bytes(original)
        for name in environments:
            self.invoke(name + " header correction retry", (UPDATE, name))
            self.assertEqual(self.protected(), baseline)
            self.assertEqual(source.read_bytes(), original)

    def test_ingress_host_and_tls_scalars(self):
        environments = ("staging", "production")
        roots = [self.repo / parent / name for parent in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            self.invoke(name + " DNS seed", (UPDATE, name))
        for root in roots:
            (root / "owner.bin").write_bytes(b"\xff\x00")
        baseline = self.protected()
        longest = ".".join(["a" * 63] * 3 + ["b" * 61])
        self.assertEqual(len(longest), 253)

        for name in environments:
            overlay = self.repo / "k8s/overlays" / name / "environment.yaml"
            original = overlay.read_text()
            settings = yaml.safe_load(original)
            identities = [root.stat().st_ino for root in roots]
            for field, invalid in (
                ("host", (
                    "192.0.2.1", "192.000.002.001", "0300.0.2.1", "192.513", "0xc0.0x0.0x2.0x1",
                    "3221225985", "2001:db8::1", "[2001:db8::1]", "1.2e-3", "api.123",
                    "https://api.invalid", "api.invalid:443", "api.invalid/path", "user@api.invalid",
                    "api..invalid", "api.invalid.", "-api.invalid", "a" * 64 + ".invalid", longest + "b",
                )),
                ("tlsSecret", ("yes", "null", "0xdead", "0b11", "0o17", "1e-2", "2026-12-31", "a" * 64)),
            ):
                key = field + ": "
                for value in invalid:
                    broken = original.replace(key + settings[field], key + value)
                    self.assertNotEqual(broken, original)
                    overlay.write_text(broken)
                    for entry in (RENDER, UPDATE):
                        case = f"{name} invalid {field} {value} {entry}"
                        self.invoke(case, (entry, name), expected=1, IMAGE_TAG="git-222222222222")
                        self.assertEqual(self.protected(), baseline, case)
                        self.assertEqual([root.stat().st_ino for root in roots], identities, case)
                        self.assertEqual(overlay.read_text(), broken, case)

            # Numeric and hex-looking DNS labels remain valid. Check actual
            # YAML types and values independently in both published sets.
            for host, tls in (("192.0.2.1.edge-01.cafe", "0xdead-beef"), (longest, "a" * 63)):
                valid = original.replace(settings["host"], host).replace(settings["tlsSecret"], tls)
                overlay.write_text(valid)
                self.invoke(name + " valid DNS and external TLS", (UPDATE, name))
                for root in roots:
                    if root.name == name:
                        spec = yaml.safe_load((root / "ingress.yaml").read_bytes())["spec"]
                        self.assertEqual([rule["host"] for rule in spec["rules"]], [host])
                        self.assertEqual(spec["tls"], [{"hosts": [host], "secretName": tls}])
                    self.assertEqual((root / "owner.bin").read_bytes(), b"\xff\x00")
                self.assertEqual(overlay.read_text(), valid)
            overlay.write_text(original)
            self.invoke(name + " DNS restore", (UPDATE, name))
            self.assertEqual(self.protected(), baseline)

    def test_tls_secret_conflict(self):
        environments = ("staging", "production")
        roots = [self.repo / parent / name for parent in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            self.invoke(name + " external TLS seed", (UPDATE, name), IMAGE_TAG="git-111111111111")
        for folder in roots:
            (folder / "owner.bin").write_bytes(b"\xff\x00")

        for name in environments:
            overlay = self.repo / "k8s/overlays" / name / "environment.yaml"
            original = overlay.read_text()
            settings = yaml.safe_load(original)
            reference = "tlsSecret: " + settings["tlsSecret"]
            self.assertEqual(original.count(reference), 1)
            overlay.write_text(original.replace(reference, "tlsSecret: app-secrets"))
            before = self.protected()
            identities = [folder.stat().st_ino for folder in roots]
            for entry in (RENDER, UPDATE):
                self.invoke(name + " TLS conflicts with Opaque Secret " + entry, (entry, name), expected=1)
                self.assertEqual(before, self.protected())
                self.assertEqual([folder.stat().st_ino for folder in roots], identities)

            # A distinct external name remains valid even with a shared prefix.
            external = "app-secrets-tls"
            overlay.write_text(original.replace(reference, "tlsSecret: " + external))
            self.invoke(name + " external TLS retry", (UPDATE, name))
            for parent in ("build/k8s", "gitops"):
                folder = self.repo / parent / name
                docs = documents(folder)
                ingress = docs["Ingress", "api-ingress"]
                secret = docs["Secret", "app-secrets"]
                self.assertEqual(secret["type"], "Opaque")
                self.assertEqual(secret["metadata"]["namespace"], ingress["metadata"]["namespace"])
                self.assertEqual(ingress["spec"]["tls"], [{"hosts": [settings["host"]], "secretName": external}])
                self.assertNotIn(("Secret", external), docs)
                self.assertEqual((folder / "owner.bin").read_bytes(), b"\xff\x00")

    def test_storage_admission(self):
        pvc = self.repo / "k8s/base/pvc.yaml"
        original = pvc.read_text()
        prefix, request = original.split("  resources:\n")
        storage_class = "  storageClassName: nfs-client\n"
        self.assertTrue(request.endswith(storage_class))
        bad = {
            "pvc_truncated": prefix,
            "pvc_without_request": prefix + storage_class,
            "missing storage key": original.replace("storage:", "memory:"),
            "missing class": original.replace(storage_class, ""),
            "different class": original.replace("nfs-client", "unknown"),
            "exclusive mode": original.replace("ReadWriteMany", "ReadWriteOnce"),
            "missing modes": original.replace("  accessModes:\n    - ReadWriteMany\n", ""),
            "duplicate mode": original.replace("ReadWriteMany", "ReadWriteMany\n    - ReadWriteMany"),
            "raw block": original + "  volumeMode: Block\n",
            "wrong identity": original.replace("app-data", "other-data"),
        }
        for invalid in ("", "null", "~", '""', '" "', "0", "0Gi", "-1Gi", '"-4Gi"', "0.0Mi",
                        "bogus", "1GiB", "true", "1m", "1.0001Gi", "0.001Ki", "8Ei", "[]"):
            bad["invalid capacity " + invalid] = original.replace("50Gi", invalid)
        for environment in ("staging", "production"):
            self.invoke("complete storage control", (UPDATE, environment), IMAGE_TAG="git-111111111111")
            for case, content in bad.items():
                with self.subTest(environment=environment, case=case):
                    self.assertNotEqual(content, original)
                    pvc.write_text(content)
                    self.refuse(case, environment)
            for valid in ("64Gi", '"750Mi"', "1.5Gi", "2T", "1024", "50Gi"):
                pvc.write_text(original.replace("50Gi", valid))
                self.invoke("storage retry " + valid, (UPDATE, environment))
                for parent in ("build/k8s", "gitops"):
                    body = self.repo / parent / environment / pvc.name
                    spec = yaml.safe_load(body.read_bytes())["spec"]
                    self.assertEqual(str(spec["resources"]["requests"]["storage"]), valid.strip('"'))
                    self.assertEqual(spec["accessModes"], ["ReadWriteMany"])
                    self.assertEqual(spec["storageClassName"], "nfs-client")

    def test_volume_sources_and_secret_overrides(self):
        base = self.repo / "k8s/base"
        worker = "deployment-render-worker"
        api = "deployment-api"
        proxy = "deployment-egress-proxy"
        sandbox = "deployment-sandbox-worker"
        tmp = "          emptyDir:\n            sizeLimit: "
        missing = "          persistentVolumeClaim:\n            claimName: missing"
        row = ("            - name: APP_REMOTE_WORKER_API_KEY\n"
               "              valueFrom:\n"
               "                secretKeyRef:\n"
               "                  name: app-secrets\n"
               "                  key: APP_REMOTE_WORKER_API_KEY\n"
               "                  optional: false\n")
        env = "          env:\n"
        cases = [
            ("worker tmp missing PVC", worker, tmp + "2Gi", missing),
            ("worker tmp existing but wrong PVC", worker, tmp + "2Gi", missing.replace("missing", "app-data")),
            ("worker mixed sources", worker, tmp + "2Gi", tmp + "2Gi\n" + missing),
            ("worker tmp invalid limit", worker, tmp + "2Gi", tmp + "0Gi"),
            ("API tmp missing ConfigMap", api, tmp + "500Mi", "          configMap:\n            name: missing"),
            ("API data mixed sources", api, "claimName: app-data", "claimName: app-data\n" + tmp + "1Gi"),
            ("API data subpath", api, "mountPath: /data/platform", "mountPath: /data/platform\n              subPath: x"),
            ("API data root", "configmap", 'APP_STORAGE_LOCAL_ROOT: "/data/platform"', 'APP_STORAGE_LOCAL_ROOT: "/other"'),
            ("sandbox tmp missing Secret", sandbox, tmp + "256Mi", "          secret:\n            secretName: missing"),
            ("sandbox additional source", sandbox, "          volumeMounts:\n",
             "          envFrom:\n            - secretRef:\n                name: missing\n          volumeMounts:\n"),
            ("proxy cache missing PVC", proxy, tmp + "200Mi", missing),
            ("proxy log path", proxy, "/var/log/squid", "/var/log/other"),
            ("proxy run mixed sources", proxy, tmp + "10Mi", tmp + "10Mi\n" + missing),
            ("proxy writable config", proxy, "readOnly: true", "readOnly: false"),
            ("proxy absent config key", proxy, "name: egress-proxy-config",
             "name: egress-proxy-config\n            items:\n              - key: missing\n                path: squid.conf"),
            ("worker required binding absent", worker, row, ""),
            ("worker key literal", worker, row, '            - name: APP_REMOTE_WORKER_API_KEY\n              value: "fixture"\n'),
            ("API key literal", api, env, env + '            - name: APP_REMOTE_WORKER_API_KEY\n              value: "fixture"\n'),
            ("API key alias", api, env, env + '            - name: APP_REMOTEWORKER_APIKEY\n              value: "fixture"\n'),
            ("API key and literal", api, env, env + row + '              value: "fixture"\n'),
        ]
        for label, old, new in (("missing Secret", "name: app-secrets", "name: missing"),
                                ("different key", "key: APP_REMOTE_WORKER_API_KEY", "key: APP_JWT_SECRET"),
                                ("optional key", "optional: false", "optional: true"),
                                ("indirect config", "secretKeyRef:", "configMapKeyRef:")):
            changed = row.replace(old, new)
            cases.extend([("API " + label, api, env, env + changed),
                          ("worker " + label, worker, row, changed)])
        environments = ("staging", "production")
        for name in environments:
            self.invoke("dependency seed", (UPDATE, name), IMAGE_TAG="git-111111111111")
            for folder in ("gitops", "build/k8s"):
                (self.repo / folder / name / "owner.bin").write_bytes(b"\xff\x00")
        roots = [self.repo / parent / name for parent in ("gitops", "build/k8s") for name in environments]
        for environment in environments:
            identities = [path.stat().st_ino for path in roots]
            for label, stem, old, new in cases:
                with self.subTest(environment=environment, case=label):
                    path = base / (stem + ".yaml")
                    original = path.read_text()
                    self.assertIn(old, original)
                    self.assertNotEqual(old, new)
                    try:
                        path.write_text(original.replace(old, new, 1))
                        self.refuse(environment + " " + label, environment)
                        self.assertEqual([p.stat().st_ino for p in roots], identities)
                    finally:
                        path.write_text(original)
            # Same required Secret on both sides and independent scratch sizing
            # are valid. The ordinary API inherits this key from envFrom.
            path = base / (api + ".yaml")
            original = path.read_text()
            path.write_text(original.replace(env, env + row).replace(tmp + "500Mi", tmp + "512Mi"))
            self.invoke("same Secret and valid scratch", (UPDATE, environment))
            for parent in ("build/k8s", "gitops"):
                folder = self.repo / parent / environment
                docs = documents(folder)
                for role in ("api", "render-worker"):
                    pod = docs["Deployment", role]["spec"]["template"]["spec"]
                    explicit, = [e for e in pod["containers"][0]["env"] if e["name"] == "APP_REMOTE_WORKER_API_KEY"]
                    self.assertEqual(explicit["valueFrom"]["secretKeyRef"],
                                     {"name": "app-secrets", "key": "APP_REMOTE_WORKER_API_KEY", "optional": False})
                    self.assertIn("APP_REMOTE_WORKER_API_KEY", docs["Secret", "app-secrets"]["stringData"])
                    scratch, = [v for v in pod["volumes"] if v["name"] == "tmp"]
                    self.assertEqual(scratch["emptyDir"]["sizeLimit"], "512Mi" if role == "api" else "2Gi")
                self.assertEqual((folder / "owner.bin").read_bytes(), b"\xff\x00")
            path.write_text(original)
            self.invoke("retry inherited Secret", (UPDATE, environment))

    def test_effective_launch_overrides(self):
        base = self.repo / "k8s/base"
        dep = base / "deployment-render-worker.yaml"
        service = base / "service-render-worker.yaml"
        config = base / "configmap.yaml"
        secret = base / "secret.yaml"
        template = dep.read_text()
        anchor = "          env:\n"

        def with_env(name, value):
            row = f"            - name: {name}\n              value: {json.dumps(value)}\n"
            return template.replace(anchor, anchor + row)

        options = ("JAVA_OPTS", "JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")
        bad = {key: with_env(key, "-Dserver.port=8099") for key in options}
        bad.update({
            "conflicting_java_opts": with_env("JAVA_OPTS", "-Dserver.port=8099"),
            "different profile": with_env("SPRING_PROFILES_ACTIVE", "dev"),
            "alternate profile": with_env("SPRING_PROFILES_INCLUDE", "staging"),
            "external config": with_env("SPRING_CONFIG_LOCATION", "/tmp/other"),
            "JSON override": with_env("SPRING_APPLICATION_JSON", '{"server":{"port":8099}}'),
            "relaxed key": with_env("server.port", "8099"),
            "late conflict": with_env("JAVA_OPTS", "-Dserver.port=8090 -Dserver.port=8099"),
            "early conflict": with_env("JAVA_OPTS", "-Dserver.port=8099 -Dserver.port=8090"),
            "arg file": with_env("JAVA_OPTS", "@options"),
            "substitution": with_env("JAVA_OPTS", "$(touch should-not-exist)"),
            "JVM profile": with_env("JAVA_OPTS", "-Dspring.profiles.active=dev"),
            "indirect port": template.replace('value: "8090"', "valueFrom:\n                fieldRef:\n"
                                              "                  fieldPath: metadata.name"),
            "command": template.replace(anchor, '          command: ["java", "-Dserver.port=8099"]\n' + anchor),
            "arguments": template.replace(anchor, '          args: ["--server.port=8099"]\n' + anchor),
        })
        for environment in ("staging", "production"):
            self.invoke("worker 80 to 8090", (UPDATE, environment), IMAGE_TAG="git-111111111111")
            for case, content in bad.items():
                with self.subTest(environment=environment, case=case):
                    self.assertNotEqual(template, content)
                    dep.write_text(content)
                    self.refuse(case, environment)
            self.assertFalse((self.repo / "should-not-exist").exists())
            dep.write_text(template)
            for source, before, after in (
                (service, "targetPort: 8090", "targetPort: 8081"),
                (config, "\ndata:\n", '\ndata:\n  JAVA_OPTS: "-Dserver.port=8099"\n'),
                (secret, "\nstringData:\n", '\nstringData:\n  JDK_JAVA_OPTIONS: "-Dserver.port=8099"\n'),
            ):
                data = source.read_text()
                self.assertIn(before, data)
                source.write_text(data.replace(before, after))
                self.refuse("wrong_service_port" if source == service else "envFrom " + source.name, environment)
                source.write_text(data)
            for option in options:
                dep.write_text(with_env(option, "-Xmx1g -Dserver.port=8090 -Dspring.profiles.active=prod"))
                self.invoke("same port " + option, (UPDATE, environment))
            # The API inherits its own JVM setting. Explicit worker env
            # replaces the whole option string inherited via envFrom.
            data = config.read_text()
            config.write_text(data + '  JAVA_OPTS: "-Dserver.port=8080"\n')
            dep.write_text(template)
            self.refuse("inherited application port", environment)
            dep.write_text(with_env("JAVA_OPTS", "-Dserver.port=8090"))
            self.invoke("explicit worker overrides shared JVM setting", (UPDATE, environment))
            config.write_text(data)
            dep.write_text(template)

    def test_heap_and_pod_admission(self):
        base = self.repo / "k8s/base"
        worker = base / "deployment-render-worker.yaml"
        api = base / "deployment-api.yaml"
        config = base / "configmap.yaml"
        source = worker.read_text()

        def options(text, **settings):
            rows = "".join(f"            - name: {name}\n              value: {json.dumps(value)}\n"
                           for name, value in settings.items())
            return text.replace("          env:\n", "          env:\n" + rows)

        def pod_field(text, field):
            return text.replace("      containers:\n", f"      {field}\n      containers:\n")

        bad = []
        for flags in ("-Xms2g -Xmx1g", "-Xmx1G -Xms1049600k", "-Xmx1g -Xmx1g", "-Xms512m",
                      "-Xms1m -Xmx512m", "-Xmx2m", "-Xmx1k", "-Xmx0m", "-Xmx1Gi", "-Xmx4g",
                      "-Xmx5120M", "-Xmx9999999999999999999g", "-Xms32m -Xms64m -Xmx1g"):
            bad.append(("worker " + flags, worker, options(source, JAVA_OPTS=flags)))
        bad.extend([
            ("split heap conflict", worker, options(source, JAVA_TOOL_OPTIONS="-Xmx512M", JAVA_OPTS="-Xms1G")),
            ("split duplicate maximum", worker, options(source, JDK_JAVA_OPTIONS="-Xmx1g", _JAVA_OPTIONS="-Xmx512M")),
            ("API heap conflict", api, options(api.read_text(), JAVA_OPTS="-Xms512m -Xmx256m")),
            ("inherited heap conflict", config, config.read_text() + '  JAVA_OPTS: "-Xms512m -Xmx256m"\n'),
            ("request exceeds limit", worker, source.replace('memory: "4Gi"', 'memory: "768Mi"')),
            ("tiny JVM limit", worker, source.replace('memory: "1Gi"', 'memory: "2Mi"')
             .replace('memory: "4Gi"', 'memory: "4Mi"')),
            ("CPU request exceeds limit", worker, source.replace('cpu: "2000m"', 'cpu: "200m"')),
            ("missing memory limit", worker, source.replace('              memory: "4Gi"\n', "")),
            ("unknown resource", worker, source.replace('cpu: "2000m"', 'cpu: "2000m"\n              vendor.invalid/gpu: 1')),
            ("unverified local profile", worker, source.replace("type: RuntimeDefault", "type: Localhost")),
            ("extra startup command", worker, source.replace("          ports:\n",
             '          lifecycle:\n            postStart:\n              exec:\n                command: ["missing"]\n          ports:\n')),
            ("external probe", api, api.read_text().replace("path: /readyz", "path: /readyz\n              host: missing.invalid")),
            ("host port", worker, source.replace("containerPort: 8090", "containerPort: 8090\n              hostPort: 8090")),
        ])
        for role in ("api", "render-worker", "sandbox-worker", "egress-proxy"):
            path = base / f"deployment-{role}.yaml"
            bad.append((role + " missing ServiceAccount", path, pod_field(path.read_text(), "serviceAccountName: missing")))
        for field in ("serviceAccount: missing", "runtimeClassName: missing", "priorityClassName: missing",
                      "schedulerName: missing", "nodeName: missing", "imagePullSecrets:\n        - name: missing",
                      "resourceClaims:\n        - name: missing\n          resourceClaimName: missing"):
            bad.append((field.split(":")[0], worker, pod_field(source, field)))

        environments = ("staging", "production")
        for name in environments:
            self.invoke("seed heap and account controls", (UPDATE, name), IMAGE_TAG="git-111111111111")
            for parent in ("build/k8s", "gitops"):
                (self.repo / parent / name / "owner.bin").write_bytes(b"\xff\x00")
        roots = [self.repo / folder / name for folder in ("build/k8s", "gitops") for name in environments]
        for environment in environments:
            identities = [p.stat().st_ino for p in roots]
            for label, path, changed in bad:
                with self.subTest(environment=environment, case=label):
                    original = path.read_text()
                    self.assertNotEqual(original, changed)
                    try:
                        path.write_text(changed)
                        self.refuse(environment + " " + label, environment)
                        self.assertEqual([p.stat().st_ino for p in roots], identities)
                    finally:
                        path.write_text(original)
            for settings in ({"JAVA_OPTS": "-Xms256m -Xmx1G"},
                             {"JAVA_TOOL_OPTIONS": "-Xmx1g", "JDK_JAVA_OPTIONS": "-Xms1048576K"}):
                worker.write_text(options(source, **settings))
                self.invoke("valid heap units", (UPDATE, environment))
                for parent in ("build/k8s", "gitops"):
                    folder = self.repo / parent / environment
                    doc = yaml.safe_load((folder / worker.name).read_bytes())
                    pod = doc["spec"]["template"]["spec"]
                    self.assertFalse(pod.keys() & {"serviceAccount", "serviceAccountName"})
                    rows = pod["containers"][0]["env"]
                    self.assertEqual({r["name"]: r["value"] for r in rows if r["name"] in settings}, settings)
                    self.assertEqual((folder / "owner.bin").read_bytes(), b"\xff\x00")
            # A different variable inherited via envFrom remains effective.
            inherited = config.read_text()
            config.write_text(inherited + '  JAVA_OPTS: "-Xmx512m"\n')
            self.refuse("inherited duplicate maximum", environment)
            worker.write_text(options(source, JAVA_OPTS="-Xmx1g"))
            self.invoke("explicit heap replaces inherited value", (UPDATE, environment))
            config.write_text(inherited)
            worker.write_text(source)
            original = api.read_text()
            api.write_text(options(original, JAVA_OPTS="-Xmx1g"))
            if environment == "staging":
                self.refuse("API heap consumes staging limit", environment)
            else:
                self.invoke("same heap below production limit", (UPDATE, environment))
            api.write_text(original)
            self.invoke("retry implicit account and heap", (UPDATE, environment))

    def test_label_maps_and_selector_identity(self):
        base = self.repo / "k8s/base"
        worker = ("service-render-worker", "deployment-render-worker",
                  "networkpolicy-render-worker-egress", "networkpolicy-egress-proxy")
        sandbox = ("service-sandbox-worker", "deployment-sandbox-worker",
                   "networkpolicy-sandbox-worker", "networkpolicy-api-egress")
        originals = {stem: (base / (stem + ".yaml")).read_text()
                     for stem in (*worker, *sandbox, "configmap-egress-proxy", "deployment-egress-proxy")}
        component = "component: render-worker"
        self.assertEqual([originals[stem].count(component) for stem in worker], [1, 3, 2, 1])

        def synchronized(pair, replace=False):
            # Keep selectors and all seven references consistent, even for invalid syntax.
            result = {}
            for stem in worker:
                lines = []
                for line in originals[stem].splitlines(keepends=True):
                    if line.strip() != component or not replace:
                        lines.append(line)
                    if line.strip() == component:
                        lines.append(line.replace(component, pair))
                result[stem] = "".join(lines)
            return result

        def put(changes):
            for stem, data in changes.items():
                (base / (stem + ".yaml")).write_text(data)

        prefix = ".".join(["a" * 63] * 3 + ["b" * 61])
        longest = "R.1_" + "w" * 59
        self.assertEqual((len(prefix), len(longest)), (253, 63))
        bad = [("component " + value, synchronized("component: " + value, replace=True))
               for value in ("render/worker", "w" * 64, "wrong-caller")]
        # Keep the required component in place so its identity check cannot mask
        # label validation. Include valid YAML values with unsafe implicit types.
        for pair in (
            "lane: render/worker", "lane: " + "w" * 64, "lane: _bad", "lane: end.", 'lane: "a b"',
            "lane: yes", "lane: 0x12", "lane: 1.5", "lane: true", "lane: 1", "on: worker",
            "Bad.domain/name: ok", "bad..domain/name: ok", "/name: ok", "example.org/: ok",
            "a/b/c: ok", "a" * 64 + ".org/name: ok", prefix + "b/name: ok", "a" * 64 + ": ok",
            "good.org/_name: ok", "tail-: ok", "pod-template-hash: manual",
        ):
            bad.append(("extra " + pair, synchronized(pair)))
        for stem, old, new in (
            ("configmap-egress-proxy", "component: network-egress", "broken/key/name: extra"),
            ("deployment-egress-proxy", "\n        component: network-egress", "\n        component: bad/value"),
            (worker[0], "    component: render-worker", "    component: worker/selector"),
            (worker[1], "\n      component: render-worker", "\n      component: deployment/selector"),
            (worker[2], "kubernetes.io/metadata.name: kube-system", "kubernetes..io/name: kube-system"),
            (worker[3], "component: render-worker", "component: proxy/peer"),
        ):
            self.assertEqual(originals[stem].count(old), 1)
            bad.append((stem, {stem: originals[stem].replace(old, new)}))
        bad.append(("external database peer selects sandbox",
                    {stem: originals[stem].replace("app: sandbox-worker", "app: postgresql") for stem in sandbox}))

        environments = ("staging", "production")
        roots = [self.repo / parent / name for parent in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            self.invoke(name + " label seed", (UPDATE, name))
        for root in roots:
            (root / "owner.bin").write_bytes(b"\xff\x00")
        baseline = self.protected()
        identities = [root.stat().st_ino for root in roots]
        for label, changes in bad:
            with self.subTest(change=label):
                try:
                    put(changes)
                    for name in environments:
                        for entry in (RENDER, UPDATE):
                            case = f"{name} label {label} {entry}"
                            self.invoke(case, (entry, name), expected=1, IMAGE_TAG="git-222222222222")
                            self.assertEqual(self.protected(), baseline, case)
                            self.assertEqual([root.stat().st_ino for root in roots], identities, case)
                finally:
                    put({stem: originals[stem] for stem in changes})

        for key, raw, expected in ((prefix + "/" + longest, longest, longest), ("lane", '""', ""),
                                   ("team.io/Build_ID", '"123"', "123"), ("tier", '"yes"', "yes")):
            put(synchronized(key + ": " + raw))
            for name in environments:
                self.invoke(name + " qualified label " + key, (UPDATE, name))
                settings = yaml.safe_load((self.repo / "k8s/overlays" / name / "environment.yaml").read_bytes())
                for parent in ("build/k8s", "gitops"):
                    folder = self.repo / parent / name
                    docs = documents(folder)
                    self.assertEqual(findings(docs, settings["namespace"], settings), set())
                    deployment = docs["Deployment", "render-worker"]
                    selector = docs["Service", "render-worker"]["spec"]["selector"]
                    self.assertEqual(selector[key], expected)
                    self.assertEqual(deployment["metadata"]["labels"][key], expected)
                    self.assertEqual(deployment["spec"]["selector"]["matchLabels"], selector)
                    self.assertEqual(deployment["spec"]["template"]["metadata"]["labels"][key], expected)
                    worker_policy = docs["NetworkPolicy", "render-worker-egress-policy"]
                    self.assertEqual(worker_policy["spec"]["podSelector"]["matchLabels"], selector)
                    proxy = docs["NetworkPolicy", "egress-proxy-network-policy"]
                    self.assertIn({"podSelector": {"matchLabels": selector}}, proxy["spec"]["ingress"][0]["from"])
                    self.assertEqual((folder / "owner.bin").read_bytes(), b"\xff\x00")
        put({stem: originals[stem] for stem in worker})
        for name in environments:
            self.invoke(name + " label retry", (UPDATE, name))
        self.assertEqual(self.protected(), baseline)

    def test_probe_defaults_and_policy_dependencies(self):
        base = self.repo / "k8s/base"
        sandbox = base / "deployment-sandbox-worker.yaml"
        source = sandbox.read_text()
        anchor = "            initialDelaySeconds:"
        self.assertEqual(source.count(anchor), 2)
        self.assertNotIn("timeoutSeconds:", source)

        def with_timeout(value):
            return source.replace(anchor, f"            timeoutSeconds: {value}\n" + anchor)

        def check_published(name, timeout):
            for parent in ("build/k8s", "gitops"):
                folder = self.repo / parent / name
                docs = documents(folder)
                pod = docs["Deployment", "sandbox-worker"]["spec"]["template"]["spec"]
                for key in ("livenessProbe", "readinessProbe"):
                    probe = pod["containers"][0][key]
                    self.assertEqual("timeoutSeconds" in probe, timeout is not None)
                    self.assertEqual(probe.get("timeoutSeconds", 1), timeout if timeout is not None else 1)
                settings = yaml.safe_load((self.repo / "k8s/overlays" / name / "environment.yaml").read_bytes())
                self.assertEqual(findings(docs, settings["namespace"], settings), set())
                self.assertEqual((folder / "owner.bin").read_bytes(), b"\xff\x00")

        worker = "networkpolicy-render-worker-egress"
        api = "networkpolicy-api-egress"
        proxy = "networkpolicy-egress-proxy"
        isolated = "networkpolicy-sandbox-worker"
        cases = [
            ("worker policy selects no pods", worker, "      component: render-worker\n  policyTypes:",
             "      component: missing\n  policyTypes:"),
            ("worker policy selects API", worker, "      component: render-worker\n  policyTypes:",
             "      component: api\n  policyTypes:"),
            ("broad API policy", api, "      component: api\n  policyTypes:", "  policyTypes:"),
            ("proxy selects sandbox", proxy, "      app: egress-proxy\n  policyTypes:",
             "      app: sandbox-worker\n  policyTypes:"),
            ("sandbox selects proxy", isolated, "      app: sandbox-worker\n  policyTypes:",
             "      app: egress-proxy\n  policyTypes:"),
            ("worker callback peer", worker, "              component: api", "              component: missing"),
            ("worker callback service port", worker, "port: 8080", "port: 80"),
            ("worker proxy peer", worker, "              app: egress-proxy", "              app: missing"),
            ("wrong DNS namespace", worker, "metadata.name: kube-system", "metadata.name: other"),
            ("wrong database namespace", api,
             "metadata.name: media-platform\n          podSelector:\n            matchLabels:\n              app: postgresql",
             "metadata.name: other\n          podSelector:\n            matchLabels:\n              app: postgresql"),
            ("API sandbox peer", api, "              app: sandbox-worker", "              app: missing"),
            ("proxy caller", proxy, "              component: render-worker", "              component: api"),
            ("sandbox caller", isolated, "              app: media-platform", "              app: other"),
            ("missing egress direction", worker, "- Egress", "- Ingress"),
        ]
        bad = [(f"bad timeout {value}", sandbox, with_timeout(value)) for value in
               ("0", "-1", "true", '"1"', "2147483648", "null")]
        bad.append(("zero period", sandbox, source.replace("periodSeconds: 10", "periodSeconds: 0")))
        for label, stem, old, new in cases:
            path = base / (stem + ".yaml")
            text = path.read_text()
            self.assertEqual(text.count(old), 1, label)
            bad.append((label, path, text.replace(old, new)))

        environments = ("staging", "production")
        for name in environments:
            self.invoke(name + " default timeout", (UPDATE, name))
            for parent in ("build/k8s", "gitops"):
                (self.repo / parent / name / "owner.bin").write_bytes(b"\xff\x00")
            check_published(name, None)
        roots = [self.repo / folder / name for folder in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            identities = [p.stat().st_ino for p in roots]
            for label, path, changed in bad:
                with self.subTest(environment=name, case=label):
                    original = path.read_text()
                    self.assertNotEqual(original, changed)
                    try:
                        path.write_text(changed)
                        self.refuse(name + " " + label, name, IMAGE_TAG="git-222222222222")
                        self.assertEqual([p.stat().st_ino for p in roots], identities)
                    finally:
                        path.write_text(original)
            for value in (1, 4):
                sandbox.write_text(with_timeout(value))
                self.invoke(name + " explicit timeout " + str(value), (UPDATE, name))
                check_published(name, value)
            sandbox.write_text(source)
            self.invoke(name + " default timeout retry", (UPDATE, name))
            check_published(name, None)

    def test_autoscaler_and_proxy_content(self):
        base = self.repo / "k8s/base"
        hpa = base / "hpa.yaml"
        proxy = base / "configmap-egress-proxy.yaml"
        config = base / "configmap.yaml"
        hpa_text = hpa.read_text()
        documents_in = hpa_text.split("\n---\n")
        self.assertEqual(len(documents_in), 2)
        bad = []
        for index, role in enumerate(("api", "render-worker")):
            original = documents_in[index]
            high = "maxReplicas: " + ("5" if index == 0 else "10")
            cpu = "averageUtilization: " + ("70" if index == 0 else "80")
            for label, broken in (
                ("ends at target", original.split("  minReplicas:")[0]),
                ("no upper bound", original.split("  maxReplicas:")[0]),
                ("no metric", original.split("  metrics:")[0]),
                ("partial metric", original.split("          averageUtilization:")[0]),
                ("zero minimum", original.replace("minReplicas: 1", "minReplicas: 0")),
                ("inverted capacity", original.replace("minReplicas: 1", "minReplicas: 11")),
                ("boolean maximum", original.replace(high, "maxReplicas: true")),
                ("quoted maximum", original.replace(high, 'maxReplicas: "4"')),
                ("zero maximum", original.replace(high, "maxReplicas: 0")),
                ("overflow maximum", original.replace(high, "maxReplicas: 2147483648")),
                ("duplicate maximum", original.replace(high, high + "\n  " + high)),
                ("unknown resource", original.replace("name: cpu", "name: missing")),
                ("unsupported metric", original.replace("type: Utilization", "type: Value")),
                ("zero utilization", original.replace(cpu, "averageUtilization: 0")),
                ("quoted utilization", original.replace(cpu, 'averageUtilization: "80"')),
            ):
                changed = documents_in.copy()
                changed[index] = broken.rstrip("\n")
                self.assertNotEqual(original.rstrip("\n"), changed[index])
                bad.append((role + " HPA " + label, hpa, "\n---\n".join(changed) + "\n"))

        text = proxy.read_text()
        before, contents = text.split("  allowed-domains.txt: |\n")
        domains, squid = contents.split("  squid.conf: |\n")
        for label, replacement in (
            ("empty domains", ""), ("comment-only domains", "    # .inactive.invalid\n"),
            ("duplicate suffix", domains + "    .stripe.com\n"),
            ("overlapping suffixes", domains + "    .example.com\n"),
            ("malformed suffix", "    .invalid..domain\n"), ("wildcard suffix", "    *\n"),
            ("bare suffix", "    .\n"), ("numeric suffix", "    .127.0.0.1\n"),
        ):
            bad.append((label, proxy, before + "  allowed-domains.txt: |\n" + replacement + "  squid.conf: |\n" + squid))
        for label, old, new in (
            ("Squid 3129", "http_port 3128", "http_port 3129"),
            ("inactive listener", "http_port 3128", "# http_port 3128"),
            ("duplicate listener", "http_port 3128", "http_port 3128\n    http_port 3128"),
            ("conflicting listener", "http_port 3128", "http_port 3128\n    http_port 3129"),
            ("duplicate key", "  squid.conf: |", "  squid.conf: |\n    http_port 3128\n  squid.conf: |"),
            ("inactive ACL", "acl metadata_ip dst", "# acl metadata_ip dst"),
            ("wrong block range", "169.254.0.0/16", "169.254.0.0/24"),
            ("wrong domains mount", 'dstdomain "/etc/squid/allowed-domains.txt"', 'dstdomain "/tmp/other"'),
            ("ignored method", "deny CONNECT !SSL_ports", "deny !SSL_ports"),
            ("premature allow", "http_access deny metadata_ip", "http_access allow allowed_domains"),
            ("late metadata deny", "http_access allow allowed_domains", "http_access allow allowed_domains\n    http_access deny metadata_ip"),
            ("open proxy", "http_access deny all", "http_access allow all"),
            ("inactive final deny", "http_access deny all", "# http_access deny all"),
            ("extra ACL", "acl CONNECT method CONNECT", "acl CONNECT method CONNECT\n    acl incoming src all"),
            ("unverified include", "via off", "via off\n    include /tmp/unverified"),
            ("option substitution", "connect_timeout 30 seconds", "connect_timeout $(touch should-not-exist)"),
            ("duplicate timeout", "read_timeout 60 seconds", "read_timeout 60 seconds\n    read_timeout 10 seconds"),
            ("oversized cache", "cache_mem 32 MB", "cache_mem 512 MB"),
            ("wrong cache path", "cache_dir ufs /var/spool/squid", "cache_dir ufs /tmp"),
        ):
            self.assertEqual(text.count(old), 1, label)
            bad.append((label, proxy, text.replace(old, new)))
        for marker in ("    # ── Logging", "    http_access deny all", "    pid_filename /tmp/squid.pid"):
            self.assertIn(marker, text)
            bad.append(("Squid truncated before " + marker.strip(), proxy, text.split(marker)[0]))
        for label, stem, old, new in (
            ("API proxy port", "deployment-api", "http://egress-proxy:3128", "http://egress-proxy:3129"),
            ("worker proxy host", "deployment-render-worker", "http://egress-proxy:3128", "http://other:3128"),
            ("unsafe bypass", "deployment-api", "localhost,127.0.0.1", "*,127.0.0.1"),
            ("missing smoke setting", "configmap", "EGRESS_PROXY_JVM_ENABLED:", "MISSING:"),
            ("missing Secret entry", "secret", "SPRING_DATASOURCE_PASSWORD:", "MISSING:"),
            ("missing replica count", "deployment-render-worker", "  replicas: 1\n", ""),
            ("unknown ingress controller", "ingress", "ingressClassName: nginx", "ingressClassName: missing"),
            ("unsupported snippet", "ingress", "add_header X-Frame-Options", "include X-Frame-Options"),
        ):
            path = base / (stem + ".yaml")
            data = path.read_text()
            self.assertIn(old, data)
            bad.append((label, path, data.replace(old, new, 1)))
        initial_config = config.read_text()
        smoke = initial_config.replace('EGRESS_PROXY_SMOKE_ENABLED: "false"', 'EGRESS_PROXY_SMOKE_ENABLED: "true"')
        bad.append(("missing smoke URL", config, smoke))
        bad.append(("outside allowed domains", config, smoke.replace('SMOKE_URL: ""', 'SMOKE_URL: "https://outside.invalid/check"')))

        environments = ("staging", "production")
        for name in environments:
            self.invoke("complete HPA and Squid seed", (UPDATE, name), IMAGE_TAG="git-111111111111")
            for parent in ("build/k8s", "gitops"):
                (self.repo / parent / name / "owner.bin").write_bytes(b"\xff\x00")
        roots = [self.repo / parent / name for parent in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            identities = [p.stat().st_ino for p in roots]
            for label, path, changed in bad:
                with self.subTest(environment=name, case=label):
                    original = path.read_text()
                    self.assertNotEqual(changed, original)
                    try:
                        path.write_text(changed)
                        self.refuse(name + " " + label, name)
                        self.assertEqual([p.stat().st_ino for p in roots], identities)
                        self.assertFalse((self.repo / "should-not-exist").exists())
                    finally:
                        path.write_text(original)

            # Valid tuning changes bounds, CPU targets, domains and timeout.
            hpa.write_text(hpa_text.replace("maxReplicas: 5", "maxReplicas: 7").replace("maxReplicas: 10", "maxReplicas: 12")
                           .replace("averageUtilization: 70", "averageUtilization: 65")
                           .replace("averageUtilization: 80", "averageUtilization: 75"))
            proxy.write_text(text.replace("example.com", "fixture.invalid").replace("read_timeout 60", "read_timeout 45"))
            config.write_text(smoke.replace('SMOKE_URL: ""', 'SMOKE_URL: "https://oidc.fixture.invalid/check"'))
            self.invoke("tuned HPA and proxy retry", (UPDATE, name))
            for parent in ("build/k8s", "gitops"):
                folder = self.repo / parent / name
                docs = documents(folder)
                for role, capacity, cpu in (("api", 7, 65), ("render-worker", 12, 75)):
                    spec = docs["HorizontalPodAutoscaler", role + "-hpa"]["spec"]
                    self.assertEqual(spec["maxReplicas"], capacity)
                    self.assertEqual(spec["metrics"][0]["resource"]["target"]["averageUtilization"], cpu)
                files = docs["ConfigMap", "egress-proxy-config"]["data"]
                self.assertIn(".oidc.fixture.invalid", files["allowed-domains.txt"].splitlines())
                self.assertIn("read_timeout 45 seconds", files["squid.conf"].splitlines())
                self.assertEqual([line for line in files["squid.conf"].splitlines() if line.startswith("http_port ")],
                                 ["http_port 3128"])
                self.assertEqual((folder / "owner.bin").read_bytes(), b"\xff\x00")
            self.invoke("synthetic strict egress", (EGRESS, "gitops/" + name, "--strict"))
            hpa.write_text(hpa_text)
            proxy.write_text(text)
            config.write_text(initial_config)
            self.invoke("restore default HPA and proxy", (UPDATE, name))

    def test_boundaries(self):
        self.invoke("new control")
        complete = self.state()
        for case in ("before", "between", "after", "unsupported", "compete"):
            self.invoke("seed", IMAGE_TAG="git-000000000001")
            old = self.state()
            rc = {"compete": 0, "unsupported": 1}.get(case, -signal.SIGKILL)
            self.invoke(case, (sys.executable, "-I", "-B", "-c", INTERRUPT, case), expected=rc)
            expected = dict(old)
            if case in ("between", "after", "compete"):
                expected["artifact"] = complete["artifact"]
            if case in ("after", "compete"):
                expected["staging"] = complete["staging"]
            self.assertEqual(self.state(), expected)
            self.invoke(case + " retry")
            self.assertEqual(self.state(), complete)
            self.assertEqual(self.other_files(), self.unmanaged)

    def interrupt_sync(self, environment, role, fault, mode="update"):
        command = [sys.executable, "-I", "-B", "-c", RECOVERY_FAULT, environment, role, fault, mode]
        before = self.state()
        p = subprocess.run(command, cwd=self.repo, env=self.env, timeout=20, text=True, capture_output=True)
        want = 1 if fault == "eio" else -signal.SIGKILL
        print(json.dumps(dict(case=f"{environment} {role} {fault}", exit=p.returncode,
                              expected=want, before=before, after=self.state()), sort_keys=True))
        self.assertEqual(p.returncode, want)
        self.assertNotIn(mode + " complete", p.stdout)
        if fault == "eio":
            self.assertIn(role + " visible, durability unknown, recovery retained", p.stderr)

    def test_first_render_and_same_bytes_recovery(self):
        neighbour = raw_tree(self.repo / "gitops")
        for environment in ("staging", "production"):
            build = self.build.with_name(environment)
            previous = build.with_name(f".{environment}-refresh-next")
            pending = self.repo / f".gitops-refresh-{environment}.pending"
            self.interrupt_sync(environment, "build", "eio", mode="render")
            self.assertTrue(pending.is_file())
            self.assertFalse(previous.exists())
            fresh = raw_tree(build)
            self.assertEqual(len(fresh), 20)
            self.assertEqual(len(documents(build)), 20)
            self.invoke("retry initial build", (RENDER, environment))
            old_inode = build.stat().st_ino
            self.interrupt_sync(environment, "build", "eio", mode="render")
            self.assertEqual(raw_tree(previous), fresh)
            self.assertEqual(previous.stat().st_ino, old_inode)
            self.assertEqual(raw_tree(build), fresh)
            switched = build.stat().st_ino
            self.assertNotEqual(switched, old_inode)
            self.invoke("preserve same-byte exchange", (RENDER, environment))
            self.assertEqual(build.stat().st_ino, switched)
            self.assertFalse(previous.exists())
            self.assertFalse(pending.exists())
            self.assertEqual(neighbour, raw_tree(self.repo / "gitops"))

    def test_exchange_durability_and_restart(self):
        for environment, other in (("staging", "production"), ("production", "staging")):
            build = self.repo / "build/k8s" / environment
            gitops = self.repo / "gitops" / environment
            artifact = build.with_name(f".{environment}-refresh-next")
            staged = gitops.with_name(artifact.name)
            pending = self.repo / f".gitops-refresh-{environment}.pending"
            confirmed = pending.with_suffix(".confirmed")
            (gitops / "owner.bin").write_bytes(b"\xff\x00")
            neighbour = raw_tree(gitops.with_name(other)), raw_tree(build.with_name(other))
            self.invoke("clean reference", (UPDATE, environment))
            (build / "local.txt").write_text("not managed")
            new = raw_tree(build), raw_tree(gitops)
            for role in ("build", "gitops"):
                with self.subTest(environment=environment, role=role):
                    self.invoke("seed durable sets", (UPDATE, environment), IMAGE_TAG="git-111111111111")
                    old = raw_tree(build), raw_tree(gitops)
                    self.assertNotEqual(old, new)
                    self.interrupt_sync(environment, role, "eio")
                    self.assertTrue(pending.is_file())
                    self.assertFalse(confirmed.exists())
                    self.assertEqual((raw_tree(build), raw_tree(artifact)), (new[0], old[0]))
                    visible = (raw_tree(gitops), raw_tree(staged))
                    self.assertEqual(visible, (old[1], new[1]) if role == "build" else (new[1], old[1]))
                    print(json.dumps(dict(recovery=environment, fault=role, build_copy=digest(artifact),
                                          gitops_copy=digest(staged), journal=members(self.repo)[pending.name])))
                    self.refuse("conflicting retry inputs", environment, IMAGE_TAG="git-other")
                    self.invoke("conflicting render", (RENDER, environment), expected=1)
                    before = self.protected()
                    self.interrupt_sync(environment, role, "resume")
                    self.assertEqual(before, self.protected())
                    self.interrupt_sync(environment, "build", "cleanup")
                    self.assertTrue(confirmed.is_file())
                    self.assertFalse(pending.exists())
                    self.assertEqual((raw_tree(build), raw_tree(gitops)), new)
                    self.assertEqual(raw_tree(staged), old[1])
                    self.invoke("finish interrupted cleanup", (UPDATE, environment))
                    for path in (artifact, staged, pending, confirmed):
                        self.assertFalse(path.exists())
                    self.assertEqual((raw_tree(build), raw_tree(gitops)), new)
                    before = self.protected()
                    self.invoke("idempotent complete retry", (UPDATE, environment))
                    self.assertEqual(self.protected(), before)
                    self.assertEqual(neighbour, (raw_tree(gitops.with_name(other)), raw_tree(build.with_name(other))))

    def test_recovery_refuses_ambiguous_state(self):
        self.invoke("seed recovery", IMAGE_TAG="git-111111111111")
        self.interrupt_sync("staging", "gitops", "eio")
        pending = self.repo / ".gitops-refresh-staging.pending"
        record = pending.read_bytes()
        scratch = self.stage.with_name(".staging-refresh-next")
        for label, path in (("damaged record", pending), ("damaged recovery copy", scratch / "pvc.yaml"),
                            ("changed owner file", scratch / "owner.txt"), ("external writer", self.stage / "hpa.yaml"),
                            ("conflicting build writer", self.build / "owner.txt")):
            previous = path.read_bytes() if path.exists() else None
            path.write_bytes(b"changed")
            self.refuse(label, "staging")
            if previous is None:
                path.unlink()
            else:
                path.write_bytes(previous)
        saved = self.repo / "held"
        scratch.rename(saved)
        self.refuse("missing recovery copy", "staging")
        scratch.symlink_to(self.prod)
        self.refuse("linked recovery copy", "staging")
        scratch.unlink()
        shutil.copytree(saved, scratch)
        self.refuse("identical bytes from another writer", "staging")
        shutil.rmtree(scratch)
        saved.rename(scratch)
        pending.unlink()
        self.refuse("missing evidence", "staging")
        pending.write_bytes(record)
        pending.chmod(0o600)
        self.invoke("restored evidence retry")
        pending.write_bytes(record)
        pending.chmod(0o600)
        self.refuse("stale journal replay", "staging")
        pending.unlink()
        self.invoke("clean repeat after reconciliation")

    def test_bad_inputs(self):
        base = self.repo / "k8s/base"
        for name, old, new in (
            ("kustomization", "namespace.yaml", "../base/namespace.yaml"),
            ("kustomization", "secret.yaml", "hpa.yaml"),
            ("hpa", "render-worker-hpa", "api-hpa"),
            ("service-render-worker", "8090", "8081"),
            ("service-render-worker", "component: render-worker", "component: api"),
            ("service-render-worker", "namespace: media-platform", "namespace: other"),
            ("deployment-render-worker", 'value: "8090"', 'value: "8081"'),
            ("deployment-render-worker", "/app/healthcheck.sh", "/healthz"),
            ("deployment-render-worker", "optional: false", "optional: true"),
            ("deployment-api", "runAsNonRoot: true", "runAsNonRoot: false"),
            ("deployment-egress-proxy", "ubuntu/squid", "unproven.invalid/egress-proxy"),
            ("ingress", "api.media-platform.example.com", "wrong.invalid"),
            ("configmap", 'ACTIVE: "prod"', 'ACTIVE: "preview"'),
            ("configmap", 'SERVER_PORT: "8080"', 'SERVER_PORT: "8080"\n  SERVER_PORT: "8181"'),
        ):
            path = base / (name + ".yaml")
            data = path.read_text()
            self.assertIn(old, data)
            path.write_text(data.replace(old, new, 1))
            self.invoke(name + " drift", expected=1)
            path.write_text(data)
        (base / "extra.yaml").touch()
        self.invoke("extra input", expected=1)
        (base / "extra.yaml").unlink()
        (base / "ingress.yaml").unlink()
        self.invoke("missing input", expected=1)
        self.assertFalse(self.build.exists())

    def test_effective_documents_and_parity(self):
        for environment, folder in (("staging", self.stage), ("production", self.prod)):
            application = self.repo / f"gitops/argocd/application-{environment}.yaml"
            namespace = yaml.safe_load(application.read_bytes())["spec"]["destination"]["namespace"]
            overlay = self.repo / f"k8s/overlays/{environment}/environment.yaml"
            settings = yaml.safe_load(overlay.read_bytes())
            retained = documents(folder)
            original = findings(retained, namespace, settings, generated=False)
            source = ROOT / "gitops" / environment
            self.assertEqual(documents(source), retained)
            print(json.dumps(dict(retained=environment, findings=sorted(original), sha256=digest(source))))
            self.invoke(environment + " update", (UPDATE, environment))
            docs = documents(folder)
            self.assertEqual(findings(docs, namespace, settings), set())
            artifact = self.repo / "build/k8s" / environment
            output = members(artifact)
            raw = raw_tree(artifact)
            self.assertEqual(len(raw), 20)
            self.assertEqual(raw, {name: data for name, data in raw_tree(folder).items() if name.endswith(".yaml")})
            self.assertEqual({k: v for k, v in members(folder).items() if k.endswith(".yaml")}, output)
            committed = members(source)
            changed = sorted(k for k, v in output.items() if v != committed.get(k))
            print(json.dumps(dict(generated=environment, members=output, documents=len(docs), changed=changed)))
            # Prior complete builds may be stale and must not be used as input.
            (artifact / "configmap.yaml").write_text("stale: true\n")
            self.invoke(environment + " repeat", (UPDATE, environment))
            self.assertEqual(raw_tree(artifact), raw)
            self.assertEqual(raw, {name: data for name, data in raw_tree(folder).items() if name.endswith(".yaml")})
            self.assertEqual(members(artifact), output)
            self.assertEqual({k: v for k, v in members(folder).items() if k.endswith(".yaml")}, output)
            artifact.rename(self.repo / ("clean-" + environment))
            self.invoke(environment + " clean render", (RENDER, environment))
            self.assertEqual(raw_tree(artifact), raw)
            self.assertEqual(members(artifact), output)
            # Exercise both numeric and named ports with independent invalid controls.
            wrong = copy.deepcopy(docs)
            wrong["Service", "render-worker"]["spec"]["ports"][0]["targetPort"] = 8081
            self.assertIn("service route", findings(wrong, namespace, settings))
            variant = copy.deepcopy(docs)
            worker = variant["Deployment", "render-worker"]["spec"]["template"]["spec"]["containers"][0]
            worker["ports"][0]["name"] = "worker"
            route = variant["Service", "render-worker"]
            route["spec"]["ports"][0]["targetPort"] = "worker"
            self.assertEqual(findings(variant, namespace, settings), set())
            route["metadata"]["namespace"] = "other"
            route["spec"]["ports"][0]["targetPort"] = "missing"
            worker["readinessProbe"] = {"httpGet": {"path": "/healthz", "port": 8090}}
            variant["Ingress", "api-ingress"]["spec"]["tls"][0]["hosts"] = ["wrong.invalid"]
            self.assertTrue({"worker probe", "namespace", "selector", "service route", "TLS"}
                            <= findings(variant, namespace, settings))
        self.assertEqual(self.other_files(), self.unmanaged)
        marker = self.repo / "k8s/overlays/staging/environment.yaml"
        marker.write_text(marker.read_text().replace("staging.api.example.com", "marker.invalid"))
        before = members(self.stage)
        production = digest(self.prod)
        for name in ("staging", "production"):
            self.invoke(name + " marker", (UPDATE, name))
        self.assertEqual([k for k, v in members(self.stage).items() if before[k] != v], ["ingress.yaml"])
        self.assertEqual(digest(self.prod), production)
        self.assertIn("marker.invalid", (self.stage / "ingress.yaml").read_text())

    def test_yaml_scalar_types(self):
        base = self.repo / "k8s/base"
        service = base / "service-render-worker.yaml"
        deployment = base / "deployment-render-worker.yaml"
        config = base / "configmap.yaml"
        original = {p: p.read_text() for p in (service, deployment, config)}

        def change(path, before, after):
            self.assertIn(before, original[path])
            return original[path].replace(before, after, 1)

        def target(value):
            return change(service, "targetPort: 8090", "targetPort: " + value)

        def container(value):
            return change(deployment, "containerPort: 8090", "containerPort: 8090\n              name: " + value)

        def username(value):
            return change(config, 'SPRING_DATASOURCE_USERNAME: "platform"', "SPRING_DATASOURCE_USERNAME: " + value)

        # The independent reader must actually see a different type.
        bad = []
        for token in ("off", "on", "yes", "no", "false", "true", "null"):
            quoted = json.dumps(token)
            self.assertNotIsInstance(yaml.safe_load(token), str)
            self.assertEqual(yaml.safe_load(quoted), token)
            bad.append(("bare target " + token, {service: target(token), deployment: container(quoted)}))
        bad.extend([
            ("bare container name", {service: target('"off"'), deployment: container("off")}),
            ("bare service port name", {service: change(service, "port: 80", "port: 80\n      name: off")}),
            ("quoted numeric target", {service: target('"8090"')}),
            ("numeric port as string", {service: change(service, "port: 80", 'port: "80"')}),
        ])
        for token in ("YES", "Off", ".inf", ".NaN", "0x12", "0b101", "012", "1_024", "1:30",
                      "0.5", "1e-2", "2026-12-31", "2026-12-31T00:00:00Z"):
            bad.append(("implicit string field " + token, {config: username(token)}))
        for key in ("No", "1_024", "2026-12-31"):
            bad.append(("implicit key " + key, {deployment: change(deployment, "    component: render-worker",
                                                                  "    " + key + ": render-worker")}))
        for before, after in (
            ("replicas: 1", "replicas: true"), ("optional: false", "optional: 0"),
            ("runAsNonRoot: true", "runAsNonRoot: 1"), ("timeoutSeconds: 3", "timeoutSeconds: true"),
            ("allowPrivilegeEscalation: false", "allowPrivilegeEscalation: 0"),
            ("containerPort: 8090", 'containerPort: "8090"'),
        ):
            bad.append((after, {deployment: change(deployment, before, after)}))

        environments = ("staging", "production")
        roots = [self.repo / parent / name for parent in ("build/k8s", "gitops") for name in environments]
        for name in environments:
            self.invoke(name + " scalar seed", (UPDATE, name))
        for root in roots:
            (root / "owner.bin").write_bytes(b"\xff\x00")
        baseline = self.protected()
        identities = [root.stat().st_ino for root in roots]
        for label, changes in bad:
            with self.subTest(change=label):
                try:
                    for path, data in changes.items():
                        path.write_text(data)
                    for name in environments:
                        for entry in (RENDER, UPDATE):
                            case = f"{name} scalar {label} {entry}"
                            self.invoke(case, (entry, name), expected=1, IMAGE_TAG="git-222222222222")
                            self.assertEqual(self.protected(), baseline, case)
                            self.assertEqual([root.stat().st_ino for root in roots], identities, case)
                finally:
                    for path in changes:
                        path.write_text(original[path])

        # Quoted names and ambiguous-looking strings retain their exact values.
        # Decimal CPU and integral byte quantities still use the quantity contract.
        for raw, value in (('"off"', "off"), ('"true"', "1:30"), ('"null"', "2026-12-31"), ("off-http", "0.5")):
            expected = yaml.safe_load(raw)
            self.assertIsInstance(expected, str)
            service.write_text(target(raw).replace("port: 80", "port: 80\n      name: " + raw))
            deployment.write_text(container(raw).replace('cpu: "500m"', "cpu: 0.5")
                                  .replace("sizeLimit: 2Gi", "sizeLimit: 2147483648.0"))
            config.write_text(username(json.dumps(value)))
            for name in environments:
                for entry in (RENDER, UPDATE):
                    self.invoke(f"{name} string {raw} {entry}", (entry, name))
            for root in roots:
                docs = documents(root)
                port, = docs["Service", "render-worker"]["spec"]["ports"]
                pod = docs["Deployment", "render-worker"]["spec"]["template"]["spec"]
                worker, = pod["containers"]
                route, = worker["ports"]
                self.assertEqual((port["name"], port["targetPort"], route["name"]), (expected,) * 3)
                self.assertEqual((port["port"], route["containerPort"]), (80, 8090))
                self.assertIs(pod["securityContext"]["runAsNonRoot"], True)
                self.assertEqual(worker["resources"]["requests"]["cpu"], 0.5)
                tmp, = [v for v in pod["volumes"] if v["name"] == "tmp"]
                self.assertEqual(tmp["emptyDir"]["sizeLimit"], 2147483648)
                self.assertEqual(docs["ConfigMap", "app-config"]["data"]["SPRING_DATASOURCE_USERNAME"], value)
                self.assertEqual((root / "owner.bin").read_bytes(), b"\xff\x00")
        for path, text in original.items():
            path.write_text(text)
        for name in environments:
            self.invoke(name + " numeric target retry", (UPDATE, name))
        self.assertEqual(self.protected(), baseline)

    def test_named_port_overlay_and_arbitrary_cwd(self):
        base = self.repo / "k8s/base"
        deploy = base / "deployment-render-worker.yaml"
        deploy.write_text(deploy.read_text().replace("containerPort: 8090", "containerPort: 8090\n              name: http"))
        service = base / "service-render-worker.yaml"
        service.write_text(service.read_text().replace("targetPort: 8090", "targetPort: http"))
        self.invoke("named route", ("bash", "-c", 'cd bin && ../scripts/update-gitops-manifests.sh staging'))
        service.write_text(service.read_text().replace("targetPort: http", "targetPort: other"))
        self.invoke("unknown named route", expected=1)
        service.write_text(service.read_text().replace("targetPort: other", "targetPort: http"))
        settings = self.repo / "k8s/overlays/staging/environment.yaml"
        original = settings.read_text()
        for data in ("", original * 2, original + "other: wrong\n", original.replace("host: ", "host: ../")):
            settings.write_text(data)
            self.invoke("unsafe overlay", expected=1)
        settings.unlink()
        settings.symlink_to(self.repo / "k8s/overlays/production/environment.yaml")
        self.invoke("linked overlay", expected=1)

    def test_staging_step_exit(self):
        ci = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_bytes())
        steps = ci["jobs"]["images"]["steps"]
        ready = next(i for i, step in enumerate(steps) if step["name"].startswith("Validate staging readiness"))
        checks = steps[ready:ready + 2]
        commands = [s["run"].strip() for s in checks]
        self.assertEqual(commands, ["./" + VALIDATE + " gitops/staging", "./" + EGRESS + " gitops/staging"])
        self.assertTrue(all(not s.get("continue-on-error") and "if" not in s for s in checks))
        self.assertTrue(steps[ready + 2]["uses"].startswith("actions/upload-artifact@"))
        # Run just those two verified local validator commands. The final
        # marker stands for the downstream step and never invokes a publisher.
        script = "\n".join((commands[0], "echo egress >> trace", commands[1], "echo downstream >> trace"))
        harness = ("bash", "-e", "-c", script)
        self.invoke("generated staging")
        output = self.invoke("warnings allowed", harness)
        self.assertIn("[WARN]", output)
        trace = self.repo / "trace"
        self.assertEqual(trace.read_text(), "egress\ndownstream\n")
        trace.unlink()
        api = self.stage / "deployment-api.yaml"
        old = api.read_text()
        api.write_text(old.replace("runAsNonRoot: true", "runAsNonRoot: false"))
        self.assertIn("[FAIL]", self.invoke("fatal stops downstream", harness, expected=1))
        self.assertFalse(trace.exists())
        api.write_text(old)
        self.invoke("strict egress rejects disabled smoke", (EGRESS, "gitops/staging", "--strict"), expected=1)
        self.invoke("production generated", (UPDATE, "production"))
        self.invoke("production readiness", (VALIDATE, "gitops/production"))
        self.invoke("production egress", (EGRESS, "gitops/production"))

    def test_readiness_and_strict_egress_controls(self):
        ci = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_bytes())
        manual = ci["jobs"]["promote-production"]
        self.assertEqual(manual["if"].strip(),
                         "github.event_name == 'workflow_dispatch' && github.event.inputs.environment == 'production'")
        strict, = [s for s in manual["steps"] if s.get("run", "").strip() == "./" + EGRESS + " gitops/production --strict"]
        self.assertFalse(strict.get("continue-on-error") or "if" in strict)
        for environment in ("staging", "production"):
            folder = "gitops/" + environment
            self.invoke("generated egress control", (UPDATE, environment))
            self.assertIn("[WARN]", self.invoke("ordinary egress", (EGRESS, folder)))
            strict_cmd = (EGRESS, folder, "--strict")
            output = self.invoke("strict disabled", strict_cmd, expected=1)
            self.assertIn("[FAIL] Smoke test disabled", output)
            self.assertIn("[FAIL] allowed-domains.txt contains example.com", output)
            # Static checks only, with synthetic configuration in the copy.
            for name in ("configmap-egress-proxy.yaml", "ingress.yaml", "secret.yaml"):
                path = self.repo / folder / name
                path.write_text(path.read_text().replace("example.com", "fixture.invalid")
                                .replace("REPLACE_ME", "TODO"))
            path = self.repo / folder / "configmap.yaml"
            enabled = path.read_text().replace('EGRESS_PROXY_SMOKE_ENABLED: "false"',
                                               'EGRESS_PROXY_SMOKE_ENABLED: "true"')
            path.write_text(enabled.replace('SMOKE_URL: ""', 'SMOKE_URL: "https://unknown.invalid/check"'))
            self.assertIn("NOT found", self.invoke("unlisted smoke host", strict_cmd, expected=1))
            path.write_text(enabled.replace('SMOKE_URL: ""', 'SMOKE_URL: "https://oidc.fixture.invalid/check"'))
            self.assertIn("Mode:     STRICT", self.invoke("strict synthetic positive", strict_cmd))
            ready = self.invoke("readiness clean", (VALIDATE, folder))
            self.assertIn("All critical checks passed", ready)
            self.assertNotIn("[WARN]", ready)
            api = self.repo / folder / "deployment-api.yaml"
            api.write_text(api.read_text().replace("runAsNonRoot: true", "runAsNonRoot: false"))
            self.assertIn("[FAIL]", self.invoke("readiness fatal", (VALIDATE, folder), expected=1))

    def test_worker_auth_and_image_contract(self):
        worker = ROOT / "remote-render-worker"
        dockerfile = (worker / "Dockerfile").read_text()
        self.assertIn("COPY remote-render-worker/healthcheck.sh /app/healthcheck.sh", dockerfile)
        self.assertIn("FROM runtime AS release", dockerfile)
        self.assertIn('ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]', dockerfile)
        self.assertIn("spring-boot-starter-actuator", (worker / "build.gradle.kts").read_text())
        config = yaml.safe_load((worker / "src/main/resources/application.yml").read_bytes())
        self.assertEqual(config["server"]["port"], 8090)
        source = worker / "src/main/java/com/example/platform/remoterender"
        auth = (source / "api/WorkerApiKeyFilter.java").read_text()
        self.assertIn('getHeader("X-Worker-Api-Key")', auth)
        probe = self.repo / "healthcheck.sh"
        shutil.copy2(worker / "healthcheck.sh", probe)
        # This PATH contains no network client. The local stub consumes stdin
        # and rejects the wrong endpoint, header and simulated HTTP failures.
        stub = self.repo / "probe-bin/curl"
        stub.parent.mkdir()
        stub.write_text("""#!/bin/sh
set -eu
test "$*" = "-fsS --max-time 2 --header @- http://127.0.0.1:8090/actuator/health"
read -r header
test "$header" = "X-Worker-Api-Key: fixture"
exit "$RESULT"
""")
        stub.chmod(0o700)
        for name, key, rc, want in (("missing", "", 0, 1), ("wrong", "invalid", 0, 1),
                                    ("unhealthy", "fixture", 22, 22), ("healthy stub", "fixture", 0, 0)):
            self.invoke("probe " + name, ("/bin/sh", "healthcheck.sh"), expected=want,
                        PATH=str(stub.parent), RESULT=str(rc), APP_REMOTE_WORKER_API_KEY=key)
        ci = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_bytes())
        builds = [s["with"] for s in ci["jobs"]["images"]["steps"]
                  if s.get("uses", "").startswith("docker/build-push-action@")]
        sources = {s.get("file", "Dockerfile"): s["tags"].split("/")[-1].split(":")[0] for s in builds}
        self.assertEqual(sources, {"Dockerfile": "platform-api",
                                   "remote-render-worker/Dockerfile": "platform-render-worker",
                                   "sandbox-worker/Dockerfile": "platform-sandbox-worker"})
        print(json.dumps(dict(builds=sources, release="BLOCKED", missing=[
            "authorized HTTPS path for non-loopback remote commands",
            "independent Squid provenance", "external TLS Secret and application secrets",
            "runtime identity and fresh incarnation", "provider plugins, executables and bound input workspace"
        ])))


if __name__ == "__main__":
    unittest.main(verbosity=2)
