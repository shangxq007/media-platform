"""Offline negative controls for the single hosted PG18 policy."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


def load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


here = Path(__file__).resolve().parent
guard = load(here / "storage_guard.py")
policy = load(here.parent / "ci/hosted_artifact_pg18.py")


class HostedTest(unittest.TestCase):
    def setUp(self):
        self.head = "1" * 40
        self.env = dict(GITHUB_ACTIONS="true", GITHUB_REPOSITORY=policy.REPO,
                        GITHUB_REPOSITORY_ID="1233639431", GITHUB_EVENT_NAME="push",
                        GITHUB_JOB="authorization-guards", GITHUB_REF=policy.REF,
                        GITHUB_WORKFLOW_REF=f"{policy.REPO}/{policy.WORKFLOW}@{policy.REF}",
                        GITHUB_SHA=self.head, GITHUB_WORKFLOW_SHA=self.head,
                        GITHUB_RUN_ATTEMPT="1", RUNNER_OS="Linux", RUNNER_ARCH="X64",
                        RUNNER_ENVIRONMENT="github-hosted", RUNNER_TEMP=str(policy.TEMP),
                        GITHUB_WORKSPACE=str(policy.SOURCE), JAVA_HOME=str(policy.JDK),
                        GITHUB_RUN_ID="123", RUNNER_NAME="GitHub Actions 123")
        self.event = dict(repository={"id": 1233639431}, ref=policy.REF,
                          forced=False, created=False, deleted=False, after=self.head,
                          before="3e01aa4b21793221fe6ba9f371c0dea406c11a6a")
        self.job = dict(id=9, name="authorization-guards", run_id=123,
                        head_sha=self.head, head_branch=policy.BRANCH,
                        workflow_name="Foundation Verification", status="in_progress",
                        labels=["ubuntu-24.04"], runner_name=self.env["RUNNER_NAME"],
                        runner_group_name="GitHub Actions", runner_group_id=0, runner_id=123,
                        steps=[dict(name=policy.RUN, status="in_progress")])

    def test_hosted_flag_without_runner_and_wrong_identity(self):
        policy.context(self.env, self.event, self.head, True)
        with self.assertRaises(RuntimeError):
            policy.context(self.env, self.event, self.head, False)
        for k in ("GITHUB_JOB", "GITHUB_REF", "GITHUB_SHA", "GITHUB_RUN_ATTEMPT",
                  "RUNNER_ENVIRONMENT", "GITHUB_WORKSPACE", "RUNNER_TEMP"):
            with self.assertRaises(RuntimeError):
                policy.context({**self.env, k: "self-hosted"}, self.event, self.head, True)
        with self.assertRaises(RuntimeError):
            policy.context(self.env, dict(self.event, before="0" * 40), self.head, True)

    def test_live_record_must_match_and_be_hosted(self):
        def check(job):
            return policy.active_job(dict(total_count=1, jobs=[job]), self.env)
        self.assertEqual(9, check(self.job))
        for key, value in [("runner_group_name", "Default"), ("labels", ["self-hosted"]),
                           ("steps", []), ("status", "completed"), ("runner_id", 0),
                           ("head_sha", "a"*40), ("runner_name", "other")]:
            with self.assertRaises(RuntimeError):
                check({**self.job, key: value})

    def test_fixed_invocation_has_no_cli_override(self):
        for suffix in [[], ["--state", "/tmp"], ["--", "/bin/true"]]:
            child = subprocess.run([sys.executable, "-IB", guard.__file__,
                                    "--hosted-artifact-pg18", *suffix],
                                   env={**os.environ, **self.env}, capture_output=True)
            self.assertNotEqual(child.returncode, 0)

    def test_capacity_and_inode_budget_through_teardown(self):
        gib = guard.GIB
        item = dict(pool="test", peak=6*gib, cap=8*gib)
        r = dict(hosted_artifact_pg18=True, roots=[item], pools={}, rootless=True,
                 peak_by_pool={"test": 6*gib}, floor=4*gib, margin=gib)
        def measure(free, inodes, used, files=1000000):
            with patch.object(guard, "validate", return_value=here), \
                    patch.object(guard, "filesystem", return_value=("test", free, inodes)), \
                    patch.object(guard.os, "statvfs", return_value=type("Stat", (), {"f_files": files})), \
                    patch.object(guard, "allocation", return_value=used):
                guard.sample(r)
        with self.assertRaisesRegex(RuntimeError, "inode"):
            measure(11*gib, 327679, 0)
        with self.assertRaisesRegex(RuntimeError, "inode"):
            measure(11*gib, 327680, 0, files=0)
        with self.assertRaisesRegex(RuntimeError, "disk"):
            measure(11*gib-1, 327680, 0)
        item.pop("start")
        r["pools"].clear()
        measure(11*gib, 327680, 0)
        measure(5*gib, 65536, 6*gib)
        with self.assertRaisesRegex(RuntimeError, "inode"):
            measure(5*gib, 65535, 6*gib)
        with self.assertRaisesRegex(RuntimeError, "allocation"):
            measure(5*gib, 65536, 6*gib+1)
        with self.assertRaisesRegex(RuntimeError, "peak"):
            measure(5*gib-1, 65536, 6*gib)

    def test_actual_runner_paths_and_podman_byte_limit(self):
        policy.check_runroot(policy.TEMP / "g/p")
        policy.check_runroot(Path("/" + "a" * 41))
        for path in [policy.TEMP / "artifact-pg-work/pg18", Path("/" + "a" * 42),
                     Path("/" + "é" * 21)]:
            with self.assertRaisesRegex(RuntimeError, "runroot"):
                policy.check_runroot(path)

    def test_private_runroot_remains_inside_the_reserved_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            temp = Path(tmp).resolve()
            (temp / "artifact-classpath").touch()
            (temp / "artifact-build").mkdir()
            with patch.object(policy, "verified_job", return_value=9), \
                    patch.object(policy, "TEMP", temp), patch.object(policy, "DEPS", temp):
                # An externally reserved test directory may be much longer than
                # RUNNER_TEMP. Verify the actual path passed to the byte check.
                with patch.object(policy, "check_runroot") as check:
                    args = policy.prepare()
                check.assert_called_once_with(temp / "g/p")
                self.assertEqual(args.root, [(temp / "g", 6144, 8192)])
                self.assertEqual(args.command[4], str(temp / "g/p"))
                self.assertFalse((temp / "g/p").exists())
                self.assertEqual((temp / "g").stat().st_mode & 0o777, 0o700)
                args.state.rmdir()
                with patch.object(policy, "check_runroot"), self.assertRaises(RuntimeError):
                    policy.prepare()
                self.assertFalse(args.state.exists())

    def test_stale_output_is_not_accepted_as_a_fresh_pair(self):
        with tempfile.TemporaryDirectory() as tmp:
            temp = Path(tmp).resolve()
            (temp / "artifact-pg-state").mkdir()
            (temp / "artifact-classpath").touch()
            (temp / "artifact-build").mkdir()
            sentinel = temp / "artifact-pg-state" / "prior"
            sentinel.write_bytes(b"retain")
            with patch.object(policy, "verified_job", return_value=9), \
                    patch.object(policy, "TEMP", temp), patch.object(policy, "DEPS", temp):
                with patch.object(policy, "check_runroot"), self.assertRaises(RuntimeError):
                    policy.prepare()
            self.assertEqual(sentinel.read_bytes(), b"retain")
            self.assertFalse((temp / "g").exists())

    def test_cleanup_failure_is_not_success(self):
        guard.controlled_exit(0)
        for rc in (-15, 1, 75):
            with self.assertRaisesRegex(RuntimeError, "cleanup"):
                guard.controlled_exit(rc)

    def test_changed_identity_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp).resolve() / "work"
            p.mkdir()
            item = dict(path=str(p), identity=[guard.identity(p.parent),guard.identity(p)])
            p.rename(p.with_name("old"))
            p.mkdir()
            with self.assertRaisesRegex(RuntimeError, "identity"):
                guard.validate(item)


if __name__ == "__main__":
    unittest.main()
