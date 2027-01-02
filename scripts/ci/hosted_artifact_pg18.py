"""Only the single-use Foundation PG18 job can request this admission."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import urllib.request

REPO = "shangxq007/media-platform"
BRANCH = "task/g-infra-governance-r1"
REF = "refs/heads/" + BRANCH
WORKFLOW = ".github/workflows/architecture-drift.yml"
TEMP = Path("/home/runner/work/_temp")
SOURCE = Path("/home/runner/work/media-platform/media-platform")
RUN = "Run CrossProjectIsolationTest on controlled PG18"
DEPS = Path("/home/runner/.gradle/caches/modules-2/files-2.1")
JDK = Path("/usr/lib/jvm/ci-temurin-25")


def require(ok):
    if not ok:
        raise RuntimeError("unverified hosted PG18 invocation")


def worker_parent():
    # Bind the workflow context to an actual runner process, independently of flags.
    pid = os.getppid()
    for _ in range(6):
        if pid <= 1:
            break
        proc = Path("/proc") / str(pid)
        exe = (proc / "exe").resolve(strict=True)
        if exe.name == "Runner.Worker" and exe.parent.name == "bin":
            return proc.stat().st_uid == os.getuid() and exe.is_file()
        pid = int((proc / "stat").read_text().rsplit(")", 1)[1].split()[1])
    return False


def context(env, event, head, worker):
    expected = dict(GITHUB_ACTIONS="true", GITHUB_REPOSITORY=REPO,
                    GITHUB_REPOSITORY_ID="1233639431", GITHUB_EVENT_NAME="push",
                    GITHUB_JOB="authorization-guards", GITHUB_REF=REF,
                    GITHUB_WORKFLOW_REF=f"{REPO}/{WORKFLOW}@{REF}",
                    GITHUB_SHA=head, GITHUB_WORKFLOW_SHA=head,
                    GITHUB_RUN_ATTEMPT="1", RUNNER_OS="Linux", RUNNER_ARCH="X64",
                    RUNNER_ENVIRONMENT="github-hosted", RUNNER_TEMP=str(TEMP),
                    GITHUB_WORKSPACE=str(SOURCE), JAVA_HOME=str(JDK))
    require(worker and all(env.get(k) == v for k, v in expected.items()))
    require(re.fullmatch("[1-9][0-9]*", env["GITHUB_RUN_ID"]))
    require(event["repository"]["id"] == 1233639431 and event["ref"] == REF
            and not event["forced"] and not event["created"] and not event["deleted"]
            and event["after"] == head and re.fullmatch("[a-f0-9]{40}", head)
            and event["before"] == "3e01aa4b21793221fe6ba9f371c0dea406c11a6a")


def active_job(jobs, env):
    require(len(jobs["jobs"]) == jobs["total_count"])
    matches = [j for j in jobs["jobs"] if j["name"] == "authorization-guards"]
    require(len(matches) == 1)
    job = matches[0]
    require(job["run_id"] == int(env["GITHUB_RUN_ID"])
            and job["head_sha"] == env["GITHUB_SHA"] and job["head_branch"] == BRANCH
            and job["workflow_name"] == "Foundation Verification"
            and job["status"] == "in_progress" and job["labels"] == ["ubuntu-24.04"]
            and job["runner_name"] == env["RUNNER_NAME"]
            and job["runner_group_name"] == "GitHub Actions" and job["runner_group_id"] == 0
            and job["runner_id"] > 0)
    require(any(s["name"] == RUN and s["status"] == "in_progress" for s in job["steps"]))
    return job["id"]


def verified_job():
    env = os.environ
    require(os.getuid() == os.geteuid() != 0 and sys.flags.isolated and __debug__)
    require(Path.cwd() == SOURCE == Path(__file__).resolve().parents[2]
            and Path.home() == Path("/home/runner") and "MP_STORAGE_STATE" not in env)
    require(TEMP.resolve(strict=True) == TEMP and TEMP.stat().st_uid == os.getuid())
    event_path = TEMP / "_github_workflow/event.json"
    require(Path(env["GITHUB_EVENT_PATH"]) == event_path == event_path.resolve(strict=True))
    head = subprocess.check_output(["/usr/bin/git", "rev-parse", "HEAD"], text=True).strip()
    context(env, json.loads(event_path.read_bytes()), head, worker_parent())
    subprocess.run(["/usr/bin/git", "diff", "--quiet", "HEAD", "--",
                    "scripts", WORKFLOW], check=True)
    # Public control-plane readback. No token, proxy or cross-origin redirect.
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args):
            return None

    url = (f"https://api.github.com/repos/{REPO}/actions/runs/{env['GITHUB_RUN_ID']}"
           "/attempts/1/jobs?per_page=100")
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    with client.open(urllib.request.Request(url, headers={"Cache-Control": "no-cache"}),
                     timeout=15) as response:
        return active_job(json.load(response), env)


def check_runroot(database):
    # Podman 4.9.3 rejects a --runroot longer than 50 bytes before opening the store.
    if len(os.fsencode(database / "runroot")) > 50:
        raise RuntimeError("hosted Podman runroot exceeds 50 bytes")


def prepare():
    job = verified_job()
    state, work = TEMP / "artifact-pg-state", TEMP / "g"
    database = work / "p"
    check_runroot(database)
    cp, build = TEMP / "artifact-classpath", TEMP / "artifact-build"
    deps = DEPS
    require(cp.is_file() and build.is_dir() and deps.is_dir()
            and all(p.resolve(strict=True) == p for p in (cp, build, deps)))
    require(not any(os.path.lexists(p) for p in (state, work)))
    state.mkdir(mode=0o700)
    work.mkdir(mode=0o700)
    print(f"Hosted PG18 job {job}: reserve 4+1 GiB, peak 6144 MiB, cap 8192 MiB", flush=True)
    return argparse.Namespace(state=state, rootless=True, initialize=False,
                              root=[(work, 6144, 8192)],
                              command=["--", sys.executable, "-IB",
                                       str(SOURCE / "scripts/ci/artifact-isolation.py"),
                                       str(database), str(cp), str(build), str(deps)])
