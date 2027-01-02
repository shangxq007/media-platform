"""Run the Artifact isolation class through the existing controlled PG18 launcher."""

import json
import os
import re
import runpy
import secrets
import subprocess
import sys
import time
from pathlib import Path

if not __debug__ or os.geteuid() == 0:
    raise RuntimeError("PG verification requires non-root Python with checks enabled")
source = Path(__file__).resolve().parents[2]
root, cpfile, build, deps = map(lambda s: Path(s).resolve(), sys.argv[1:5])
assert not root.exists() and not root.is_relative_to(source)
java_home = Path("/usr/bin/java").resolve().parents[1]
assert java_home == Path(os.environ["JAVA_HOME"]).resolve()
target = "com.example.platform.artifact.api.CrossProjectIsolationTest"
os.umask(0o077)
run = "isolation-" + secrets.token_hex(7)
volume = "mp-f2-" + run
label = "media-platform.f8-run"
runpy.run_path(str(source / "scripts/dev/storage_guard.py"))["check"]([Path(sys.argv[1])])
root.mkdir(mode=0o700)
for folder in ["03-build", "04-tests", "07-runtime/private-correction", "home", "runtime"]:
    (root / folder).mkdir(mode=0o700, parents=True)
priv = root / "07-runtime/private-correction"
cp = [Path(i).resolve() for i in cpfile.read_text().strip().split(":") if Path(i).exists()]
assert cp and all(p.is_relative_to(build) or p.is_relative_to(deps) or p.is_relative_to(source) for p in cp)
(root / "03-build/platform-app-test-classpath.txt").write_text(":".join(map(str, cp)))
conf = root / "containers.conf"
conf.write_text('[engine]\ncgroup_manager="cgroupfs"\nevents_logger="file"\n')
env = {
    "PATH": "/usr/bin:/bin",
    "LANG": "C.UTF-8",
    "HOME": str(root / "home"),
    "XDG_RUNTIME_DIR": str(root / "runtime"),
    "CONTAINERS_CONF": str(conf),
}
B = [
    "/usr/bin/podman",
    "--root",
    str(root / "vfs"),
    "--runroot",
    str(root / "runroot"),
    "--storage-driver",
    "vfs",
    "--cgroup-manager",
    "cgroupfs",
]


def command(name, args, environment=env, input=None, timeout=180):
    p = subprocess.run(args, env=environment, input=input, capture_output=True, text=True, timeout=timeout)
    if p.returncode:
        # Never echo the SQL input, passwords or child environment.
        raise RuntimeError(name + " exit " + str(p.returncode))
    return p.stdout.strip()


def owned(cid):
    v = json.loads(command("inspect", B + ["container", "inspect", cid]))[0]
    assert v["Id"] == cid and v["Config"]["Labels"][label] == run and v["HostConfig"]["NetworkMode"] == "none"
    return v


def ready(cid):
    for _ in range(120):
        if (
            subprocess.run(
                B
                + [
                    "exec",
                    "--user",
                    "postgres",
                    cid,
                    "pg_isready",
                    "-h",
                    "127.0.0.1",
                    "-U",
                    "mp_owner",
                    "-d",
                    "mp_f8",
                ],
                env=env,
                capture_output=True,
            ).returncode
            == 0
        ):
            return
        time.sleep(0.25)
    raise RuntimeError("PG readiness")


image = "docker.io/library/postgres:18"
iid = cid = None
vol = False
sys.path.insert(0, str(source / "scripts/dev/_local_validation"))
sys.path.insert(0, str(source / "scripts/testinfra"))
from controlled_launch import birth
from local_runtime import sandbox_prefix
from postgres_suite import run_postgres_suite

try:
    if len(sys.argv) == 6:
        command("load-pg", B + ["load", "--input", sys.argv[5]], timeout=600)
    else:
        command("pull-pg", B + ["pull", image], timeout=600)
    iid = command("image", B + ["image", "inspect", "--format", "{{.Id}}", image])
    assert re.fullmatch("[0-9a-f]{64}", iid)
    print("PostgreSQL image", iid, flush=True)
    pf = priv / "postgres-password"
    pf.write_text(secrets.token_urlsafe(32))
    assert command("volume", B + ["volume", "create", "--label", label + "=" + run, volume]) == volume
    vol = True
    cid = command(
        "start",
        ["taskset", "--cpu-list", ",".join(map(str, sorted(os.sched_getaffinity(0))[:2]))]
        + B
        + [
            "run",
            "-d",
            "--pull=never",
            "--name",
            run,
            "--label",
            label + "=" + run,
            "--network=none",
            "--shm-size=256m",
            "--pids-limit=128",
            "--ulimit=nofile=1024:1024",
            "--ulimit=core=0:0",
            "--volume",
            volume + ":/var/lib/postgresql",
            "--volume",
            str(pf) + ":/run/secrets/password:ro,Z",
            "--env",
            "POSTGRES_PASSWORD_FILE=/run/secrets/password",
            "--env",
            "POSTGRES_USER=mp_owner",
            "--env",
            "POSTGRES_DB=mp_f8",
            image,
            "postgres",
            "-c",
            "shared_buffers=64MB",
            "-c",
            "work_mem=4MB",
            "-c",
            "max_connections=100",
            "-c",
            "temp_file_limit=256MB",
            "-c",
            "statement_timeout=180s",
        ],
    )
    owned(cid)
    ready(cid)
    (priv / "server.ext").write_text(
        "subjectAltName=IP:127.0.0.1,DNS:localhost\nextendedKeyUsage=serverAuth\n"
    )
    for name, cmd in [
        (
            "ca",
            [
                "openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-days",
                "2",
                "-subj",
                "/CN=Synthetic Local Validation CA",
                "-keyout",
                priv / "ca.key",
                "-out",
                priv / "ca.crt",
            ],
        ),
        (
            "csr",
            [
                "openssl",
                "req",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-subj",
                "/CN=localhost",
                "-keyout",
                priv / "server.key",
                "-out",
                priv / "server.csr",
            ],
        ),
        (
            "sign",
            [
                "openssl",
                "x509",
                "-req",
                "-in",
                priv / "server.csr",
                "-CA",
                priv / "ca.crt",
                "-CAkey",
                priv / "ca.key",
                "-CAcreateserial",
                "-days",
                "2",
                "-extfile",
                priv / "server.ext",
                "-out",
                priv / "server.crt",
            ],
        ),
    ]:
        command(name, cmd)
    for name in ["server.key", "server.crt"]:
        command("copy-" + name, B + ["cp", priv / name, cid + ":/var/lib/postgresql/" + name])
    command(
        "cert-owner",
        B
        + [
            "exec",
            "--user",
            "root",
            cid,
            "chown",
            "postgres:postgres",
            "/var/lib/postgresql/server.key",
            "/var/lib/postgresql/server.crt",
        ],
    )
    admin = B + [
        "exec",
        "-i",
        "--user",
        "postgres",
        cid,
        "psql",
        "-X",
        "-v",
        "ON_ERROR_STOP=1",
        "-U",
        "mp_owner",
        "-d",
        "mp_f8",
    ]
    command(
        "configure",
        admin,
        input="ALTER SYSTEM SET ssl='on';\nALTER SYSTEM SET ssl_cert_file='/var/lib/postgresql/server.crt';\nALTER SYSTEM SET ssl_key_file='/var/lib/postgresql/server.key';",
    )
    command("restart", B + ["restart", cid])
    ready(cid)
    d = owned(cid)
    pid = d["State"]["Pid"]
    version = command("version", admin + ["-At"], input="SHOW server_version_num;")
    assert int(version) // 10000 == 18
    print("Isolated PostgreSQL", version, flush=True)
    binding = dict(
        container_id=cid,
        identity=birth(pid),
        network_namespace=os.readlink("/proc/" + str(pid) + "/ns/net"),
        user_namespace=os.readlink("/proc/" + str(pid) + "/ns/user"),
        ca=str(priv / "ca.crt"),
        source=str(source),
        runtime_dirs=[str(build), str(deps)],
        scratch=str(root / "04-tests"),
        launch="local-validation",
        run="canon",
        attempt="a2",
    )
    assert binding["network_namespace"] != os.readlink("/proc/self/ns/net")
    if not java_home.is_relative_to("/usr"):
        binding["runtime_dirs"].append(str(java_home))
    import hashlib
    import runpy
    view = runpy.run_path(str(source / "scripts/dev/_local_validation/service_images.py"))
    _, source_id = view["source_view"](source, source)
    with (root / "03-build/source-identity.json").open("x") as receipt:
        json.dump(dict(owner="artifact-isolation", sha256=source_id,
                       inputs=hashlib.sha256(json.dumps(binding["runtime_dirs"]).encode()).hexdigest()), receipt)
    # Same mounts, identities and namespaces as the test. No database
    # credential or launch descriptor is issued to the version probe.
    probe_binding = priv / "probe.json"
    probe_binding.write_text(json.dumps(binding))
    probe = subprocess.run(
        sandbox_prefix(probe_binding) + ["/usr/bin/java", "-version"],
        env=env, capture_output=True, timeout=20, text=True,
    )
    if probe.returncode or 'version "25.' not in probe.stderr:
        for line in probe.stderr.splitlines():
            if line.startswith(("bwrap:", "nsenter:", "Error:")):
                print(re.sub(r"/(?:oldroot/|newroot/)?(?:home|opt|tmp)/[^ :]+", "[path]", line)[:300])
        raise RuntimeError("Controlled Java 25 preflight failed")
    print("Controlled Java 25 preflight passed", flush=True)
    command(
        "grant-recipient",
        admin,
        input="CREATE ROLE mp_combined NOLOGIN; CREATE ROLE mp_worker NOLOGIN; CREATE ROLE mp_readonly NOLOGIN; CREATE ROLE mp_api NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;",
    )
    try:
        passed = run_postgres_suite(root, source, binding, admin, env, command, [target])
    except RuntimeError:
        # Preserve the rejection. Report only controller fields and fixed
        # diagnostics, never the child streams, command line or binding.
        for result in (root / "04-tests/pg18").glob("s*/result.json"):
            evidence = json.loads(result.read_text())
            print("PG18", {k: evidence.get(k) for k in
                  ("state", "executor_closed", "source_unchanged", "error_type")}, flush=True)
            print("PG18 lifecycle", sorted({row[0] for row in evidence["trace"]}), flush=True)
            markers = ("bwrap:", "nsenter:", "Operation not permitted", "Permission denied",
                       "No such file or directory", "CONTROLLED_READY", "CONTROLLED_REJECT",
                       "Could not find or load main class", "Error occurred during initialization",
                       "os,container", "EXECUTOR_FAILURE", "UnsupportedClassVersionError",
                       "user namespace", "network namespace", "mount", "setns", "unshare",
                       "Failed to", "CREDENTIAL_DESCRIPTOR", "FileNotFoundException", "pidfd",
                       "CREDENTIAL_FRAME_MISSING", "SecurityException", "Exception in thread")
            for name in ("stdout.log", "stderr.log"):
                log = result.parent / name
                if log.is_file():
                    text = log.read_text()
                    print("PG18", name, [m for m in markers if m in text], flush=True)
        raise
    (out,) = (root / "04-tests/pg18").glob("s*/stdout.log")
    stdout = out.read_text()
    for line in stdout.splitlines():
        if line.startswith(("PG18_SUITE_SHARD ", "CONTROLLED_TEST ")) or re.fullmatch(
            r"\[\s+\d+ tests \w+\s+\]", line
        ):
            print(line)
    if (
        not passed
        or not re.search(r"\[\s*0 tests skipped\s*\]", stdout)
        or not re.search(r"\[\s*0 tests aborted\s*\]", stdout)
        or not re.search(r"\[\s*5 tests successful\s*\]", stdout)
        or not re.search(r"\[\s*0 tests failed\s*\]", stdout)
        or len(set(re.findall(r"^CONTROLLED_TEST .* SUCCESSFUL$", stdout, re.M))) != 5
    ):
        raise RuntimeError("Incomplete Artifact isolation suite")
finally:
    if cid:
        if owned(cid)["State"]["Running"]:
            command("stop", B + ["stop", "--time=30", cid])
        assert not owned(cid)["State"]["Running"]
        command("remove", B + ["rm", cid])
    if vol:
        v = json.loads(command("volume-inspect", B + ["volume", "inspect", volume]))[0]
        assert v["Name"] == volume and v["Labels"][label] == run
        command("volume-remove", B + ["volume", "rm", volume])
    if iid:
        assert command("image-check", B + ["image", "inspect", "--format", "{{.Id}}", image]) == iid
        command("image-remove", B + ["image", "rm", image])
    assert (
        not command("containers-empty", B + ["ps", "-aq"])
        and not command("volumes-empty", B + ["volume", "ls", "-q"])
        and not command("images-empty", B + ["images", "-aq"])
    )
    for item in [priv / "postgres-password", priv / "server.key", priv / "ca.key"]:
        item.unlink(missing_ok=True)
    # Release the rootless pause only in this new, verified-empty private store.
    command("close-private-namespace", B + ["system", "migrate"])
