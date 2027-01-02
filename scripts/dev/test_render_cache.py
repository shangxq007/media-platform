"""Run-private cache lifecycle controls with a synthetic Gradle API archive."""
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

HERE = Path(__file__).resolve().parent
module = runpy.run_path(str(HERE / "_local_validation/render_cache.py"))
RenderCache = module["RenderCache"]


class CacheLifecycleTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.log = self.root / ".render-cache.jsonl"
        self.sentinel = self.root / "sentinel"
        self.sentinel.write_bytes(b"protected")
        self.home = self.root / "independent"
        self.source = self.home / module["CACHE"] / module["JAR"]
        self.source.parent.mkdir(parents=True)
        with zipfile.ZipFile(self.source, "x") as z:
            z.writestr("org/gradle/api/Project.class", b"fixture")
        env = patch.dict(os.environ, MP_STORAGE_STATE=str(self.root), GRADLE_USER_HOME=str(self.home))
        env.start()
        self.addCleanup(env.stop)
        self.count = 0

    def new(self):
        self.count += 1
        out = self.root / str(self.count)
        record = {"sequence": self.count, "roots": [{"path": str(self.root)}]}
        if getattr(self, "supervised", False):
            s = self.root.stat()
            record.update(state="running", state_id=[s.st_dev, s.st_ino])
        return RenderCache({"private_state": Path, "load_record": lambda _: record,
                            "check": lambda paths: self.assertTrue(all(
                                p.is_relative_to(self.root) for p in paths))}, out)

    def tearDown(self):
        self.assertEqual(b"protected", self.sentinel.read_bytes())

    def events(self):
        return [json.loads(x)["event"] for x in self.log.read_text().splitlines()]

    def test_success_and_two_warm_repeats(self):
        for _ in range(3):
            owner = self.new()
            with owner.build():
                shutil.copy2(self.source, owner.jar)
            self.assertFalse(owner.jar.exists())
            self.assertEqual([], list(owner.jar.parent.iterdir()))
        self.assertEqual(["declare", "intent", "removed"] * 3, self.events())

    def test_failure_cancel_timeout(self):
        for fault in (RuntimeError("build"), KeyboardInterrupt(), subprocess.TimeoutExpired("build", 2)):
            owner = self.new()
            with self.assertRaises(type(fault)) as caught:
                with owner.build():
                    shutil.copy2(self.source, owner.jar)
                    raise fault
            self.assertIs(caught.exception, fault)
            self.assertFalse(owner.jar.exists())
        self.assertEqual(3, self.events().count("removed"))

    def test_missing_source_and_unexpected_file(self):
        owner = self.new()
        with self.assertRaises(RuntimeError):
            with owner.build():
                shutil.copy2(self.source, owner.jar)
                (owner.jar.parent / "other").touch()
        self.assertTrue(owner.jar.exists())
        saved = self.source.read_bytes()
        self.source.unlink()
        next_owner = self.new()
        with next_owner.build():
            next_owner.jar.write_bytes(saved)
        self.assertTrue(next_owner.jar.exists())
        self.assertEqual(["declare", "hold", "declare", "retained"], self.events())

    def test_replaced_source_and_mismatched_copy(self):
        for replace in (True, False):
            owner = self.new()
            with self.assertRaises(RuntimeError):
                with owner.build():
                    shutil.copy2(self.source, owner.jar)
                    if replace:
                        shutil.copy2(self.source, self.home / "second")
                        (self.home / "second").replace(self.source)
                    else:
                        owner.jar.write_bytes(b"x" * self.source.stat().st_size)
            self.assertTrue(owner.jar.exists())

    def test_unreadable_mount_table_active_mount_and_busy_file(self):
        for inaccessible in (True, False):
            owner = self.new()
            mount = f"1 0 0:1 / {owner.jar.parent} rw - tmpfs tmpfs rw"
            with patch.object(Path, "read_text", side_effect=PermissionError if inaccessible else None,
                              return_value=mount):
                with self.assertRaises((RuntimeError, PermissionError)):
                    with owner.build():
                        shutil.copy2(self.source, owner.jar)
            self.assertTrue(owner.jar.exists())
        owner = self.new()
        try:
            with self.assertRaises(OSError):
                with owner.build():
                    shutil.copy2(self.source, owner.jar)
                    reader = owner.jar.open("rb")
            self.assertTrue(owner.jar.exists())
        finally:
            reader.close()

    def test_replacement_after_intent_and_restart(self):
        owner = self.new()
        record = owner.record

        def interrupt(event, **kw):
            record(event, **kw)
            if event == "intent":
                owner.jar.rename(owner.jar.with_suffix(".retained"))
                owner.jar.symlink_to(self.sentinel)

        with patch.object(owner, "record", interrupt):
            with self.assertRaises(RuntimeError):
                with owner.build():
                    shutil.copy2(self.source, owner.jar)
        self.assertTrue(owner.jar.is_symlink())
        with self.assertRaises(RuntimeError):
            self.new()
        self.assertEqual(["declare", "intent"], self.events())

    def test_interruption_after_unlink_has_no_success_receipt(self):
        owner = self.new()
        original = owner.record

        def fail(event, **kw):
            if event == "removed":
                raise OSError("power loss")
            original(event, **kw)

        with patch.object(owner, "record", fail):
            with self.assertRaises(OSError):
                with owner.build():
                    shutil.copy2(self.source, owner.jar)
        self.assertFalse(owner.jar.exists())
        with self.assertRaisesRegex(RuntimeError, "present=False"):
            self.new()
        self.assertEqual(["declare", "intent"], self.events())

    def test_contended_append_preserves_the_original_receipt(self):
        import fcntl
        owner = self.new()
        owner.record("declare")
        original = self.log.read_bytes()
        with self.log.open("rb") as other:
            fcntl.flock(other, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with self.assertRaises(BlockingIOError):
                owner.record("unused")
        self.assertEqual(original, self.log.read_bytes())
        owner.record("unused")
        self.assertEqual(["declare", "unused"], self.events())

    def test_incomplete_append_blocks_the_next_run_without_replay(self):
        owner = self.new()
        owner.record("declare")
        write = os.write
        with patch.object(os, "write", lambda fd, data: write(fd, data[:-1])):
            with self.assertRaisesRegex(RuntimeError, "short cache journal"):
                owner.record("unused")
        partial = self.log.read_bytes()
        with self.assertRaisesRegex(RuntimeError, "interrupted cache journal"):
            self.new()
        self.assertEqual(partial, self.log.read_bytes())
        self.assertFalse(owner.jar.exists())

    def test_replaced_journal_between_check_and_open_is_never_appended(self):
        owner = self.new()
        owner.record("declare")
        original = os.open
        moved = self.root / "preserved"
        replacement = self.root / "replacement"
        replacement.write_bytes(b"neighbor")

        def replace_before_open(path, flags, *args, **kwargs):
            if path == self.log and flags & os.O_APPEND:
                self.log.rename(moved)
                replacement.rename(self.log)
            return original(path, flags, *args, **kwargs)

        with patch.object(os, "open", replace_before_open):
            with self.assertRaisesRegex(RuntimeError, "journal replaced"):
                owner.record("unused")
        self.assertEqual(b"neighbor", self.log.read_bytes())
        self.assertEqual(["declare"], [json.loads(line)["event"]
                                      for line in moved.read_text().splitlines()])

    def test_observed_absence_is_settled_once_without_credit(self):
        self.supervised = True
        owner = self.new()
        original = owner.record

        def interrupt(event, **kw):
            if event == "removed":
                raise OSError("interrupted after unlink")
            original(event, **kw)

        with patch.object(owner, "record", interrupt), self.assertRaises(OSError):
            with owner.build():
                shutil.copy2(self.source, owner.jar)
        self.assertFalse(owner.jar.exists())
        self.new()
        self.new()
        self.assertEqual(["declare", "intent", "absent"], self.events())
        self.assertEqual(0, json.loads(self.log.read_text().splitlines()[-1])["allocated"])
        owner.jar.touch()
        with self.assertRaisesRegex(RuntimeError, "reappeared"):
            self.new()

    def test_replacement_or_unfinished_unlink_never_grants_cleanup(self):
        self.supervised = True
        owner = self.new()
        original = owner.record

        def interrupt(event, **kw):
            original(event, **kw)
            if event == "intent":
                raise OSError("before unlink")

        with patch.object(owner, "record", interrupt), self.assertRaises(OSError):
            with owner.build():
                shutil.copy2(self.source, owner.jar)
        with self.assertRaisesRegex(RuntimeError, "present=True"):
            self.new()
        self.assertTrue(owner.jar.exists())
        folder = owner.jar.parent
        folder.rename(folder.with_name("retained"))
        folder.mkdir(mode=0o700)
        with self.assertRaisesRegex(RuntimeError, "replaced"):
            self.new()
        self.assertEqual(["declare", "intent"], self.events())

    def test_pressure_uses_available_space_and_only_same_pool_commitments(self):
        from types import SimpleNamespace
        record = {"roots": [dict(pool=p, start=s, peak=7, cap=50)
                            for p, s in [("home", 5), ("other", 20), ("home", 10)]]}
        guard = dict(filesystem=lambda _: ("home", 0, 0), check=lambda _: None,
                     private_state=Path, load_record=lambda _: record)
        for used in (55, 56, 59, 60, 61):
            fs = SimpleNamespace(f_frsize=4096, f_blocks=110,
                                 f_bfree=110-used, f_bavail=100-used)
            with patch.object(os, "statvfs", return_value=fs):
                result = module["pressure"](guard, self.root)
            self.assertEqual(result["above_target"], used > 55)
            self.assertEqual(result["pressure"], used >= 60)
            self.assertEqual(result["reserved_peak_bytes"], 14)
            self.assertEqual([r["slot"] for r in result["roots"]], [2, 0])

    def test_original_error_on_admission_refusal(self):
        owner = self.new()
        with self.assertRaisesRegex(RuntimeError, "build failed"):
            with owner.build():
                shutil.copy2(self.source, owner.jar)
                owner.guard["check"] = lambda _: (_ for _ in ()).throw(SystemExit("denied"))
                raise RuntimeError("build failed")
        self.assertTrue(owner.jar.exists())

    def test_runtime_classpath_blocks_removal(self):
        owner = self.new()
        with self.assertRaisesRegex(RuntimeError, "runtime requires"):
            with owner.build():
                shutil.copy2(self.source, owner.jar)
                (owner.output / "03-build/platform-app-test-classpath.txt").write_text(str(owner.jar))
        self.assertTrue(owner.jar.exists())

    def test_removed_path_reappears(self):
        owner = self.new()
        with owner.build():
            shutil.copy2(self.source, owner.jar)
        owner.jar.touch()
        with self.assertRaisesRegex(RuntimeError, "reappeared"):
            self.new()
        self.assertTrue(owner.jar.exists())

    def test_contradiction_stops_before_allocation(self):
        owner = self.new()
        with owner.build():
            pass
        with self.log.open("a") as f:
            f.write(json.dumps({"event": "removed", "key": owner.key}) + "\n")
        with self.assertRaises(RuntimeError):
            self.new()
        self.assertFalse((self.root / "2").exists())


if __name__ == "__main__":
    unittest.main()
