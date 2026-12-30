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
        self.assertNotEqual(self.launch(code, "--retain-mib", "1"), 0)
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

    def test_settlement_distinguishes_root_growth_and_filesystem_change(self):
        self.assertEqual(0, self.launch("from pathlib import Path; import sys; (Path(sys.argv[1])/'receipt').write_bytes(b'x'*4096)", "--retain-mib", "1"))
        record = self.record()
        root = record["roots"][0]
        pool = record["pools"][root["pool"]]
        self.assertEqual(root["end"] - root["start"], root["retained_delta"])
        self.assertEqual(pool["end"] - pool["start"], pool["available_delta"])

    def test_unexplained_growth_blocks_repeats_even_when_command_succeeds(self):
        code = "from pathlib import Path; import sys; (Path(sys.argv[1])/'extra').write_bytes(bytes(65536))"
        self.assertEqual(75, self.launch(code))
        self.assertEqual("hold", self.record()["state"])
        self.assertEqual(0, self.record()["result"])
        self.assertGreater(self.record()["retained_growth"], 0)
        self.assertEqual(75, self.launch("raise SystemExit(44)", "--retain-mib", "1"))
        self.assertEqual(self.record()["sequence"], 1)

    def test_declared_retention_must_fit_peak(self):
        self.assertEqual(75, self.launch("pass", "--retain-mib", "9"))
        self.assertEqual(self.record()["sequence"], 0)

    def test_low_free_space_refuses_before_command(self):
        self.assertEqual(75, self.launch("raise SystemExit(44)", "--floor-gib", "99999999"))
        self.assertEqual(self.record()["sequence"], 0)

    def test_restart_inherits_stricter_pool_reserve(self):
        self.assertEqual(0, self.launch("pass", "--margin-gib", "6"))
        previous = self.record()
        self.assertEqual(0, self.launch("pass", "--margin-gib", "1", "--floor-gib", "1"))
        self.assertEqual(previous["margin"], self.record()["margin"])
        self.assertEqual(previous["floor"], self.record()["floor"])

    def test_output_outside_reservation(self):
        code = "import runpy,sys; runpy.run_path(sys.argv[2])['check'](['/'])"
        self.assertNotEqual(0, self.launch(code))

    def test_reap_exited_orphan_before_cleanup_deadline_and_keep_command_failure(self):
        # The intermediate parent exits without waiting. The command cannot
        # finish its cleanup until its orphaned grandchild has been reaped.
        code = """
import os, time
readfd, writefd = os.pipe()
parent = os.fork()
if parent == 0:
    os.close(readfd)
    orphan = os.fork()
    if orphan == 0:
        os._exit(0)
    os.write(writefd, str(orphan).encode())
    os._exit(0)
os.close(writefd)
orphan = int(os.read(readfd, 40))
os.close(readfd)
os.waitpid(parent, 0)
deadline = time.monotonic() + 3
while time.monotonic() < deadline:
    try:
        os.kill(orphan, 0)
    except ProcessLookupError:
        raise SystemExit(23)
    time.sleep(.01)
raise SystemExit(42)
"""
        self.assertEqual(23, self.launch(code))
        record = self.record()
        self.assertEqual("settled", record["state"])
        self.assertEqual(23, record["result"])
        self.assertEqual(1, record["adopted_exits_while_running"])

    def test_long_scan_preserves_its_status_output_and_pending_command(self):
        waited = []
        with subprocess.Popen([sys.executable, "-IB", "-c", "raise SystemExit(37)"]) as primary:
            os.waitid(os.P_PID, primary.pid, os.WEXITED | os.WNOWAIT)
            def drain(scan_pid):
                waited.append(scan_pid)
                self.assertEqual(0, guard.reap_adopted(primary.pid, scan_pid))
            code = "import time,sys; print(42,flush=True); time.sleep(.35); print('incomplete',file=sys.stderr); sys.exit(9)"
            result = guard.allocation_scan([sys.executable, "-IB", "-c", code], drain)
            self.assertGreaterEqual(len(waited), 1)
            self.assertEqual(1, len(set(waited)))
            self.assertEqual(9, result.returncode)
            self.assertEqual(b"42\n", result.stdout)
            self.assertEqual(b"incomplete\n", result.stderr)
            self.assertEqual(37, primary.wait())

    def test_reaper_leaves_primary_status_to_popen(self):
        with subprocess.Popen([sys.executable, "-IB", "-c", "raise SystemExit(37)"]) as primary:
            os.waitid(os.P_PID, primary.pid, os.WEXITED | os.WNOWAIT)
            self.assertEqual(0, guard.reap_adopted(primary.pid))
            self.assertEqual(37, primary.wait())

    def test_warmup_two_jobs_and_failure(self):
        code = ("import runpy,sys,pathlib; runpy.run_path(sys.argv[2])['check']([sys.argv[1]]); "
                "(pathlib.Path(sys.argv[1])/'result').write_bytes(bytes(65536))")
        totals = []
        for seq in (1, 2, 3):
            self.assertEqual(self.launch(code, "--retain-mib", "1" if seq == 1 else "0"), 0)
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

    def test_disappearing_descendant_never_counts_partial_scan(self):
        from unittest.mock import patch
        missing = f"du: cannot access '{self.root}/temp': No such file or directory\n".encode()
        partial = subprocess.CompletedProcess([], 1, b"0\troot", missing)
        complete = subprocess.CompletedProcess([], 0, b"8192\troot", b"")
        denied = subprocess.CompletedProcess([], 1, b"0\troot", missing + b"du: Permission denied\n")
        with patch.object(guard.subprocess, "run", side_effect=[partial, complete]):
            self.assertEqual(guard.allocation(self.root), 8192)
        for responses in ([partial, partial], [denied], [partial, denied]):
            with patch.object(guard.subprocess, "run", side_effect=responses):
                with self.assertRaises(RuntimeError):
                    guard.allocation(self.root)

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

    def test_writable_or_changed_image_supply_refused(self):
        import hashlib
        from unittest.mock import patch
        with self.assertRaisesRegex(RuntimeError, "writable image supply"):
            guard.immutable_images(self.root, "a"*64)
        for kind in ("images", "layers"):
            path = self.root / ("vfs-" + kind) / (kind + ".json")
            path.parent.mkdir()
            path.write_bytes(b"[]")
        digest = hashlib.sha256(hashlib.sha256(b"[]").digest()*2).hexdigest()
        with patch.object(guard.os, "statvfs") as stats:
            stats.return_value.f_flag = os.ST_RDONLY
            self.assertEqual(self.root, guard.immutable_images(self.root, digest))
            path.write_bytes(b"[{}]")
            with self.assertRaisesRegex(RuntimeError, "changed image supply"):
                guard.immutable_images(self.root, digest)

    def test_unmetered_render_stack_cannot_create_output(self):
        target = self.root / "never"
        result = subprocess.run([sys.executable, "-IB", str(GUARD.parent / "_local_validation/render_stack.py"),
                                 "--output", str(target)], env={"PATH": "/usr/bin:/bin"},
                                capture_output=True, timeout=8)
        self.assertIn(b"Storage reservation required", result.stderr)
        self.assertFalse(target.exists())


if __name__ == "__main__":
    unittest.main()
