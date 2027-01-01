"""Check committed runtime inputs without contacting an engine or starting services."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import sys
from urllib.parse import urlsplit

import yaml


class Invalid(ValueError):
    pass


def require(value, message):
    if not value:
        raise Invalid(message)


class Loader(yaml.SafeLoader):
    def construct_mapping(self, node, deep=False):
        # Detect ambiguous keys before expanding the explicit shared defaults.
        keys = [k.value for k, _ in node.value]
        require(len(keys) == len(set(keys)), "repeated configuration key")
        return super().construct_mapping(node, deep)


def contents(root, name):
    p = root / name
    require(p.resolve() == p and p.is_file() and p.stat().st_size, "missing or unsafe " + name)
    return p.read_bytes().decode("utf-8")


def config(root, name):
    obj = yaml.load(contents(root, name), Loader=Loader)
    require(isinstance(obj, dict) and obj, "empty configuration")
    return obj


def domains(text, strict):
    suffixes = []
    for line in text.splitlines():
        item = line.split("#")[0].strip().lower()
        if not item:
            continue
        require(re.fullmatch(r"\.?([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}", item),
                "invalid allowlist domain")
        require(not item.endswith((".local", ".internal", ".localhost")), "internal proxy destination")
        name = item.lstrip(".")
        require(not any(name == d.lstrip(".") or name.endswith(d) and d.startswith(".")
                        or item.startswith(".") and d.endswith(item) for d in suffixes), "overlapping domains")
        suffixes.append(item)
    require(suffixes, "empty allowlist")
    if any(x.lstrip(".") == "example.com" or x.endswith(".example.com") for x in suffixes):
        require(not strict, "replace example domains")
        print("WARN sample domains require replacement before use")
    return suffixes


def smoke(env, allowed, strict):
    flag = env.get("EGRESS_PROXY_SMOKE_ENABLED", "false")
    require(flag in ("true", "false"), "invalid smoke setting")
    if flag == "false":
        require(not strict, "strict smoke requires an enabled probe")
        print("WARN smoke disabled")
        return
    raw = env.get("EGRESS_PROXY_SMOKE_URL", "")
    url = urlsplit(raw)
    require(raw.isascii() and not any(ch.isspace() for ch in raw) and "\\" not in raw
            and url.scheme == "https" and url.port in (None, 443, 8443)
            and url.username is None and not url.query and not url.fragment, "unsafe smoke URL")
    host = url.hostname or ""
    require(re.fullmatch(r"[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]+", host) and
            any(host == s.lstrip(".") or s.startswith(".") and host.endswith(s) for s in allowed),
            "unapproved smoke host")


def render_startup(service, overlay, recipe, launcher):
    """Only the reviewed development target may start the paired worker."""
    runtime = "/opt/media-platform/ffmpeg-v2"
    require(set(service) == {"build", "ports", "volumes", "environment", "healthcheck"} and
            service["build"] == {"context": ".", "dockerfile": "remote-render-worker/Dockerfile",
                                 "target": "development"}, "unreviewed render worker recipe")
    require(service["volumes"] == [dict(type="bind", source=runtime, target=runtime, read_only=True,
                                        bind={"create_host_path": False})], "unsafe render worker runtime mount")
    require(set(overlay) == {"networks", "environment", "cap_drop", "read_only", "security_opt",
                             "pids_limit", "tmpfs", "deploy"} and
            overlay["tmpfs"] == ["/tmp:rw,nosuid,nodev,size=256m"], "render isolation override")
    env = service["environment"]
    require(env["APP_REMOTE_WORKER_RUNTIME_KIND"] == "EPHEMERAL_TASK" and
            env["APP_REMOTE_WORKER_RUNTIME_ID"] == "local-transcode" and
            env["APP_REMOTE_WORKER_PHYSICAL_HOST_ID"] == "local-cpu", "unexpected render worker identity")
    for key in ("APP_REMOTE_WORKER_API_KEY", "APP_REMOTE_WORKER_INCARNATION_ID"):
        require(isinstance(env[key], str) and
                re.fullmatch(r"\$\{" + key + r":\?[^}$]+\}", env[key]), "missing required worker identity")
    require(service["healthcheck"]["test"] == ["CMD", "sh", "/app/healthcheck.sh"] and
            "disable" not in service["healthcheck"], "worker health check bypass")
    require(hashlib.sha256(launcher.encode()).hexdigest() ==
            "4c1805613e73028cc2e6c77fba4ed228abd9fe23aa558e8caa1a4769c5db0c21", "review changed render worker health and startup script")
    # Bind the runtime stages, including inherited USER, the plugin, the
    # checksum manifest and the sole authenticated start/health entry point.
    require(hashlib.sha256(recipe.encode()).hexdigest() ==
            "7dbbb6ebd2ecb24f3554413fa1071b6a5c72fd869d1ab92912dbd01eabe503f3", "review changed render worker launch recipe")


def validate(root, env, strict=False):
    app = "platform-app/src/main/resources/"
    production = config(root, app + "application-prod.yml")
    sec = production["app"]["security"]
    require(sec["enabled"] is True and sec["dev-auth-endpoint"] is False and
            sec["oidc-dev-bootstrap"]["enabled"] is False and sec["jwt"]["secret-key"] == "${APP_JWT_SECRET}"
            and sec["oauth2"]["legacy-hmac-jwt-enabled"] is False, "production auth")
    require(production["app"]["sandbox"]["allow-in-process-eval"] is False and
            production["app"]["sandbox"]["execution-mode"] == "disabled" and
            production["platform"]["runtime"]["production-checks-enabled"] is True and
            production["spring"]["datasource"]["password"] == "${SPRING_DATASOURCE_PASSWORD}",
            "unsafe production defaults")
    proxy = config(root, app + "application.yml")["egress"]["proxy"]
    require(proxy["jvm"]["host"] == "${EGRESS_PROXY_JVM_HOST:egress-proxy}" and
            proxy["jvm"]["port"] == "${EGRESS_PROXY_JVM_PORT:3128}" and
            proxy["smoke"]["url"] == "${EGRESS_PROXY_SMOKE_URL:}", "inconsistent proxy defaults")
    require(production["app"]["sandbox"]["enabled"] is False, "sandbox enabled by default")
    require(hashlib.sha256(contents(root, "infra/egress/sandbox-check.py").encode()).hexdigest() ==
            "e6c37ee2e998ae8372bc278901867846ce5a32bf29a489242c4f970e92be24bb", "review private sandbox comparison launcher")
    renderer = config(root, "remote-render-worker/src/main/resources/application.yml")
    require(renderer["server"] == {"port": 8090} and
            not any(key.lower().startswith("server.") for key in renderer),
            "render worker must listen on 8090")
    compose = config(root, "docker-compose.dev.yml")
    base = compose["services"]
    overlay = config(root, "infra/egress/compose.yml")
    require(set(compose) == {"services", "volumes"} and
            set(overlay) == {"x-restricted", "x-egress", "services", "networks"},
            "unreviewed Compose input")
    services = overlay["services"]
    networks = {"db": ["database"], "migrate": ["database"], "object-storage": ["objects"],
                "app": ["database", "api-proxy"], "render-worker": ["render-proxy"],
                "sandbox-worker": ["sandbox"], "egress-proxy": ["api-proxy", "render-proxy", "outbound"]}
    require(set(base) == set(networks) - {"egress-proxy"} and set(services) == set(networks)
            and overlay["networks"] == {n: {"internal": True} for ns in networks.values() for n in ns},
            "unexpected service or external network")
    # Ordinary Compose must not inherit the VM comparison's role inputs or trigger its self-check.
    for layer in (base, services):
        for spec in layer.values():
            require(not any("SANDBOX" in key.upper() for key in spec.get("environment", {})
                            if key not in {"SANDBOX_WORKER_MAX_EXECUTION_SECONDS", "SANDBOX_WORKER_MAX_OUTPUT_BYTES"})
                    and not {"secrets", "configs"} & spec.keys(), "private sandbox input in ordinary service")
    for role, nets in networks.items():
        s = services[role]
        require(s["networks"] == nets and "networks" not in base.get(role, {}), "incorrect peer network")
        for layer in (base.get(role, {}), s):
            require(not {"privileged", "cap_add", "network_mode", "devices", "extra_hosts",
                         "env_file", "extends", "external_links", "dns", "pid", "ipc"} & layer.keys(),
                    "unreviewed runtime override")
        if role in ("db", "migrate", "object-storage"):
            continue
        require(s["read_only"] is True and s["cap_drop"] == ["ALL"] and
                s["security_opt"] == ["no-new-privileges"] and s["tmpfs"] and
                0 < s["pids_limit"] == s["deploy"]["resources"]["limits"]["pids"] <= 256 and "ports" not in s, "missing containment")
        require(set(s["deploy"]) == {"resources"} and
                set(s["deploy"]["resources"]) == {"reservations", "limits"}, "unexpected deploy override")
        for key in ("reservations", "limits"):
            budget = s["deploy"]["resources"][key]
            require(float(budget["cpus"]) > 0 and re.fullmatch("[1-9][0-9]*[MG]", budget["memory"]),
                    "missing resource limits")
    for role, recipe, user, port in (("app", "Dockerfile", "spring:spring", 8080),
                                     ("render-worker", "remote-render-worker/Dockerfile", "worker", 8090),
                                     ("sandbox-worker", "sandbox-worker/Dockerfile", "sandbox:sandbox", 8091)):
        b = base[role]
        recipe_text = contents(root, recipe)
        require(b["build"]["dockerfile"] == recipe and b["build"]["context"] == "." and
                re.findall(r"^USER\s+(\S+)", recipe_text, re.M)[-1] == user and
                b["ports"] == [f"127.0.0.1:{port}:{port}"] and b["healthcheck"]["test"] and
                not {"build", "image", "user", "entrypoint", "command", "volumes"} & services[role].keys(),
                "unsafe runtime recipe or endpoint")
        if role == "render-worker":
            render_startup(b, services[role], recipe_text,
                           contents(root, "remote-render-worker/healthcheck.sh"))
            keys = {"APP_REMOTE_WORKER_" + key for key in
                    ("API_KEY", "RUNTIME_KIND", "RUNTIME_ID", "PHYSICAL_HOST_ID", "INCARNATION_ID")}
            proxies = {"HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY"}
            require(set(b["environment"]) == keys
                    and set(services[role]["environment"]) == proxies | {k.lower() for k in proxies},
                    "unreviewed render worker startup override")
        settings = {**b["environment"], **services[role].get("environment", {})}
        require(not any("proxy" in str(v).lower() for k, v in settings.items()
                        if k in {"JAVA_TOOL_OPTIONS", "JAVA_OPTS", "_JAVA_OPTIONS"}), "JVM proxy override")
        if role == "sandbox-worker":
            require(set(b) == {"build", "ports", "environment", "healthcheck"}
                    and b["build"] == {"context": ".", "dockerfile": "sandbox-worker/Dockerfile"}
                    and b["environment"] == {"SANDBOX_WORKER_MAX_EXECUTION_SECONDS": "5",
                                             "SANDBOX_WORKER_MAX_OUTPUT_BYTES": "1048576"}
                    and set(services[role]) == {"networks", "cap_drop", "read_only", "security_opt",
                                               "pids_limit", "tmpfs", "deploy"}
                    and services[role]["tmpfs"] == ["/tmp:rw,nosuid,nodev,size=256m"],
                    "unexpected sandbox startup or mount override")
        else:
            for var in ("HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY"):
                expected = ("localhost,127.0.0.1,app,db,object-storage,render-worker,sandbox-worker,egress-proxy"
                            if var == "NO_PROXY" else "http://egress-proxy:3128")
                require(settings[var] == settings[var.lower()] == expected, "wrong proxy")
    opts = services["app"]["environment"]
    for name, expected in {"JVM_ENABLED": "true", "JVM_HOST": "egress-proxy", "JVM_PORT": "3128",
                           "SMOKE_ENABLED": "${EGRESS_PROXY_SMOKE_ENABLED:-false}",
                           "SMOKE_INCLUDE_IN_READINESS": "${EGRESS_PROXY_SMOKE_ENABLED:-false}",
                           "SMOKE_URL": "${EGRESS_PROXY_SMOKE_URL:-}"}.items():
        require(opts["EGRESS_PROXY_" + name] == expected, "probe configuration")
    squid = services["egress-proxy"]
    require(squid["image"] == "ubuntu/squid:6.6-22.04_stable" and squid["user"] == "13:13" and
            squid["entrypoint"] == ["/bin/sh", "-c"] and
            squid["command"] == ["/usr/sbin/squid -Nz -f /etc/squid/squid.conf && "
                                 "exec /usr/sbin/squid -N -f /etc/squid/squid.conf"] and
            squid["tmpfs"] == ["/tmp:rw,nosuid,nodev,size=16m",
                               "/var/spool/squid:rw,nosuid,nodev,size=160m,uid=13,gid=13",
                               "/var/log/squid:rw,nosuid,nodev,size=32m,uid=13,gid=13",
                               "/run/squid:rw,nosuid,nodev,size=4m,uid=13,gid=13"] and
            squid["healthcheck"]["test"] == ["CMD", "/usr/sbin/squid", "-k", "check", "-f", "/etc/squid/squid.conf"]
            and "environment" not in squid, "unapproved proxy")
    require(squid["volumes"] == [dict(type="bind", source="./infra/egress/" + n, target="/etc/squid/" + n,
                                      read_only=True, bind={"create_host_path": False})
                                  for n in ("squid.conf", "allowed-domains.txt")], "proxy policy mounts")
    policy = contents(root, "infra/egress/squid.conf")
    require(hashlib.sha256(policy.encode()).hexdigest() ==
            "4f836341039e4295041011afaab63e48a804d78e399f21319037a3c47c97f5d6", "review changed Squid ACL")
    smoke(env, domains(contents(root, "infra/egress/allowed-domains.txt"), strict), strict)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--strict", action="store_true")
    args = parser.parse_args()
    try:
        validate(Path(__file__).resolve().parents[1], os.environ, args.strict)
    except (OSError, KeyError, IndexError, ValueError, AttributeError, TypeError, yaml.YAMLError) as exc:
        print("Readiness failed", str(exc) if isinstance(exc, Invalid) else type(exc).__name__, file=sys.stderr)
        sys.exit(1)
    print("Static configuration checked. Runtime controls and image identities require separate verification.")
