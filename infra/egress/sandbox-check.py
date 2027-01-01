"""Private VM comparison only. Invoke after the supervisor has isolated each service."""
import os
from pathlib import Path
import re
import socket
import stat
import sys

KEY = Path("/input/key")
OUTPUTS = tuple(Path("/tmp/worker-slots", str(n), ".sandbox-output") for n in range(2))
JAVA = "/opt/java/openjdk/bin/java"


def inputs(role):
    if role not in ("api", "sandbox-worker"):
        raise ValueError("unsupported role")
    uid = 10001 if role == "api" else 10003
    if os.getuid() != uid or os.getgid() != uid or {n for _, n in socket.if_nameindex()} != {"lo"}:
        raise ValueError("private identity and network required")
    status = dict(line.split(":", 1) for line in Path("/proc/self/status").read_text().splitlines())
    if any(int(status[name].strip(), 16) != value for name, value in
           (("NoNewPrivs", 1), ("Seccomp", 2), ("CapEff", 0), ("CapPrm", 0))):
        raise ValueError("service confinement required")
    info = KEY.lstat()
    if (not stat.S_ISREG(info.st_mode) or KEY.resolve() != KEY or info.st_uid != uid
            or stat.S_IMODE(info.st_mode) != 0o400 or info.st_nlink != 1 or info.st_size > 256
            or not os.statvfs(KEY).f_flag & os.ST_RDONLY
            or not re.fullmatch(rb"[A-Za-z0-9_-]{43,128}", KEY.read_bytes())):
        raise ValueError("private role input required")
    if role == "api":
        if any(p.exists() for p in OUTPUTS):
            raise ValueError("worker outputs exposed")
        return ["-Dplatform.runtime.role=API", "-Dapp.sandbox.enabled=true",
                "-Dapp.sandbox.allow-in-process-eval=false", "-Dapp.sandbox.execution-mode=external",
                "-Dapp.sandbox.allowed-languages=python", "-Dapp.sandbox.worker.base-url=http://127.0.0.1:8091",
                "-Dapp.sandbox.worker.api-key-file=" + str(KEY)]
    # MountedJobOutputs additionally checks tmpfs type and slot identity on every lease.
    devices = {os.stat("/tmp").st_dev}
    for path in OUTPUTS:
        volume = os.statvfs(path)
        meta = path.lstat()
        if (path.resolve() != path or not path.is_dir() or meta.st_uid != uid
                or stat.S_IMODE(meta.st_mode) != 0o700 or meta.st_dev in devices
                or volume.f_bavail != volume.f_blocks or volume.f_blocks * volume.f_frsize != 2 * 1024 * 1024
                or any(path.iterdir())):
            raise ValueError("independent empty private output mounts required")
        devices.add(meta.st_dev)
    return ["-Dserver.address=127.0.0.1", "-Dserver.port=8091", "-Dsandbox.worker.mounted-job-outputs=true",
            "-Dsandbox.worker.api-key-file=" + str(KEY)]


def service_environment(role, supplied):
    # The supervisor starts each service with an empty environment. Rebuild it
    # here too, so an accidental inherited setting cannot change Java startup.
    fixed = {"PATH": "/opt/java/openjdk/bin:/usr/bin:/bin", "HOME": "/tmp", "LANG": "C.UTF-8"}
    allowed = set()
    if role == "sandbox-worker":
        fixed.update(SANDBOX_WORKER_MAX_EXECUTION_SECONDS="5", SANDBOX_WORKER_MAX_OUTPUT_BYTES="1048576")
    elif role == "api":
        allowed = {"SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_PASSWORD", "APP_JWT_SECRET",
                   "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI", "APP_SECURITY_OAUTH2_AUDIENCE",
                   "APP_STORAGE_LOCAL_ROOT", "TEMPORAL_TARGET", "TEMPORAL_NAMESPACE"}
        fixed.update(SPRING_DATASOURCE_USERNAME="mp_api", PLATFORM_ENV="integration",
                     SPRING_PROFILES_ACTIVE="pg18-integration,temporal", APP_SECURITY_OAUTH2_ENABLED="true",
                     APP_AI_OPENAI_ENABLED="false", PLATFORM_PAYMENT_STRIPE_ENABLED="false")
        if any(not supplied.get(key) for key in allowed):
            raise ValueError("incomplete API configuration")
    else:
        raise ValueError("unsupported role")
    for key, value in supplied.items():
        if key in {"PWD", "SHLVL", "_"}:
            continue
        if key not in allowed and fixed.get(key) != value:
            raise ValueError("unexpected startup input")
    return {**fixed, **{key: supplied[key] for key in allowed}}


if __name__ == "__main__":
    try:
        role, = sys.argv[1:]
        args = inputs(role)
        os.execve(JAVA, [JAVA, *args, "-jar", "/app/app.jar"], service_environment(role, os.environ))
    except (ValueError, KeyError, OSError):
        sys.exit("Private sandbox comparison refused")
