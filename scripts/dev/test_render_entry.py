"""Output and provider guards must reject before tools, credentials, build or resource creation."""
from pathlib import Path
import subprocess,sys,tempfile,unittest,os,shutil
ROOT=Path(__file__).resolve().parents[2]
ENTRY=ROOT/'scripts/dev/verify'
BMF_SOURCE='8fb3ec03b06ba56e5276a6844614879cdc0ae3886b42a4bf783782708130e327'
BMF_BUNDLE='0d4c2e9220a582f9ce286f7185f513ca71a0272910d0e79da8a226d734a03be1'
class OfflineStorageTest(unittest.TestCase):
    def test_private_vfs_paths_and_read_only_source_are_separate(self):
        import runpy
        import tomllib
        settings = runpy.run_path(str(ENTRY.parent/'_local_validation/render_stack.py'))['storage_config']
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            private, source = root/'private "run"', root/'只读镜像'
            self.assertEqual({
                'storage': {'driver': 'vfs', 'graphroot': str(private/'storage'),
                            'runroot': str(private/'runroot'),
                            'options': {'additionalimagestores': [str(source)]}}
            }, tomllib.loads(settings(private, source)))
            self.assertEqual([], list(root.iterdir()))


class OutputGuardTest(unittest.TestCase):
    def reject(self,path):
        result=subprocess.run([sys.executable,'-I','-B',str(ENTRY),'e2e','--output',str(path)],env={'PATH':'/usr/bin:/bin'},capture_output=True,text=True,timeout=10)
        self.assertEqual(2,result.returncode,result.stderr)
        self.assertFalse(path.exists())
    def test_source_descendant_is_rejected(self):
        self.reject(ROOT/'.validation-guard-probe')
    def test_dotdot_cannot_enter_source(self):
        self.reject(Path('/tmp')/'..'/str(ROOT).lstrip('/')/'.validation-guard-probe')
    def test_symlink_to_source_is_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            link=Path(d)/'source';link.symlink_to(ROOT,target_is_directory=True)
            self.reject(link/'.validation-guard-probe')
class BmfProviderGuardTest(unittest.TestCase):
    """The BMF provider entry must fail closed on its own preflight, before any output is created."""
    def reject(self,arguments):
        with tempfile.TemporaryDirectory() as d:
            output=Path(d)/'runtime'
            result=subprocess.run([sys.executable,'-I','-B',str(ENTRY),'e2e','--output',str(output),*arguments],env={'PATH':'/usr/bin:/bin'},capture_output=True,text=True,timeout=120)
            self.assertEqual(2,result.returncode,result.stdout+result.stderr)
            self.assertFalse(output.exists())
            return result
    def fake_runtime(self,directory):
        root=Path(directory)/'bmf-runtime';root.mkdir()
        (root/'runtime-manifest.properties').write_text('\n'.join([f'bmf.version=0.2.0',f'ffmpeg.version=4.3.7',f'python.version=3.9.2',f'numpy.version=1.19.5',f'source.sha256={BMF_SOURCE}',f'bundle.sha256={BMF_BUNDLE}'])+'\n')
        (root/'host-bundle/usr/bin').mkdir(parents=True);shutil.copyfile('/usr/bin/true',root/'host-bundle/usr/bin/python3.9');(root/'host-bundle/usr/bin/python3.9').chmod(0o755)
        (root/'host-bundle/usr/lib/python3.9').mkdir(parents=True)
        (root/'host-bundle/usr/lib/python3/dist-packages/numpy').mkdir(parents=True)
        (root/'output/bmf/lib').mkdir(parents=True);(root/'output/bmf/lib/libbuiltin_modules.so').write_bytes(b'not-the-pinned-library')
        return root
    def test_bmf_requires_an_explicit_runtime_root(self):
        self.reject(['--provider','bmf','--scenario','single-video-no-audio'])
    def test_bmf_runtime_root_must_be_an_existing_directory(self):
        self.reject(['--provider','bmf','--bmf-runtime-root','/tmp/definitely-not-a-bmf-runtime'])
    def test_wrong_bundle_digest_is_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            root=self.fake_runtime(d)
            result=self.reject(['--provider','bmf','--scenario','single-video-no-audio','--bmf-runtime-root',str(root)])
            self.assertIn('bundle digest',result.stderr)
    def test_bmf_runtime_root_without_the_provider_is_rejected(self):
        self.reject(['--provider','ffmpeg','--bmf-runtime-root','/tmp'])
    def test_bmf_rejects_the_operation_editing_flow(self):
        self.reject(['--provider','bmf','--timeline-operation-editing'])
class PgDecisionTest(unittest.TestCase):
    def setUp(self):
        import runpy
        self.suite = runpy.run_path(str(ROOT/'scripts/dev/_local_validation/postgres_suite.py'))
        self.targets = self.suite['inventory'](ROOT)

    def test_full_and_targeted_keep_original_positions(self):
        plan = self.suite['plan']
        self.assertEqual(('full', list(enumerate(self.targets))), plan(ROOT))
        self.assertEqual(plan(ROOT), plan(ROOT, None, 'full'))
        for slots in ([1], [0, 1, len(self.targets)-1]):
            self.assertEqual(('targeted', [(i, self.targets[i]) for i in slots]),
                             plan(ROOT, [self.targets[i] for i in reversed(slots)], 'targeted'))

    def test_conflicting_exercises_never_report_setup_as_success(self):
        for arguments in (['--services-only', '--operation-batch'], ['--build-only', '--nle-browser'],
                          ['--services-only', '--n13-dissolve'], ['--pg18-only', '--n01-history']):
            with tempfile.TemporaryDirectory() as tmp:
                dest = Path(tmp)/'unallocated'
                result = subprocess.run([sys.executable, '-IB', str(ENTRY), 'e2e', '--output',
                                         str(dest), *arguments], capture_output=True, timeout=10)
                self.assertEqual(2, result.returncode)
                self.assertIn(b'cannot consume a product scenario', result.stderr)
                self.assertFalse(dest.exists())

    def test_explicit_scenario_cannot_be_replaced(self):
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp)/'unallocated'
            result = subprocess.run([sys.executable, '-IB', str(ENTRY), 'e2e', '--output', str(dest),
                                     '--scenario', 'single-video-no-audio', '--operation-batch'],
                                    capture_output=True, timeout=10)
            self.assertEqual(2, result.returncode)
            self.assertIn(b'explicit scenario conflicts', result.stderr)
            self.assertFalse(dest.exists())

    def test_worker_cannot_supersede_derived_batch(self):
        for flag in ('--n01-history', '--n02-branches', '--nle-browser'):
            with tempfile.TemporaryDirectory() as tmp:
                dest = Path(tmp)/'unallocated'
                result = subprocess.run([sys.executable, '-IB', str(ENTRY), 'e2e', '--output', str(dest),
                                         '--replace-worker', flag], capture_output=True, timeout=10)
                self.assertEqual(2, result.returncode)
                self.assertIn(b'Worker replacement', result.stderr)
                self.assertFalse(dest.exists())

    def test_fenced_session_exit_requires_observed_zero(self):
        from unittest.mock import patch
        def probe(values):
            keys = []
            def command(key, *args, **kwargs):
                keys.append(key)
                return next(values)
            with patch('time.sleep'):
                self.suite['confirm_closed'](command, [], {}, 's68', 'database', 'role')
            return keys
        self.assertEqual(['suite-zero-s68', 'suite-zero-s68-1'], probe(iter(['1', '0'])))
        for values in (['1']*6, [''], ['unexpected'], ['0\n1']):
            with self.assertRaises(RuntimeError):
                probe(iter(values))

    def test_missing_inherited_shard_fails_even_with_other_entries(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            rel = Path('shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt')
            (root/rel).parent.mkdir(parents=True)
            (root/rel).write_text((ROOT/rel).read_text().replace(
                'H7V2CanonicalOwnershipInvariantTest#saveRevisionCanonicalReloadHasExactContentDigest',
                'H7V2CanonicalOwnershipInvariantTest#other'))
            (root/'platform-app').symlink_to(ROOT/'platform-app', target_is_directory=True)
            with self.assertRaisesRegex(ValueError, 'method coverage'):
                self.suite['inventory'](root)

    def test_missing_cross_project_target_fails_full(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for module in ('platform-app', 'artifact-module'):
                (root/module).symlink_to(ROOT/module, target_is_directory=True)
            rel = Path('shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt')
            (root/rel).parent.mkdir(parents=True)
            for required in ('CrossProjectIsolationTest', 'RenderTransactionPostgresTest'):
                (root/rel).write_text(''.join(line for line in (ROOT/rel).read_text().splitlines(True)
                                             if required not in line))
                with self.assertRaisesRegex(ValueError, 'missing mandatory PG18 class.*' + required):
                    self.suite['plan'](root)

    def test_invalid_selections_rejected(self):
        for selected, mode in (([], None), (None, 'targeted'), (['unknown'], 'targeted'),
                               ([self.targets[0]]*2, 'targeted'), (self.targets, 'full'),
                               (None, 'not_applicable'), ([], 'not_applicable')):
            with self.assertRaises(ValueError):
                self.suite['plan'](ROOT, selected, mode)

    def test_readiness_decision_is_not_a_test_pass(self):
        import json
        for reason in ('services-readiness', 'ui-rehearsal'):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                (root/'04-tests').mkdir()
                self.assertIsNone(self.suite['run_postgres_suite'](
                    root, ROOT, None, None, None, self.fail, mode='not_applicable', impact=reason))
                result = json.loads((root/'04-tests/pg18/result.json').read_text())
                self.assertEqual(result['verdict'], 'NOT_APPLICABLE')
                self.assertIsNone(result['passed'])
                self.assertEqual(result['targets'], [])

    def test_missing_receipt_blocks(self):
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(FileNotFoundError):
            self.suite['verified_cases'](Path(tmp))

if __name__=='__main__':
    unittest.main()
