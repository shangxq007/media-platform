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
                (("staging", self.stage), ("production", self.prod), ("artifact", self.build))}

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
            self.assertEqual({k: v for k, v in members(folder).items() if k.endswith(".yaml")}, output)
            committed = members(source)
            changed = sorted(k for k, v in output.items() if v != committed.get(k))
            print(json.dumps(dict(generated=environment, members=output, documents=len(docs), changed=changed)))
            # Prior complete builds may be stale and must not be used as input.
            (artifact / "configmap.yaml").write_text("stale: true\n")
            self.invoke(environment + " repeat", (UPDATE, environment))
            self.assertEqual(members(artifact), output)
            self.assertEqual({k: v for k, v in members(folder).items() if k.endswith(".yaml")}, output)
            artifact.rename(self.repo / ("clean-" + environment))
            self.invoke(environment + " clean render", (RENDER, environment))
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

    def test_worker_auth_and_image_contract(self):
        worker = ROOT / "remote-render-worker"
        dockerfile = (worker / "Dockerfile").read_text()
        self.assertIn("COPY remote-render-worker/healthcheck.sh /app/healthcheck.sh", dockerfile)
        self.assertIn("FROM runtime AS release", dockerfile)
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
