"""Render the repository's restricted base and atomically publish complete directories.

Linux only. All cooperating render/update invocations lock the checkout directory.
A reader needing a multi-file snapshot should also lock it (shared). Each published
path switches independently. During update the build can be new while GitOps
is still old. A completed rename is visible but not confirmed durable until
its parent fsync succeeds. Keep both previous trees and a durable pending
record across that window. Under the same lock retry identical inputs to
verify and roll forward. Never roll back or reuse unverified scratch.
Missing or inconsistent evidence requires manual reconciliation.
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


def plain_string(token):
    """Plain keys and strings must stay strings under YAML implicit typing."""
    if not re.fullmatch(r"[A-Za-z0-9_./][A-Za-z0-9_.,:/-]*", token) or token.endswith(":"):
        return False
    text = token.lower()
    if text in {"null", "y", "n", "yes", "no", "true", "false", "on", "off", ".inf", ".nan"}:
        return False
    # The alphabet above excludes signs at the start and whitespace. Include
    # alternate radices, separators, exponents, sexagesimal and timestamps.
    return not re.fullmatch(
        r"0x[0-9a-f]+|0b[01]+|0o[0-7]+|(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:e-?[0-9]+)?"
        r"|[0-9]+(?::[0-9]{1,2})+(?:\.[0-9]*)?"
        r"|[0-9]{4}-[0-9]{1,2}-[0-9]{1,2}(?:t[0-9]{1,2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]*)?"
        r"(?:z|-[0-9]{1,2}(?::[0-9]{2})?)?)?", text.replace("_", ""))


def check_label(key, value):
    """Kubernetes qualified key and string value, including the empty string."""
    part = r"[A-Za-z0-9](?:[A-Za-z0-9_.-]{0,61}[A-Za-z0-9])?"
    prefix, slash, name = key.rpartition("/")
    require(not slash or (len(prefix) <= 253 and all(re.fullmatch(LABEL, s) for s in prefix.split("."))),
            "Invalid label DNS prefix")
    require(re.fullmatch(part, name) and isinstance(value, str) and (not value or re.fullmatch(part, value)),
            "Invalid label name or value")


def template(document, kind):
    """Read only the two-space block syntax used in this base.

    Validate hierarchy before looking up fields. Refuse ambiguous keys, aliases,
    inline maps and unrecognised syntax rather than guessing YAML semantics.
    Preserve literal lines separately from scalar references for static
    checks only. The output still uses the original source layout.
    """
    fields = []
    literal = None
    for line in document.split("\n"):
        require(line.isprintable(), "Unsupported template control character")
        text = line.lstrip(" ")
        level = len(line) - len(text)
        if literal is not None and (not text or level > literal):
            if text:
                lines = fields[-1][2]
                require(level >= literal + 2 and (lines or level == literal + 2),
                        "Unsupported literal indentation")
                lines.append(line[literal + 2:])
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
            require(plain_string(key), "Ambiguous template key")
            if raw == "|":
                literal = level
            fields.append((level, key, [] if raw == "|" else raw or ""))
        else:
            require(item and text, "Unsupported template entry")
            fields[-1] = (level - 2, None, text)

    def scalar(key, raw, labels):
        if raw[0] in ('"', '['):
            value = json.loads(raw)
            require(not isinstance(value, list) or all(isinstance(v, str) for v in value),
                    "Unsupported inline list")
            return value
        if raw in ("true", "false"):
            # A bool must never pass as the integer 0 or 1 in a comparison.
            require(not labels and kind == "Deployment"
                    and key in {"runAsNonRoot", "allowPrivilegeEscalation", "readOnlyRootFilesystem",
                                "readOnly", "optional"}, "Unexpected boolean scalar")
            return raw == "true"
        if re.fullmatch(r"0|[1-9][0-9]*", raw):
            return int(raw)
        # Preserve exact decimal spelling for the quantity validators. No
        # float conversion and no implicit decimal-to-string in other fields.
        quantity = ((kind == "Deployment" and key in {"cpu", "memory", "sizeLimit"})
                    or (kind == "PersistentVolumeClaim" and key == "storage"))
        if not labels and quantity and re.fullmatch(r"(?:0|[1-9][0-9]*)\.[0-9]+", raw):
            return raw
        require(plain_string(raw), "Unsupported or ambiguous template scalar")
        return raw

    def block(depth, *, labels=False):
        require(fields and fields[-1][0] == depth, "Missing template block")
        sequence = fields[-1][1] is None
        require(not labels or not sequence, "Expected a label map")
        result = [] if sequence else {}
        while fields and fields[-1][0] == depth:
            _, key, raw = fields.pop()
            require((key is None) == sequence, "Mixed template block")
            # Validate each label map before comparing selectors. Deployment
            # and policy selectors use matchLabels, Services use a direct map.
            if not labels and (key in ("labels", "matchLabels") or (kind == "Service" and key == "selector")):
                require(raw == "", "Expected a block of labels")
                value = block(depth + 2, labels=True)
            elif isinstance(raw, list):
                require(raw, "Empty literal block")
                value = tuple(raw)
            elif not raw:
                value = block(depth + 2)
            else:
                value = scalar(key, raw, labels)
            if labels:
                check_label(key, value)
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
            obj = template(doc, kind)
            metadata = obj["metadata"]
            require(obj["apiVersion"] == versions.get(kind, "v1") and obj["kind"] == kind
                    and metadata["name"] == name
                    and metadata.get("namespace") == (None if kind == "Namespace" else namespace),
                    f"Invalid identity in {stem}")
            fields = {"name"} if kind == "Namespace" else {"name", "namespace", "labels"}
            if kind == "Ingress":
                fields.add("annotations")
            require(metadata.keys() <= fields, f"Unsupported metadata in {stem}")
            payload = {"Namespace": set(), "ConfigMap": {"data"}, "Secret": {"type", "stringData"}}
            require(obj.keys() == {"apiVersion", "kind", "metadata"} | payload.get(kind, {"spec"}),
                    f"Missing or unsupported resource fields in {stem}")
            if kind not in payload:
                require(isinstance(obj["spec"], dict), f"Missing spec in {stem}")
            resources[kind, name] = obj
    return resources


def ingress(resources, host, secret):
    obj = resources["Ingress", "api-ingress"]
    spec = obj["spec"]
    settings = obj["metadata"]["annotations"]
    prefix = "nginx.ingress.kubernetes.io/"
    require(settings.keys() == {prefix + key for key in ("proxy-body-size", "proxy-read-timeout", "configuration-snippet")}
            and re.fullmatch(r"[1-9][0-9]{0,8}m", settings[prefix + "proxy-body-size"])
            and re.fullmatch(r"[1-9][0-9]{0,8}", settings[prefix + "proxy-read-timeout"]),
            "Unexpected Ingress annotations")
    # Keep the existing literal security header contract. Do not interpret
    # arbitrary controller configuration or claim a running Nginx check.
    headers = active_lines(settings[prefix + "configuration-snippet"])
    require(headers == [
        'add_header X-Content-Type-Options "nosniff" always;',
        'add_header Referrer-Policy "strict-origin-when-cross-origin" always;',
        'add_header X-Frame-Options "DENY" always;',
        'add_header Permissions-Policy "camera=(), microphone=(), geolocation=(), payment=(), '
        'usb=(), magnetometer=(), gyroscope=(), accelerometer=()" always;'
    ], "Unexpected Ingress header configuration")
    require(spec.keys() == {"ingressClassName", "rules", "tls"} and spec["ingressClassName"] == "nginx",
            "Unexpected Ingress controller")
    rule, = spec["rules"]
    path, = rule["http"]["paths"]
    require(rule["host"] == host and spec["tls"] == [{"hosts": [host], "secretName": secret}],
            "Unexpected Ingress host or TLS Secret")
    # Inventory is scoped to the Ingress namespace. Its one managed Secret
    # holds opaque application settings. TLS is provisioned externally.
    require(("Secret", secret) not in resources, "Ingress TLS conflicts with the application Secret")
    require(rule.keys() == {"host", "http"} and rule["http"].keys() == {"paths"}
            and path.keys() == {"path", "pathType", "backend"}
            and path["path"] == "/" and path["pathType"] == "Prefix"
            and path["backend"] == {"service": {"name": "api", "port": {"number": 80}}},
            "Unexpected Ingress service reference")


def render(environment):
    registry, tag = coordinates()
    base = snapshot(ROOT / "k8s/base")
    # Only this reviewed source lacks the last Permissions-Policy terminator.
    # Correct its in-memory copy before both strict Ingress checks.
    source = base.get("ingress.yaml")
    historical = "4ec34d1a60a8e018a51af1681d2b22eac463d13f1f70876733a8cf6cf801322b"
    if source and hashlib.sha256(source).hexdigest() == historical:
        before, boundary, after = source.partition(b"\nspec:\n")
        require(boundary and before.endswith(b'accelerometer=()" always'), "Unexpected Ingress header boundary")
        base["ingress.yaml"] = before + b";" + boundary + after
    ingress(inventory(base, "media-platform"), "api.media-platform.example.com", "api-tls")
    overlay = snapshot(ROOT / "k8s/overlays" / environment)
    require(overlay.keys() == {"environment.yaml"} and overlay["environment.yaml"], "Unexpected environment inputs")
    # Deliberately bounded scalars, no general YAML templating or arbitrary patches.
    fields = re.fullmatch(rf"namespace: ({LABEL})\nhost: ({HOST})\ntlsSecret: ({LABEL})\n?",
                          overlay["environment.yaml"].decode())
    require(fields and fields[1] == NAMESPACES[environment] and len(fields[2]) <= 253,
            "Invalid environment settings")
    namespace, host, tls = fields.groups()
    # Ingress requires DNS names. URI clients can interpret a decimal or
    # 0x-prefixed numeric last label as IPv4, even with leading zeroes or
    # fewer than four parts. Numeric labels elsewhere are ordinary DNS.
    require(not re.fullmatch(r"[0-9]+|0x[0-9a-f]*", host.rsplit(".", 1)[-1]),
            "Ingress requires a DNS hostname")
    require(plain_string(host) and plain_string(tls), "Ambiguous Ingress host or TLS Secret name")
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


def check_storage(resources):
    """The API and render worker share a writable NFS filesystem."""
    spec = resources["PersistentVolumeClaim", "app-data"]["spec"]
    require(spec.get("accessModes") == ["ReadWriteMany"] and spec.get("storageClassName") == "nfs-client"
            and spec.get("volumeMode", "Filesystem") == "Filesystem"
            and spec.keys() <= {"accessModes", "storageClassName", "volumeMode", "resources"},
            "Unexpected shared storage contract")
    capacity = spec.get("resources")
    require(isinstance(capacity, dict) and capacity.keys() == {"requests"},
            "Missing storage requests")
    request = capacity["requests"]
    require(isinstance(request, dict) and request.keys() == {"storage"},
            "Unexpected storage resource fields")
    check_quantity(request["storage"])


def check_quantity(value):
    """Storage and container memory use exact positive whole bytes.

    Accept unsigned decimal, up to three fractional places and an optional
    decimal SI or binary SI suffix. No rounding, exponent or overflow.
    """
    quantity = str(value)
    match = re.fullmatch(r"(0|[1-9][0-9]{0,18})(?:\.([0-9]{1,3}))?(k|[MGTPE]|[KMGTPE]i)?", quantity)
    require(match, "Unsupported storage quantity")
    integer, fraction, suffix = match.groups()
    scale = 1
    if suffix:
        base = 1024 if suffix.endswith("i") else 1000
        scale = base ** ("KMGTPE".index(suffix[0].upper()) + 1)
    fraction = fraction or ""
    size, remainder = divmod(int(integer + fraction) * scale, 10 ** len(fraction))
    require(not remainder and 0 < size < 2 ** 63, "Expected positive whole bytes")
    return size


def check_mounts(role, pod, container, resources):
    volumes = {entry["name"]: entry for entry in pod["volumes"]}
    mounts = {entry["mountPath"]: entry for entry in container["volumeMounts"]}
    require(len(volumes) == len(pod["volumes"]) and len(mounts) == len(container["volumeMounts"]),
            "Duplicate volume or mount")
    # Match every source and consumer. A valid PVC or ConfigMap in the same
    # namespace still cannot substitute for a role's private scratch space.
    scratch = {"tmp": "/tmp"}
    if role == "egress-proxy":
        scratch.update(cache="/var/spool/squid", logs="/var/log/squid", run="/run/squid")
    writable = dict(scratch)
    config_paths = set()
    for name in scratch:
        volume = volumes[name]
        require(volume.keys() == {"name", "emptyDir"} and isinstance(volume["emptyDir"], dict)
                and volume["emptyDir"].keys() == {"sizeLimit"},
                "Expected a bounded emptyDir")
        check_quantity(volume["emptyDir"]["sizeLimit"])
    if role in ("api", "render-worker"):
        writable["data"] = "/data/platform"
        data = volumes["data"]
        require(data.keys() == {"name", "persistentVolumeClaim"}, "Unexpected data source")
        claim = data["persistentVolumeClaim"]
        require(claim.keys() <= {"claimName", "readOnly"} and claim["claimName"] == "app-data"
                and ("PersistentVolumeClaim", claim["claimName"]) in resources
                and claim.get("readOnly", False) is False, "Unexpected application data binding")
    if role == "egress-proxy":
        name = "egress-proxy-config"
        require(volumes["config"] == {"name": "config", "configMap": {"name": name}},
                "Unexpected proxy ConfigMap")
        for key in ("allowed-domains.txt", "squid.conf"):
            path = "/etc/squid/" + key
            config_paths.add(path)
            mount = mounts[path]
            require(mount == {"name": "config", "mountPath": path, "subPath": key, "readOnly": True}
                    and mount["readOnly"] is True and key in resources["ConfigMap", name]["data"],
                    "Unresolved proxy mount")
    for name, path in writable.items():
        mount = mounts[path]
        require(mount.keys() <= {"name", "mountPath", "readOnly"} and mount["name"] == name
                and mount.get("readOnly", False) is False, "Unexpected writable mount")
    require(volumes.keys() == writable.keys() | ({"config"} if config_paths else set())
            and mounts.keys() == set(writable.values()) | config_paths,
            "Unexpected volume or mount")


def container_memory_limit(resources):
    """Validate the two supported resources after environment-specific sizing."""
    def millicores(value):
        match = re.fullmatch(r"(0|[1-9][0-9]{0,14})(m|\.[0-9]{1,3})?", str(value))
        require(match, "Unsupported CPU quantity")
        whole, suffix = match.groups()
        if suffix == "m":
            return int(whole)
        return int(whole) * 1000 + int((suffix or ".")[1:].ljust(3, "0"))

    require(resources.keys() == {"requests", "limits"}
            and all(row.keys() == {"cpu", "memory"} for row in resources.values()),
            "Unsupported container resource dependency")
    request, limit = resources["requests"], resources["limits"]
    ceiling = check_quantity(limit["memory"])
    require(check_quantity(request["memory"]) <= ceiling
            and 0 < millicores(request["cpu"]) <= millicores(limit["cpu"]),
            "Invalid container resource bounds")
    return ceiling


def check_pod(role, template):
    """Keep the reviewed default admission path for all four deployments.

    This set defines no ServiceAccount, runtime class, scheduler, resource
    claim or pull Secret. External admission, extra containers, local profiles
    and injected launch hooks need separate review before use.
    """
    pod = template["spec"]
    require(template.keys() == {"metadata", "spec"} and template["metadata"].keys() == {"labels"}
            and pod.keys() == {"securityContext", "containers", "volumes"},
            "Unverified pod dependency")
    container, = pod["containers"]
    fields = {"name", "image", "securityContext", "ports", "resources", "volumeMounts",
              "readinessProbe", "livenessProbe"}
    if role in ("api", "render-worker"):
        fields.update(("env", "envFrom"))
    if role == "sandbox-worker":
        fields.add("imagePullPolicy")
    require(container.keys() == fields and container.get("imagePullPolicy", "IfNotPresent") == "IfNotPresent"
            and container["name"] == ("squid" if role == "egress-proxy" else role),
            "Unverified container or launch dependency")

    # Three image users are pinned by their Dockerfiles. Squid's numeric
    # identity is the declared template value, pending external provenance.
    uid = {"api": 10001, "render-worker": 10002, "sandbox-worker": 10003, "egress-proxy": 13}[role]
    context = pod["securityContext"]
    require(context == {"runAsNonRoot": True, "runAsUser": uid, "runAsGroup": uid,
                        "fsGroup": uid, "seccompProfile": {"type": "RuntimeDefault"}}
            and context["runAsNonRoot"] is True, "Unexpected pod security context")
    security = container["securityContext"]
    require(security.keys() <= {"runAsNonRoot", "allowPrivilegeEscalation", "readOnlyRootFilesystem", "capabilities"}
            and security.get("runAsNonRoot", True) is True and security["allowPrivilegeEscalation"] is False
            and security["readOnlyRootFilesystem"] is True and security["capabilities"] == {"drop": ["ALL"]},
            "Unexpected container security context")
    return container, container_memory_limit(container["resources"])


def check_probes(role, container, backend):
    for name in ("livenessProbe", "readinessProbe"):
        probe = container[name]
        if role == "render-worker":
            action = {"exec": {"command": ["sh", "/app/healthcheck.sh"]}}
        elif role == "egress-proxy":
            action = {"tcpSocket": {"port": backend}}
        else:
            path = "/healthz" if name == "livenessProbe" else "/readyz"
            if role == "sandbox-worker":
                path = "/v1/sandbox/healthz"
            action = {"httpGet": {"path": path, "port": backend}}
        # Apply Kubernetes defaults only for validation. The rendered bytes
        # retain omitted fields, including the sandbox probes' one-second timeout.
        defaults = {"timeoutSeconds": 1, "periodSeconds": 10, "initialDelaySeconds": 0,
                    "failureThreshold": 3, "successThreshold": 1}
        require(probe.keys() <= action.keys() | defaults.keys()
                and all(probe.get(k) == v for k, v in action.items()), "Unexpected probe dependency")
        for field, default in defaults.items():
            value = probe.get(field, default)
            minimum = 0 if field == "initialDelaySeconds" else 1
            require(type(value) is int and minimum <= value < 2 ** 31, "Invalid probe timing")
        require(name != "livenessProbe" or probe.get("successThreshold", 1) == 1,
                "Liveness requires a single success")


def check_policies(resources, namespace, deployments, labels, routes):
    """Admit the reviewed flows. Inventory has checked resource namespaces.

    Local peers reuse the unique Deployment selectors and Pod ports verified
    against Services. External selectors are static requirements only.
    """
    def local(role):
        return {"podSelector": deployments[role]["selector"]}

    def scoped(ns, **tags):
        if ns == namespace:
            require(not any(tags.items() <= pod.items() for pod in labels.values()),
                    "External egress selector matches a managed Pod")
        return {"namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": ns}},
                "podSelector": {"matchLabels": tags}}

    def tcp(*ports):
        return [{"protocol": "TCP", "port": number} for number in ports]

    def same_members(actual, expected):
        return (isinstance(actual, list) and len(actual) == len(expected)
                and all(actual.count(entry) == 1 for entry in expected))

    applications = {"api", "render-worker"}
    # Readiness identifies the two allowed proxy callers by component.
    for role in applications:
        require(deployments[role]["selector"]["matchLabels"].get("component") == role,
                "Unexpected proxy caller component")
    # The sandbox's ingress uses the common label, unlike the two separate
    # component selectors on the proxy. Confirm that it selects just this pair.
    shared = {"app": "media-platform"}
    require({role for role, tags in labels.items() if shared.items() <= tags.items()} == applications,
            "Unexpected sandbox ingress label coverage")
    dns = scoped("kube-system", **{"k8s-app": "kube-dns"})
    for role in deployments:
        suffix = "-egress" if role in applications else ""
        identity = RESOURCES["networkpolicy-" + role + suffix]
        policy = resources[identity]["spec"]
        directions = ["Egress"] if role in applications else ["Ingress", "Egress"]
        require(policy.keys() == {"podSelector", "policyTypes"} | {d.lower() for d in directions}
                and same_members(policy["policyTypes"], directions)
                and policy["podSelector"] == deployments[role]["selector"],
                f"Unexpected policy selector or direction for {role}")

        if "Ingress" in directions:
            sources = ([local("api"), local("render-worker")] if role == "egress-proxy"
                       else [{"podSelector": {"matchLabels": shared}}])
            incoming, = policy["ingress"]
            require(incoming.keys() == {"from", "ports"} and same_members(incoming["from"], sources)
                    and incoming["ports"] == tcp(routes[role][1]), f"Unexpected ingress for {role}")

        allowed = []
        if role != "sandbox-worker":
            allowed.append((dns, [{"protocol": "UDP", "port": 53}, *tcp(53)]))
        if role in applications:
            target = "sandbox-worker" if role == "api" else "api"
            for peer in (target, "egress-proxy"):
                allowed.append((local(peer), tcp(routes[peer][1])))
            allowed.append((scoped(namespace, app="postgresql"), tcp(5432)))
            allowed.append((scoped(namespace, app="minio"), tcp(9000, 443)))
        elif role == "egress-proxy":
            # Only this policy contains an external IP block without ports.
            allowed.append(({"ipBlock": {"cidr": "0.0.0.0/0", "except": [
                "169.254.0.0/16", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8"
            ]}}, None))
        outgoing = policy["egress"]
        require(isinstance(outgoing, list) and len(outgoing) == len(allowed), "Unexpected egress count")
        for peer, ports in allowed:
            matches = [rule for rule in outgoing if rule.get("to") == [peer]]
            require(len(matches) == 1, f"Missing or ambiguous egress peer for {role}")
            rule = matches[0]
            if ports is None:
                require(rule.keys() == {"to"}, "Unexpected proxy egress rule")
            else:
                require(rule.keys() == {"to", "ports"} and same_members(rule["ports"], ports),
                        f"Unexpected egress ports for {role}")


def positive_int32(value):
    return type(value) is int and 0 < value < 2 ** 31


def check_autoscaler(resources, role):
    """Both templates scale on CPU utilization relative to the Pod request."""
    spec = resources["HorizontalPodAutoscaler", role + "-hpa"]["spec"]
    require(spec.keys() == {"scaleTargetRef", "minReplicas", "maxReplicas", "metrics"}
            and spec["scaleTargetRef"] == {"apiVersion": "apps/v1", "kind": "Deployment", "name": role},
            "Incomplete or unsupported autoscaler")
    low, high = spec["minReplicas"], spec["maxReplicas"]
    require(positive_int32(low) and positive_int32(high) and low <= high, "Invalid autoscaler capacity")
    metric, = spec["metrics"]
    resource = metric["resource"]
    target = resource["target"]
    require(metric.keys() == {"type", "resource"} and metric["type"] == "Resource"
            and resource.keys() == {"name", "target"} and resource["name"] == "cpu"
            and target.keys() == {"type", "averageUtilization"} and target["type"] == "Utilization"
            and positive_int32(target["averageUtilization"]), "Invalid autoscaler CPU metric")


def check_routes(resources, namespace):
    """All identities have already been checked against the selected namespace."""
    deployments = {role: resources["Deployment", role]["spec"] for role in IMAGES}
    labels = {role: spec["template"]["metadata"]["labels"] for role, spec in deployments.items()}
    routes = {"api": (80, 8080), "render-worker": (80, 8090),
              "sandbox-worker": (8091, 8091), "egress-proxy": (3128, 3128)}
    containers = {}
    for role, (front, backend) in routes.items():
        service = resources["Service", role]["spec"]
        require(service.keys() == {"selector", "ports", "type"}
                and deployments[role].keys() == {"replicas", "selector", "template"}
                and positive_int32(deployments[role]["replicas"]), "Unexpected service or deployment spec")
        selector = service["selector"]
        matches = [name for name, tags in labels.items() if selector.items() <= tags.items()]
        # The Deployment controller sets pod-template-hash on the actual Pods.
        require(matches == [role] and "pod-template-hash" not in labels[role]
                and deployments[role]["selector"] == {"matchLabels": selector}
                and service["type"] == "ClusterIP", f"Unexpected selector or service type for {role}")
        template_spec = deployments[role]["template"]
        container, memory_limit = check_pod(role, template_spec)
        check_mounts(role, template_spec["spec"], container, resources)
        exposed, = service["ports"]
        declared, = container["ports"]
        target = exposed["targetPort"]
        for entry in (exposed, declared):
            if "name" in entry:
                name = entry["name"]
                require(isinstance(name, str) and re.fullmatch(r"[a-z][a-z0-9-]{0,14}", name)
                        and not name.endswith("-") and "--" not in name, "Invalid port name")
        numeric = type(target) is int and target == backend
        named = isinstance(target, str) and target == declared.get("name")
        require(exposed.keys() <= {"name", "protocol", "port", "targetPort"}
                and declared.keys() <= {"name", "protocol", "containerPort"}
                and type(exposed["port"]) is int and exposed["port"] == front
                and type(declared["containerPort"]) is int and declared["containerPort"] == backend
                and exposed.get("protocol", "TCP") == declared.get("protocol", "TCP") == "TCP"
                and (numeric or named), f"Incorrect service route for {role}")
        check_probes(role, container, backend)
        containers[role] = container, memory_limit
    check_policies(resources, namespace, deployments, labels, routes)
    return containers


def check_jvm_options(sources, port, memory_limit):
    """Bounded literal subset for Temurin. Never infer JVM defaults or order.

    Heap sizes use binary K/M/G units. Admit whole MiB only, conservatively
    above Java's minimums. An explicit initial heap needs a known maximum.
    Leaving space beyond the heap cannot establish actual native memory use.
    """
    heap = {}
    properties = set()
    mib = 1024 ** 2
    minimum = {"Xms": 2 * mib, "Xmx": 4 * mib}
    require(memory_limit > minimum["Xmx"], "Container limit cannot accommodate a supported heap")
    for value in sources:
        require(re.fullmatch(r"[ -~]*", value), "Unsupported JVM options")
        for word in value.split():
            if word in {f"-Dserver.port={port}", "-Dspring.profiles.active=prod"}:
                require(word not in properties, "Duplicate JVM property")
                properties.add(word)
                continue
            flag = re.fullmatch(r"-(Xms|Xmx)([1-9][0-9]{0,15})([kKmMgG])", word)
            require(flag, "Conflicting or unverified JVM option")
            name, number, unit = flag.groups()
            require(name not in heap, "Duplicate JVM heap setting")
            size = int(number) * 1024 ** ("kmg".index(unit.lower()) + 1)
            require(size % mib == 0 and minimum[name] <= size < memory_limit,
                    "Heap size outside supported container bounds")
            heap[name] = size
    if "Xms" in heap:
        require("Xmx" in heap and heap["Xms"] <= heap["Xmx"], "Unverified or conflicting heap bounds")


def check_launcher(inherited, env, port, memory_limit, options, proxy_port):
    """Static contract for both images' sh -c 'exec java $JAVA_OPTS -jar ...'.

    Kubelet applies env after envFrom. Accept only literal options whose effect
    is known for every source. Never evaluate substitutions, option files or
    shell syntax, or resolve a conflict by guessing JVM option precedence.
    """
    effective = dict(inherited)
    for name, row in env.items():
        require(row.keys() == {"name", "value"}, "Indirect process setting")
        effective[name] = row["value"]
    require(effective["SERVER_PORT"] == port and effective["SPRING_PROFILES_ACTIVE"] == "prod",
            "Incorrect process port or profile")
    proxies = {"HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy"}
    bypass = {"localhost", "127.0.0.1", ".svc", ".cluster.local", "postgresql", "minio",
              "platform-api", "sandbox-worker", "egress-proxy"}
    require(env.keys() <= proxies | options | {"SERVER_PORT", "SPRING_PROFILES_ACTIVE", "NO_PROXY", "no_proxy"}
            and all(isinstance(v, str) and "\x00" not in v for v in effective.values()),
            "Unverified process environment")
    require(all(effective.get(k) == f"http://egress-proxy:{proxy_port}" for k in proxies),
            "Missing or conflicting proxy endpoint")
    for name in ("NO_PROXY", "no_proxy"):
        exclusions = effective.get(name, "").split(",")
        require(set(exclusions) == bypass and len(exclusions) == len(bypass), "Unexpected proxy bypass")
    check_jvm_options((effective[name] for name in sorted(options) if name in effective), port, memory_limit)


def active_lines(block):
    """Only complete literal lines. No interpolation, includes or continuations."""
    require(isinstance(block, tuple) and all("\\" not in line for line in block),
            "Expected a plain literal block")
    lines = [line.strip() for line in block if line.strip() and not line.lstrip().startswith("#")]
    require(lines and all(line.isascii() for line in lines), "Missing or unsupported literal content")
    return lines


def check_squid(resources, container, memory_limit):
    """Validate the two mounted files without invoking a shell or Squid."""
    data = resources["ConfigMap", "egress-proxy-config"]["data"]
    require(data.keys() == {"allowed-domains.txt", "squid.conf"}, "Unexpected proxy configuration")
    domains = active_lines(data["allowed-domains.txt"])
    suffixes = set(domains)
    require(len(suffixes) == len(domains), "Repeated proxy domain")
    for suffix in domains:
        require(len(suffix) <= 254 and re.fullmatch(rf"\.{HOST}", suffix)
                and not suffix.rsplit(".", 1)[1].isdigit(), "Invalid proxy domain suffix")
        require(not any(suffix[pos:] in suffixes for pos in range(1, len(suffix)) if suffix[pos] == "."),
                "Overlapping proxy domain suffixes")

    # Keep the reviewed ACL names, destinations and access ordering. A later
    # deny cannot compensate for an earlier, broader allow.
    acls = {
        "metadata_ip dst 169.254.169.254/32", "link_local dst 169.254.0.0/16",
        "loopback dst 127.0.0.0/8", "loopback_v6 dst ::1/128",
        "private_rfc1918 dst 10.0.0.0/8", "private_rfc1918 dst 172.16.0.0/12",
        "private_rfc1918 dst 192.168.0.0/16", "Safe_ports port 80 443 8080 8443",
        "SSL_ports port 443 8443", "CONNECT method CONNECT",
        'allowed_domains dstdomain "/etc/squid/allowed-domains.txt"',
    }
    access = []
    settings = {}
    for line in active_lines(data["squid.conf"]):
        command, *arguments = line.split()
        value = " ".join(arguments)
        if command == "acl":
            require(not access and value in acls, "Unsupported, late or repeated proxy ACL")
            acls.remove(value)
        elif command == "http_access":
            access.append(value)
        else:
            require(command not in settings, "Repeated proxy directive")
            settings[command] = value
    require(not acls and access == [
        "deny metadata_ip", "deny link_local", "deny loopback", "deny loopback_v6",
        "deny private_rfc1918", "deny !Safe_ports", "deny CONNECT !SSL_ports",
        "allow allowed_domains", "deny all"
    ], "Incomplete or unsafe proxy access policy")

    # The route and probes have already established the expected Pod port.
    fixed = {
        "http_port": str(container["ports"][0]["containerPort"]),
        "access_log": "stdio:/dev/stdout squid", "cache_log": "/dev/stderr",
        "forwarded_for": "delete", "via": "off", "pid_filename": "/tmp/squid.pid",
    }
    timeouts = {"connect_timeout", "read_timeout", "request_timeout"}
    require(settings.keys() == fixed.keys() | timeouts | {"cache_dir", "cache_mem", "maximum_object_size"}
            and fixed.items() <= settings.items(), "Incomplete or conflicting proxy settings")
    for key in timeouts:
        require(re.fullmatch(r"[1-9][0-9]{0,8} seconds", settings[key]), "Unsupported proxy timeout")
    cache = re.fullmatch(r"ufs /var/spool/squid ([1-9][0-9]{0,8}) [1-9][0-9]{0,3} [1-9][0-9]{0,3}",
                         settings["cache_dir"])
    memory = re.fullmatch(r"([1-9][0-9]{0,8}) MB", settings["cache_mem"])
    item = re.fullmatch(r"([1-9][0-9]{0,8}) MB", settings["maximum_object_size"])
    pod = resources["Deployment", "egress-proxy"]["spec"]["template"]["spec"]
    volume, = [v for v in pod["volumes"] if v["name"] == "cache"]
    capacity = check_quantity(volume["emptyDir"]["sizeLimit"])
    require(cache and memory and item and int(memory[1]) * 1024 ** 2 < memory_limit
            and int(item[1]) <= int(cache[1]) and int(cache[1]) * 1024 ** 2 < capacity,
            "Unsupported proxy cache settings")
    return suffixes


def check_contract(resources, namespace):
    check_storage(resources)
    config = resources["ConfigMap", "app-config"]["data"]
    expected = {
        "SPRING_PROFILES_ACTIVE": "prod", "APP_SECURITY_ENABLED": "true", "APP_SECURITY_OAUTH2_ENABLED": "true",
        "SERVER_PORT": "8080", "APP_STORAGE_LOCAL_ROOT": "/data/platform",
        "SPRING_DATASOURCE_URL": f"jdbc:postgresql://postgresql.{namespace}.svc.cluster.local:5432/platform",
        "APP_REMOTE_WORKER_CALLBACK_URL": f"http://api.{namespace}.svc.cluster.local:80",
    }
    options = {"JAVA_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"}
    flags = {"EGRESS_PROXY_SMOKE_ENABLED", "EGRESS_PROXY_SMOKE_INCLUDE_IN_READINESS", "EGRESS_PROXY_JVM_ENABLED"}
    keys = expected.keys() | flags | {"SPRING_DATASOURCE_USERNAME", "SPRING_FLYWAY_ENABLED", "EGRESS_PROXY_SMOKE_URL"}
    require(config.keys() - options == keys and expected.items() <= config.items()
            and all(isinstance(value, str) for value in config.values())
            and config["SPRING_DATASOURCE_USERNAME"].strip() and config["SPRING_FLYWAY_ENABLED"] == "true"
            and all(config[k] in {"true", "false"} for k in flags), "Unexpected shared configuration")

    containers = check_routes(resources, namespace)
    domains = check_squid(resources, *containers["egress-proxy"])
    smoke = config["EGRESS_PROXY_SMOKE_URL"]
    if config["EGRESS_PROXY_SMOKE_ENABLED"] == "true" or smoke:
        url = re.fullmatch(rf"(https?)://({HOST})(?::([0-9]+))?(?:/[A-Za-z0-9._~/-]*)?", smoke)
        require(url and (not url[3] or url[3] in ({"443", "8443"} if url[1] == "https" else {"80", "8080"}))
                and any(("." + url[2]).endswith(domain) for domain in domains),
                "Smoke endpoint is outside the declared proxy policy")
    proxy_port = resources["Service", "egress-proxy"]["spec"]["ports"][0]["port"]
    secret = resources["Secret", "app-secrets"]
    require(secret["type"] == "Opaque" and "data" not in secret, "Unexpected Secret structure")
    secrets = secret["stringData"]
    key = "APP_REMOTE_WORKER_API_KEY"
    required = {key, "SPRING_DATASOURCE_PASSWORD", "APP_JWT_SECRET", "APP_SECURITY_OAUTH2_ISSUER_URI",
                "APP_SECURITY_OAUTH2_AUDIENCE", "STRIPE_WEBHOOK_SECRET", "HYPER_SWITCH_WEBHOOK_SECRET"}
    require(secrets.keys() - options == required and not secrets.keys() & config.keys()
            and all(isinstance(v, str) and v.strip() for v in secrets.values()),
            "Missing template Secret fields or ambiguous envFrom fields")
    for role, port in (("api", "8080"), ("render-worker", "8090")):
        check_autoscaler(resources, role)
        container, memory_limit = containers[role]
        require(container["envFrom"] == [{"configMapRef": {"name": "app-config"}},
                                         {"secretRef": {"name": "app-secrets"}}],
                "Unexpected ConfigMap or Secret binding")
        env = {row["name"]: row for row in container["env"]}
        require(len(env) == len(container["env"])
                and not env.keys() & (expected.keys() - {"SERVER_PORT", "SPRING_PROFILES_ACTIVE"}),
                "Duplicate environment entry or unexpected override")
        # The API inherits the shared key via envFrom. An explicit env entry
        # takes precedence and must resolve to that same required Secret key.
        # The worker also needs its explicit binding for the health contract.
        if role == "render-worker" or key in env:
            binding = {"name": "app-secrets", "key": key, "optional": False}
            row = env.pop(key, None)
            require(row == {"name": key, "valueFrom": {"secretKeyRef": binding}}
                    and row["valueFrom"]["secretKeyRef"]["optional"] is False,
                    "Unexpected worker Secret reference")
        require(not env.keys() & secrets.keys(), "Unexpected Secret override")
        for field in config.keys() | secrets.keys() | env.keys():
            require(field == key or re.sub(r"[-_.]", "", field.upper()) != key.replace("_", ""),
                    "Ambiguous worker key alias")
        check_launcher({**config, **secrets}, env, port, memory_limit, options, proxy_port)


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


def sibling(destination):
    return destination.with_name(f".{destination.name}-refresh-next")


def identity(directory):
    info = directory.stat()
    return [info.st_dev, info.st_ino]


def fingerprints(files):
    # No manifest contents or owner filenames in the journal.
    return {hashlib.sha256(os.fsencode(name)).hexdigest():
            None if data is None else hashlib.sha256(data).hexdigest()
            for name, data in files.items()}


def stamp(directory, files):
    if files is None:
        return None
    return {"identity": identity(directory), "members": fingerprints(files)}


def sync_tree(directory, files):
    for name, data in files.items():
        if data is not None:
            with (directory / name).open("rb") as staged:
                os.fsync(staged.fileno())
                require(hashlib.sha256(staged.read()).digest() == hashlib.sha256(data).digest(),
                        "Digest mismatch after copy")
    for name, data in reversed(files.items()):
        if data is None:
            fsync_directory(directory / name)
    fsync_directory(directory)


def prepare(stack, destination, previous, expected, source=None):
    candidate = sibling(destination)
    candidate.mkdir(mode=0o700)
    # This callback belongs only to preparation. It must never run after
    # candidate might name the previous set (including exception unwinding).
    stack.callback(shutil.rmtree, candidate)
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
    candidate.chmod(stat.S_IMODE(destination.stat().st_mode) if previous is not None else 0o755)
    sync_tree(candidate, files)
    if previous is not None:
        sync_tree(destination, previous)
    fsync_directory(candidate.parent)
    return {"parent": identity(candidate.parent), "old": stamp(destination, previous),
            "new": stamp(candidate, files)}


def journal_bytes(record):
    body = json.dumps(record, sort_keys=True, separators=(",", ":")).encode()
    return hashlib.sha256(body).hexdigest().encode() + b"\n" + body


def read_journal(path):
    check_path(path)
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.geteuid()
            and not info.st_mode & 0o077, "Unsafe recovery record")
    data = path.read_bytes()
    record = json.loads(data.partition(b"\n")[2])
    require(data == journal_bytes(record), "Damaged recovery record")
    return record


def begin(pending, destinations, expected, scope):
    previous = [prior(path) for path in destinations]
    require(len(previous) == 1 or previous[1] is not None, "Expected existing GitOps environment")
    for path in destinations:
        check_path(sibling(path))
        require(not sibling(path).exists(), "Unclaimed refresh directory, reconcile before retry")
    build = destinations[0]
    if not build.parent.exists():
        build.parent.mkdir(parents=True)
        fsync_directory(build.parent.parent)
    with ExitStack() as staging:
        pairs = [prepare(staging, build, previous[0], expected)]
        if len(destinations) == 2:
            pairs.append(prepare(staging, destinations[1], previous[1], expected, sibling(build)))
        record = {"scope": scope, "pairs": pairs}
        # Reserve privately and exclusively. Even a torn record must cause
        # refusal, never implicit adoption or removal of an unknown sibling.
        fd = os.open(pending, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW, 0o600)
        staging.pop_all()
        with os.fdopen(fd, "wb") as output:
            output.write(journal_bytes(record))
            output.flush()
            os.fsync(output.fileno())
        fsync_directory(ROOT)
    return record


def verify_pair(destination, pair, expected, confirmed):
    """Recognise the exact before/after pair, even when the bytes are identical."""
    require(identity(destination.parent) == pair["parent"], "Changed refresh parent")
    candidate = sibling(destination)
    check_path(candidate)
    live = prior(destination)
    current = stamp(destination, live)
    switched = current == pair["new"]
    require(switched or (not confirmed and current == pair["old"]), "Conflicting destination")
    if confirmed:
        # Cleanup itself may have been interrupted. Only an unchanged subset
        # of the old directory in its original inode is eligible for removal.
        if candidate.exists():
            old = pair["old"]
            require(old and not candidate.is_mount() and identity(candidate) == old["identity"]
                    and fingerprints(snapshot(candidate)).items() <= old["members"].items(),
                    "Changed recovery copy")
        return True
    other = prior(candidate)
    require(stamp(candidate, other) == pair["old" if switched else "new"],
            "Missing or changed recovery copy")
    previous, proposed = (other, live) if switched else (live, other)
    kept = {key: data for key, data in (previous or {}).items() if key not in MANAGED}
    require(proposed == {**expected, **kept}, "Changed refresh inputs or owner files")
    return switched


class DurabilityUnknown(OSError):
    """The directory is visible and previous bytes remain reserved."""


def publish(destination, pair, switched):
    if not switched:
        # Never fall back to remove/rename. The previous set takes the place
        # of the candidate in this same syscall, including on interruption.
        rename = ctypes.CDLL(None, use_errno=True).renameat2
        at_fdcwd = -100
        rename_noreplace, rename_exchange = 1, 2
        flags = rename_noreplace if pair["old"] is None else rename_exchange
        if rename(at_fdcwd, os.fsencode(sibling(destination)), at_fdcwd, os.fsencode(destination), flags):
            raise OSError(ctypes.get_errno(), "Atomic directory switch failed")
    # On restart an already visible exchange still needs this barrier.
    role = "build" if destination.parent.name == "k8s" else "gitops"
    try:
        fsync_directory(destination.parent)
    except OSError as error:
        raise DurabilityUnknown(f"{role} visible, durability unknown, recovery retained") from error
    print(f"{role} visible and parent sync confirmed.")


def finish(pending, confirmed, record, destinations, expected):
    pairs = record["pairs"]
    require(len(pairs) == len(destinations), "Recovery destination count changed")
    targets = list(zip(destinations, pairs))

    def verify(marker):
        check_layout(destinations[0].name)
        require(read_journal(marker) == record, "Changed recovery record")
        return [verify_pair(path, pair, expected, marker == confirmed) for path, pair in targets]

    if pending.exists():
        for index, (destination, pair) in enumerate(targets):
            states = verify(pending)
            require(states == sorted(states, reverse=True) and all(states[:index]),
                    "Unexpected switch order")
            publish(destination, pair, states[index])
        require(all(verify(pending)) and not confirmed.exists(), "Unconfirmed directory switch")
        pending.rename(confirmed)
    else:
        verify(confirmed)
        for destination in destinations:
            fsync_directory(destination.parent)
    # Only a durable confirmed record allows discarding previous bytes.
    # Retry can finish cleanup but cannot exchange a live destination here.
    fsync_directory(ROOT)
    for destination, pair in targets:
        verify(confirmed)
        candidate = sibling(destination)
        if candidate.exists():
            shutil.rmtree(candidate)
        fsync_directory(destination.parent)
    verify(confirmed)
    confirmed.unlink()
    fsync_directory(ROOT)


def refresh(mode, environment):
    require(mode in ("render", "update") and environment in NAMESPACES,
            "Expected exactly one environment (staging or production)")
    require(Path(__file__).resolve() == SCRIPT, "Symlinked script path")
    build = ROOT / "build/k8s" / environment
    gitops = ROOT / "gitops" / environment
    destinations = [build, gitops] if mode == "update" else [build]
    pending = ROOT / f".gitops-refresh-{environment}.pending"
    confirmed = pending.with_suffix(".confirmed")
    with ExitStack() as stack:
        lock = os.open(ROOT, os.O_DIRECTORY | os.O_RDONLY)
        stack.callback(os.close, lock)
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        check_layout(environment)
        expected = render(environment)
        scope = {"version": 1, "checkout": identity(ROOT), "environment": environment,
                 "mode": mode, "inputs": fingerprints(expected)}
        check_path(pending)
        check_path(confirmed)
        require(not (pending.exists() and confirmed.exists()), "Conflicting recovery records")
        if pending.exists() or confirmed.exists():
            marker = pending if pending.exists() else confirmed
            record = read_journal(marker)
            require(record["scope"] == scope, "Retry requires identical mode, environment and inputs")
            # A previous run may have failed while flushing the record itself.
            with marker.open("rb") as journal:
                os.fsync(journal.fileno())
            fsync_directory(ROOT)
        else:
            record = begin(pending, destinations, expected, scope)
        finish(pending, confirmed, record, destinations, expected)
    print(f"{environment} {mode} complete. Static inputs only.")
    print("Release blocked pending reviewed image provenance, TLS, secrets and worker runtime bindings.")


if __name__ == "__main__":
    try:
        require(len(sys.argv) == 3, "Expected one environment")
        refresh(*sys.argv[1:])
    except (ValueError, OSError, KeyError, TypeError, AttributeError, RuntimeError, subprocess.CalledProcessError) as exc:
        # Do not log input values, file contents or private absolute paths.
        message = str(exc) if type(exc) in (ValueError, DurabilityUnknown) else type(exc).__name__
        sys.exit("Manifest refresh failed: " + message)
