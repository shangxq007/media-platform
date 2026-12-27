"""Render the repository's restricted base and atomically publish complete directories.

Linux only. All cooperating render/update invocations lock the checkout directory.
A reader needing a multi-file snapshot should also lock it (shared). Each published
path always names a complete directory. A killed run may leave private sibling
scratch, never used as input. Retry with the same inputs to finish either switch.
"""
import ctypes
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from contextlib import ExitStack

SCRIPT = Path(os.path.abspath(__file__))
ROOT = SCRIPT.parents[1]
NAMESPACES = {"staging": "media-platform-staging", "production": "media-platform"}
# Admission contract, independent of the files encountered on disk. The base
# Kustomization owns resource order. hpa.yaml contains two documents.
RESOURCES = {
    "namespace": ("Namespace", "media-platform"),
    "configmap": ("ConfigMap", "app-config"),
    "configmap-egress-proxy": ("ConfigMap", "egress-proxy-config"),
    "secret": ("Secret", "app-secrets"),
    "ingress": ("Ingress", "api-ingress"),
    "pvc": ("PersistentVolumeClaim", "app-data"),
    "hpa": ("HorizontalPodAutoscaler", "api-hpa", "render-worker-hpa"),
    "networkpolicy-api-egress": ("NetworkPolicy", "api-egress-policy"),
    "networkpolicy-render-worker-egress": ("NetworkPolicy", "render-worker-egress-policy"),
    "networkpolicy-egress-proxy": ("NetworkPolicy", "egress-proxy-network-policy"),
    "networkpolicy-sandbox-worker": ("NetworkPolicy", "sandbox-worker-network-policy"),
}
IMAGES = {
    "api": "platform-api:dev",
    "render-worker": "platform-render-worker:dev",
    "sandbox-worker": "media-platform/sandbox-worker:dev",
    "egress-proxy": "ubuntu/squid:6.6-22.04_stable",
}
for role in IMAGES:
    RESOURCES["service-" + role] = ("Service", role)
    RESOURCES["deployment-" + role] = ("Deployment", role)
MANAGED = {name + ".yaml" for name in RESOURCES} | {"kustomization.yaml"}
LABEL = r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
HOST = rf"{LABEL}(?:\.{LABEL})+"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def coordinates():
    registry = os.getenv("REGISTRY", "")
    tag = os.getenv("IMAGE_TAG", "")
    path = r"(?:/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*)*"
    match = re.fullmatch(rf"({HOST}|localhost)(?::([1-9][0-9]{{0,4}}))?{path}", registry)
    require(match and int(match[2] or 1) <= 65535 and len(registry + "/platform-sandbox-worker") <= 255,
            "Invalid REGISTRY (host[:port][/path] required)")
    require(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", tag)
            and tag.lower() not in {"dev", "latest"}, "Invalid IMAGE_TAG")
    return registry, tag


def check_path(path):
    require(path.resolve() == path and not path.is_symlink(), "Symlinked or aliased path")


def snapshot(directory, metadata_only=False):
    """Read without following symlinks. Preserve unrelated subtrees and empty directories."""
    check_path(directory)
    result = {}

    def visit(folder):
        for item in folder.iterdir():
            info = item.lstat()
            key = item.relative_to(directory).as_posix()
            if stat.S_ISDIR(info.st_mode):
                require(not item.is_mount(), "Nested mount")
                result[key] = None
                visit(item)
            else:
                require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "Unsafe file")
                result[key] = None if metadata_only else item.read_bytes()

    visit(directory)
    return result


def template(document):
    """Read only the two-space block syntax used in this base.

    Validate hierarchy before looking up fields. Refuse ambiguous keys, aliases,
    inline maps and unrecognised syntax rather than guessing YAML semantics.
    Keep literal blocks opaque and always emit the original source layout.
    """
    fields = []
    literal = None
    for line in document.splitlines():
        text = line.lstrip(" ")
        level = len(line) - len(text)
        if literal is not None and (not text or level > literal):
            continue
        literal = None
        if not text or text.startswith("#"):
            continue
        require(level % 2 == 0 and "\t" not in line, "Invalid indentation")
        item = text.startswith("- ")
        if item:
            fields.append((level, None, ""))
            level += 2
            text = text[2:]
        pair = re.fullmatch(r"([\w./-]+):(?: (\S.*))?", text, re.ASCII)
        if pair:
            key, raw = pair.groups()
            if raw == "|":
                literal = level
            fields.append((level, key, raw or ""))
        else:
            require(item and text, "Unsupported template entry")
            fields[-1] = (level - 2, None, text)

    def block(depth):
        require(fields and fields[-1][0] == depth, "Missing template block")
        sequence = fields[-1][1] is None
        result = [] if sequence else {}
        while fields and fields[-1][0] == depth:
            _, key, raw = fields.pop()
            require((key is None) == sequence, "Mixed template block")
            if not raw:
                value = block(depth + 2)
            elif raw == "|":
                value = None  # opaque literal, never valid as a reference
            elif raw[0] in ('"', '[') or raw in ("true", "false") or raw.isdigit():
                value = json.loads(raw)
                require(not isinstance(value, list) or all(isinstance(v, str) for v in value),
                        "Unsupported inline list")
            else:
                require(re.fullmatch(r"[A-Za-z0-9_./][A-Za-z0-9_.,:/-]*", raw),
                        "Unsupported template scalar")
                value = raw
            if sequence:
                result.append(value)
            else:
                require(key not in result, "Duplicate template field")
                result[key] = value
        return result

    fields.reverse()
    data = block(0)
    require(not fields and isinstance(data, dict), "Unconsumed template input")
    return data


def inventory(files, namespace):
    # Accept only our simple list of relative filenames. A resource is never
    # resolved from untrusted YAML, and neither missing nor extra files pass.
    require(files.keys() == MANAGED and all(files.values()), "Empty, unexpected or missing manifest")
    header = "apiVersion: kustomize.config.k8s.io/v1beta1\nkind: Kustomization\n\nresources:\n"
    index = files["kustomization.yaml"].decode()
    entries = index[len(header):].splitlines()
    require(index.startswith(header) and len(entries) == len(RESOURCES)
            and set(entries) == {f"  - {name}.yaml" for name in RESOURCES},
            "Invalid, duplicate or incomplete resource list")
    versions = {"NetworkPolicy": "networking.k8s.io/v1", "Ingress": "networking.k8s.io/v1",
                "HorizontalPodAutoscaler": "autoscaling/v2", "Deployment": "apps/v1"}
    resources = {}
    for stem, (kind, *names) in RESOURCES.items():
        body = files[stem + ".yaml"].decode()
        if kind == "Namespace":
            names = [namespace]
        docs = body.split("\n---\n")
        require(len(docs) == len(names), "Unexpected document count")
        for doc, name in zip(docs, names):
            obj = template(doc)
            metadata = obj["metadata"]
            require(obj["apiVersion"] == versions.get(kind, "v1") and obj["kind"] == kind
                    and metadata["name"] == name
                    and metadata.get("namespace") == (None if kind == "Namespace" else namespace),
                    f"Invalid identity in {stem}")
            if kind not in ("Namespace", "ConfigMap", "Secret"):
                require(isinstance(obj.get("spec"), dict), f"Missing spec in {stem}")
            resources[kind, name] = obj
    return resources


def ingress(resources, host, secret):
    spec = resources["Ingress", "api-ingress"]["spec"]
    rule, = spec["rules"]
    path, = rule["http"]["paths"]
    require(rule["host"] == host and spec["tls"] == [{"hosts": [host], "secretName": secret}],
            "Unexpected Ingress host or TLS Secret")
    require("defaultBackend" not in spec and path["path"] == "/" and path["pathType"] == "Prefix"
            and path["backend"] == {"service": {"name": "api", "port": {"number": 80}}},
            "Unexpected Ingress service reference")


def render(environment):
    registry, tag = coordinates()
    base = snapshot(ROOT / "k8s/base")
    ingress(inventory(base, "media-platform"), "api.media-platform.example.com", "api-tls")
    overlay = snapshot(ROOT / "k8s/overlays" / environment)
    require(overlay.keys() == {"environment.yaml"} and overlay["environment.yaml"], "Unexpected environment inputs")
    # Deliberately bounded scalars, no general YAML templating or arbitrary patches.
    fields = re.fullmatch(rf"namespace: ({LABEL})\nhost: ({HOST})\ntlsSecret: ({LABEL})\n?",
                          overlay["environment.yaml"].decode())
    require(fields and fields[1] == NAMESPACES[environment] and len(fields[2]) <= 253,
            "Invalid environment settings")
    namespace, host, tls = fields.groups()
    rendered = {}
    for name, data in base.items():
        body = data.decode()
        for prefix in ("  namespace: ", "kubernetes.io/metadata.name: "):
            body = body.replace(prefix + "media-platform\n", prefix + namespace + "\n")
        body = body.replace(".media-platform.svc.cluster.local", f".{namespace}.svc.cluster.local")
        if name == "namespace.yaml":
            body = body.replace("  name: media-platform\n", f"  name: {namespace}\n")
        if name == "ingress.yaml":
            body = re.sub(r"^( +-(?: host:)? )api\.media-platform\.example\.com$", rf"\g<1>{host}", body, flags=re.M)
            body = re.sub(r"^( +secretName: )api-tls$", rf"\g<1>{tls}", body, flags=re.M)
        if name.startswith("deployment-"):
            role = name[len("deployment-"):-len(".yaml")]
            image = IMAGES[role]
            require(re.findall(r"^ +image: (.+)$", body, re.M) == [image], "Unexpected deployment image")
            # CI builds three images. Preserve Squid's separate upstream tag.
            if role != "egress-proxy":
                body = body.replace("image: " + image, f"image: {registry}/platform-{role}:{tag}")
        if name == "deployment-api.yaml" and environment == "staging":
            for before, after in (("replicas: 2", "replicas: 1"), ('"512Mi"', '"256Mi"'), ('"2Gi"', '"1Gi"'),
                                  ('"250m"', '"125m"'), ('"1000m"', '"500m"')):
                require(body.count(before) == 1, "Unexpected API sizing")
                body = body.replace(before, after)
        rendered[name] = body.encode()
    resources = inventory(rendered, namespace)
    ingress(resources, host, tls)
    check_contract(resources, namespace)
    return rendered


def check_mounts(role, pod, container, resources):
    volumes = {entry["name"]: entry for entry in pod["volumes"]}
    mounts = {entry["mountPath"]: entry for entry in container["volumeMounts"]}
    require(len(volumes) == len(pod["volumes"]) and len(mounts) == len(container["volumeMounts"]),
            "Duplicate volume or mount")
    require({m["name"] for m in mounts.values()} == volumes.keys(), "Unresolved volume reference")
    if role in ("api", "render-worker"):
        require(volumes["data"]["persistentVolumeClaim"]["claimName"] == "app-data"
                and mounts["/data/platform"]["name"] == "data", "Unexpected application data binding")
    if role == "egress-proxy":
        name = volumes["config"]["configMap"]["name"]
        require(name == "egress-proxy-config", "Unexpected proxy ConfigMap")
        for key in ("allowed-domains.txt", "squid.conf"):
            mount = mounts["/etc/squid/" + key]
            require(mount["name"] == "config" and mount["subPath"] == key
                    and key in resources["ConfigMap", name]["data"], "Unresolved proxy mount")


def check_routes(resources):
    """All identities have already been checked against the selected namespace."""
    deployments = {role: resources["Deployment", role]["spec"] for role in IMAGES}
    labels = {role: spec["template"]["metadata"]["labels"] for role, spec in deployments.items()}
    routes = {"api": (80, 8080), "render-worker": (80, 8090),
              "sandbox-worker": (8091, 8091), "egress-proxy": (3128, 3128)}
    containers = {}
    for role, (front, backend) in routes.items():
        service = resources["Service", role]["spec"]
        selector = service["selector"]
        matches = [name for name, tags in labels.items() if selector.items() <= tags.items()]
        require(matches == [role] and deployments[role]["selector"] == {"matchLabels": selector}
                and service["type"] == "ClusterIP", f"Unexpected selector or service type for {role}")
        pod = deployments[role]["template"]["spec"]
        container, = pod["containers"]
        check_mounts(role, pod, container, resources)
        require(pod["securityContext"]["runAsNonRoot"] is True
                and container["securityContext"].get("runAsNonRoot", True) is True,
                "Unsafe deployment")
        exposed, = service["ports"]
        declared, = container["ports"]
        target = exposed["targetPort"]
        named = (isinstance(target, str) and re.fullmatch(r"[a-z][a-z0-9-]{0,14}", target)
                 and not target.endswith("-") and "--" not in target and target == declared.get("name"))
        require(exposed["port"] == front and declared["containerPort"] == backend
                and exposed.get("protocol", "TCP") == declared.get("protocol", "TCP") == "TCP"
                and (target == backend or named), f"Incorrect service route for {role}")
        containers[role] = container
    return containers


def check_contract(resources, namespace):
    config = resources["ConfigMap", "app-config"]["data"]
    expected = {
        "SPRING_PROFILES_ACTIVE": "prod", "APP_SECURITY_ENABLED": "true", "APP_SECURITY_OAUTH2_ENABLED": "true",
        "SERVER_PORT": "8080",
        "SPRING_DATASOURCE_URL": f"jdbc:postgresql://postgresql.{namespace}.svc.cluster.local:5432/platform",
        "APP_REMOTE_WORKER_CALLBACK_URL": f"http://api.{namespace}.svc.cluster.local:80",
    }
    require(expected.items() <= config.items(), "Unexpected shared configuration")
    for field in ("APP_SECURITY_DEV_AUTH_ENDPOINT", "APP_SECURITY_OIDC_DEV_BOOTSTRAP", "SANDBOX_EXECUTION_MODE"):
        require(str(config.get(field, "")).lower() not in ("true", "in-process"), "Unsafe security override")

    containers = check_routes(resources)
    secret = resources["Secret", "app-secrets"]
    require(secret["type"] == "Opaque" and "data" not in secret, "Unexpected Secret structure")
    secrets = secret["stringData"]
    key = "APP_REMOTE_WORKER_API_KEY"
    require(isinstance(secrets.get(key), str) and secrets[key].strip() and not secrets.keys() & config.keys(),
            "Missing worker key or ambiguous envFrom fields")
    for role, port in (("api", "8080"), ("render-worker", "8090")):
        target = resources["HorizontalPodAutoscaler", role + "-hpa"]["spec"]["scaleTargetRef"]
        require(target == {"apiVersion": "apps/v1", "kind": "Deployment", "name": role},
                "Unexpected autoscaler target")
        container = containers[role]
        require(container["envFrom"] == [{"configMapRef": {"name": "app-config"}},
                                         {"secretRef": {"name": "app-secrets"}}],
                "Unexpected ConfigMap or Secret binding")
        env = {row["name"]: row for row in container["env"]}
        require(len(env) == len(container["env"]) and not (set(env) & (expected.keys() - {"SERVER_PORT"})),
                "Duplicate environment entry or unexpected override")
        require(env.get("SERVER_PORT", {"value": config["SERVER_PORT"]})["value"] == port,
                "Incorrect process port")
        if role == "render-worker":
            binding = {"name": "app-secrets", "key": key, "optional": False}
            require(env[key] == {"name": key, "valueFrom": {"secretKeyRef": binding}}
                    and env[key]["valueFrom"]["secretKeyRef"]["optional"] is False,
                    "Unexpected worker Secret reference")
            for probe in ("livenessProbe", "readinessProbe"):
                require(container[probe].get("exec") == {"command": ["sh", "/app/healthcheck.sh"]}
                        and not container[probe].keys() & {"httpGet", "grpc", "tcpSocket"},
                        "Missing authenticated worker probe")


def check_layout(environment):
    # Check both directions, even if the other environment is a dangling link
    # today. Publishing the requested path must never change what it resolves to.
    directories = set()
    for parent in (ROOT / "build/k8s", ROOT / "gitops"):
        for name in NAMESPACES:
            path = parent / name
            check_path(path)
            if not path.exists():
                continue
            info = path.stat()
            identity = info.st_dev, info.st_ino
            require(stat.S_ISDIR(info.st_mode) and not path.is_mount() and identity not in directories,
                    "Invalid or overlapping environment directories")
            directories.add(identity)
            if name != environment:
                snapshot(path, metadata_only=True)


def prior(directory):
    check_path(directory)
    if not directory.exists():
        return None
    require(directory.is_dir() and not directory.is_mount() and directory.stat().st_mode & 0o222,
            "Read-only or invalid destination")
    files = snapshot(directory)
    yaml = {name for name in files if name.lower().endswith((".yaml", ".yml"))}
    require(yaml == MANAGED and all(files[name] for name in yaml),
            "Unrecognized previous set, preserve and reconcile before retry")
    return files


def fsync_directory(directory):
    fd = os.open(directory, os.O_DIRECTORY | os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def prepare(stack, destination, previous, expected, source=None):
    destination.parent.mkdir(parents=True, exist_ok=True)
    scratch = stack.enter_context(tempfile.TemporaryDirectory(
        dir=destination.parent, prefix=f".{destination.name}-refresh-"))
    candidate = Path(scratch)
    if source is None:
        for name, data in expected.items():
            (candidate / name).write_bytes(data)
    else:
        subprocess.run(["cp", *(source / name for name in sorted(expected)), candidate],
                       check=True, stderr=subprocess.PIPE)
    # A damaged copy must not redirect a subsequent write of README or other
    # non-managed files through a surprise link in the staging area.
    require(snapshot(candidate) == expected, "Rendered set or copy differs")
    kept = {key: value for key, value in (previous or {}).items() if key not in MANAGED}
    for name, content in kept.items():
        if "/" in name:
            continue  # already preserved by copytree
        if content is None:
            shutil.copytree(destination / name, candidate / name, symlinks=True)
        else:
            shutil.copy2(destination / name, candidate / name)
    files = snapshot(candidate)
    require(files == {**expected, **kept}, "Candidate bytes or members differ")
    for name, data in files.items():
        if data is None:
            fsync_directory(candidate / name)
            continue
        with (candidate / name).open("rb") as staged:
            os.fsync(staged.fileno())
            require(hashlib.sha256(staged.read()).digest() == hashlib.sha256(data).digest(),
                    "Digest mismatch after copy")
    candidate.chmod(stat.S_IMODE(destination.stat().st_mode) if previous is not None else 0o755)
    fsync_directory(candidate)
    fsync_directory(candidate.parent)
    return candidate


def publish(candidate, destination, previous, expected):
    # Never fall back to a remove/rename pair. On unsupported hosts/filesystems
    # the previous directory stays in place. The old set becomes private scratch
    # in the same syscall, so interruption cannot expose a half-written tree.
    require(prior(destination) == previous, "Destination changed during refresh")
    kept = {name: data for name, data in (previous or {}).items() if name not in MANAGED}
    require(snapshot(candidate) == {**expected, **kept}, "Candidate changed before switch")
    rename = ctypes.CDLL(None, use_errno=True).renameat2
    at_fdcwd = -100
    rename_noreplace, rename_exchange = 1, 2
    flags = rename_noreplace if previous is None else rename_exchange
    if rename(at_fdcwd, os.fsencode(candidate), at_fdcwd, os.fsencode(destination), flags):
        raise OSError(ctypes.get_errno(), "Atomic directory switch failed")
    fsync_directory(destination.parent)


def refresh(mode, environment):
    require(mode in ("render", "update") and environment in NAMESPACES,
            "Expected exactly one environment (staging or production)")
    require(Path(__file__).resolve() == SCRIPT, "Symlinked script path")
    build = ROOT / "build/k8s" / environment
    gitops = ROOT / "gitops" / environment
    with ExitStack() as stack:
        lock = os.open(ROOT, os.O_DIRECTORY | os.O_RDONLY)
        stack.callback(os.close, lock)
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        check_layout(environment)
        expected = render(environment)
        old_build = prior(build)
        if mode == "update":
            old_gitops = prior(gitops)
            require(old_gitops is not None, "Expected existing GitOps environment")
        artifact = prepare(stack, build, old_build, expected)
        if mode == "update":
            staged = prepare(stack, gitops, old_gitops, expected, source=artifact)
        check_layout(environment)
        publish(artifact, build, old_build, expected)
        if mode == "update":
            publish(staged, gitops, old_gitops, expected)
    print(f"{environment} {mode} complete. Static inputs only.")
    print("Release blocked pending reviewed image provenance, TLS, secrets and worker runtime bindings.")


if __name__ == "__main__":
    try:
        require(len(sys.argv) == 3, "Expected one environment")
        refresh(*sys.argv[1:])
    except (ValueError, OSError, KeyError, TypeError, AttributeError, RuntimeError, subprocess.CalledProcessError) as exc:
        # Do not log input values, file contents or private absolute paths.
        message = str(exc) if type(exc) is ValueError else type(exc).__name__
        sys.exit("Manifest refresh failed: " + message)
