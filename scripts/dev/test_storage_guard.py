"""Small offline fixtures for the supervised storage entry."""
import importlib.util
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import time
import unittest

GUARD = Path(__file__).with_name("storage_guard.py").resolve()
spec = importlib.util.spec_from_file_location("storage_guard", GUARD)
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


class GuardTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        base = Path(tmp.name).resolve()
        self.state, self.root = base / "state", base / "scratch"
        self.state.mkdir(mode=0o700)
        self.root.mkdir()
        subprocess.run([sys.executable, "-IB", str(GUARD), "--state", str(self.state),
                        "--initialize"], check=True)
        self.sentinel = self.root / "protected"
        self.sentinel.write_bytes(b"protected" * 1024)

    def tearDown(self):
        self.assertEqual(b"protected" * 1024, self.sentinel.read_bytes())

    def command(self, code, *args):
        return [sys.executable, "-IB", str(GUARD), "--state", str(self.state),
                "--root", str(self.root), "8", "16", *args, "--",
                sys.executable, "-IB", "-c", code, str(self.root), str(GUARD)]

    def launch(self, code, *args):
        return subprocess.run(self.command(code, *args), capture_output=True, timeout=15).returncode

    def record(self):
        return json.loads((self.state / "reservation.json").read_text())

    def test_exclusive_admission_before_allocation(self):
        # Each job estimates 8 MiB. A test ceiling of 12 MiB fits only one.
        a = self.command("import pathlib,sys,time; p=pathlib.Path(sys.argv[1]); "
                         "(p/'started').touch(); time.sleep(1)")
        a[a.index("16")] = "12"
        with subprocess.Popen(a) as first:
            for _ in range(150):
                if (self.root / "started").exists():
                    break
                time.sleep(.02)
            self.assertTrue((self.root / "started").is_file())
            b = self.command("import pathlib,sys; (pathlib.Path(sys.argv[1])/'excess').touch()")
            b[b.index("16")] = "12"
            self.assertEqual(subprocess.run(b, capture_output=True).returncode, 75)
            self.assertFalse((self.root / "excess").exists())
            self.assertEqual(first.wait(timeout=4), 0)
        self.assertEqual(subprocess.run(b, capture_output=True).returncode, 0)
        self.assertEqual(self.record()["sequence"], 2)

    def test_rootless_mapping_never_accepts_shared_root(self):
        shared = self.root.parent / "shared"
        old = os.umask(0o022)
        try:
            shared.mkdir(mode=0o755)
        finally:
            os.umask(old)
        with self.assertRaisesRegex(RuntimeError, "private storage state"):
            guard.allocation(shared, True)

    def test_serialized_step_refuses_before_next_materialization(self):
        code = ("import pathlib,sys,runpy; p=pathlib.Path(sys.argv[1]); "
                "check=runpy.run_path(sys.argv[2])['check']; "
                "check([p],growth_mib=1); (p/'first').write_bytes(bytes(1024*1024)); "
                "check([p],growth_mib=8); (p/'second').touch()")
        self.assertNotEqual(self.launch(code), 0)
        self.assertEqual((self.root / 'first').stat().st_size, 1024*1024)
        self.assertFalse((self.root / 'second').exists())
        self.assertEqual(self.record()["state"], "settled")

    def test_unmetered_verify_and_nested_e2e_refuse_before_writes(self):
        for command in (["l1", "--module", "shared-kernel"],
                        ["e2e", "--output", str(self.root / "export")]):
            with self.subTest(command=command):
                result = subprocess.run([sys.executable, "-IB", str(GUARD.with_name("verify")), *command],
                                        env={"PATH": "/usr/bin:/bin",
                                             "VERIFY_EVIDENCE": str(self.root / "evidence")},
                                        capture_output=True, timeout=10)
                self.assertIn(b"Storage reservation required", result.stderr)
                self.assertFalse((self.root / "evidence").exists())
                self.assertFalse((self.root / "export").exists())

    def test_low_free_space_refuses_before_command(self):
        self.assertEqual(75, self.launch("raise SystemExit(44)", "--floor-gib", "99999999"))
        self.assertEqual(self.record()["sequence"], 0)

    def test_output_outside_reservation(self):
        code = "import runpy,sys; runpy.run_path(sys.argv[2])['check'](['/'])"
        self.assertNotEqual(0, self.launch(code))

    def test_warmup_two_jobs_and_failure(self):
        code = ("import runpy,sys,pathlib; runpy.run_path(sys.argv[2])['check']([sys.argv[1]]); "
                "(pathlib.Path(sys.argv[1])/'result').write_bytes(bytes(65536))")
        totals = []
        for seq in (1, 2, 3):
            self.assertEqual(self.launch(code), 0)
            self.assertEqual(self.record()["sequence"], seq)
            totals.append(self.record()["roots"][0]["end"])
        self.assertEqual(totals[1], totals[2])
        self.assertEqual(23, self.launch("raise SystemExit(23)"))
        self.assertEqual(self.record()["result"], 23)

    def test_interruption_blocks_restart_and_parallel_use(self):
        with subprocess.Popen(self.command("import time; time.sleep(8)"),
                              stderr=subprocess.PIPE) as job:
            for _ in range(100):
                if (self.state / "reservation.json").exists() and self.record()["state"] == "running":
                    break
                time.sleep(0.02)
            self.assertEqual(self.record()["state"], "running")
            self.assertEqual(self.launch("pass"), 75)
            job.send_signal(signal.SIGTERM)
            self.assertEqual(job.wait(timeout=10), 75)
        self.assertEqual("hold", self.record()["state"])
        self.assertEqual(self.launch("pass"), 75)

    def test_changed_identity_and_nested_roots(self):
        alt = self.state.parent / "other"
        alt.mkdir()
        with self.assertRaises(RuntimeError):
            guard.validate(dict(path=str(alt), identity=[guard.identity(self.root.parent),
                                                        guard.identity(self.root)]))
        self.assertEqual(self.launch("pass", "--root", str(self.root), "8", "16"), 75)

    def test_missing_reservation_on_restart(self):
        (self.state / "reservation.json").rename(self.state / "held")
        self.assertEqual(self.launch("pass"), 75)

    def test_peak_must_fit_retained_limit(self):
        command = self.command("pass")
        command[command.index("16")] = "8"
        self.assertEqual(75, subprocess.run(command, capture_output=True).returncode)

    def test_exited_adopted_child_is_reaped_on_failure(self):
        script = ("import os,time; pid=os.fork(); "
                  "time.sleep(0.06 if not pid else 0); os._exit(0 if not pid else 9)")
        self.assertEqual(self.launch(script), 9)
        self.assertEqual(self.record()["state"], "settled")
        self.assertEqual(self.record()["result"], 9)
        self.assertEqual(self.launch("pass"), 0)

    def test_unreadable_use_and_outstanding_session(self):
        from unittest.mock import patch
        with patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], 1)):
            with self.assertRaises(RuntimeError):
                guard.allocation(self.root)
        script = ("import subprocess,sys; subprocess.Popen([sys.executable,'-IB','-c',"
                  "'import time;time.sleep(0.5)'],start_new_session=True)")
        self.assertEqual(self.launch(script), 75)
        self.assertEqual(self.record()["state"], "hold")
        self.assertEqual(self.launch("pass"), 75)

    def test_partial_transaction_and_missing_record(self):
        (self.state / "pending").write_text("partial")
        self.assertEqual(self.launch("pass"), 75)
        with self.assertRaises(FileNotFoundError):
            guard.load_record(self.state / "missing")

    def test_failed_pg18_controller_cannot_pass_on_inner_success(self):
        # A controller may fail after the executor has already written its receipt.
        code = r"""
import json, runpy, sys
from pathlib import Path
root, guard = map(Path, sys.argv[1:])
suite = runpy.run_path(str(guard.parent / '_local_validation/postgres_suite.py'))
(root / '07-runtime/private-correction').mkdir(parents=True)
(root / '04-tests').mkdir()
target = 'com.example.platform.workflow.WorkflowProductionAssemblyTest'
calls = []
def controller(name, args, **kwargs):
    calls.append(name)
    if name.startswith('pg18-'):
        slot = name.split('-s')[-1]
        out = Path(args[-1])
        out.mkdir()
        (out / 'result.json').write_text(json.dumps({
            'state':'COMPLETE', 'executor_closed':True, 'proof':{'exit_code':0}}))
        (out / 'stdout.log').write_text(f'PG18_SUITE_SHARD {slot} {target}\n[ 1 tests successful ]\n')
        raise RuntimeError('injected controller failure after executor exit')
passed = suite['run_postgres_suite'](root, guard.parents[2], {}, ['psql', 'db'], {}, controller, [target])
assert not passed
assert len([name for name in calls if name.startswith('suite-fence-')]) == 1
"""
        self.assertEqual(self.launch(code), 0)
        result = json.loads((self.root / '04-tests/pg18/result.json').read_text())
        self.assertFalse(result['passed'])
        self.assertFalse(result['targets'][0]['passed'])

    def test_bmf_preparation_rejects_ordinary_measurement(self):
        code = """
import pathlib, subprocess, sys
root = pathlib.Path(sys.argv[1])
launcher = pathlib.Path(sys.argv[2]).with_name('prepare-bmf-runtime')
out = root / 'unmeasured'
result = subprocess.run([sys.executable, '-IB', launcher, '--output', out,
                         '--archive', root / 'protected'], capture_output=True, timeout=8)
assert result.returncode == 2 and b'rootless storage measurement' in result.stderr
assert not out.exists()
"""
        self.assertEqual(self.launch(code), 0)

    def test_bmf_preparation_requires_admission_before_writes(self):
        target = self.root / "absent"
        result = subprocess.run([sys.executable, "-IB", str(GUARD.with_name("prepare-bmf-runtime")),
                                 "--output", str(target), "--archive", str(self.sentinel)],
                                env={"PATH": "/usr/bin:/bin"}, capture_output=True, timeout=8)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"Storage reservation required", result.stderr)
        self.assertFalse(target.exists())

    def test_unmetered_first_render_cannot_create_output(self):
        target = self.root / "never"
        result = subprocess.run([sys.executable, "-IB", str(GUARD.with_name("first-render")),
                                 "--output", str(target)], env={"PATH": "/usr/bin:/bin"},
                                capture_output=True, timeout=8)
        self.assertIn(b"Storage reservation required", result.stderr)
        self.assertFalse(target.exists())


if __name__ == "__main__":
    unittest.main()
