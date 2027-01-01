"""Output and provider guards must reject before tools, credentials, build or resource creation."""
from pathlib import Path
import subprocess,sys,tempfile,unittest,os,shutil
ROOT=Path(__file__).resolve().parents[2]
ENTRY=ROOT/'scripts/dev/verify'
BMF_SOURCE='8fb3ec03b06ba56e5276a6844614879cdc0ae3886b42a4bf783782708130e327'
BMF_BUNDLE='0d4c2e9220a582f9ce286f7185f513ca71a0272910d0e79da8a226d734a03be1'
class RenderSelectionTest(unittest.TestCase):
    def test_render_filters(self):
        import runpy

        split = runpy.run_path(str(ENTRY))['render_filters']
        name = 'DefaultLwjglFreeTypeManifestAdapterTest'
        for pattern in (name, name + '.method', '*' + name + '*',
                        'com.example.platform.fontpipeline.manifest.' + name):
            self.assertEqual(([pattern], []), split([pattern]))
        unknown = 'MissingFontTest'
        self.assertEqual(([], [unknown]), split([unknown]))
        ordinary = 'TimelineRevisionSaveServiceSnapshotIntegrationTest'
        self.assertEqual(([name], [ordinary]), split([name, ordinary]))
        self.assertEqual((['*Test'], ['*Test']), split(['*Test']))
        self.assertEqual(([], []), split(None))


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


class ProbeClosureTest(unittest.TestCase):
    def test_probe_rejects_an_unrecognized_child_without_signalling_it(self):
        import runpy
        import signal
        from unittest.mock import patch

        close = runpy.run_path(str(ENTRY))['close_probe_pause']
        with tempfile.TemporaryDirectory() as tmp:
            runtime = Path(tmp)
            close(runtime)
            marker = runtime / 'libpod/tmp/pause.pid'
            marker.parent.mkdir(parents=True)
            with subprocess.Popen([sys.executable, '-IB', '-c', 'input()'], stdin=subprocess.PIPE) as child:
                try:
                    with patch.object(signal, 'pidfd_send_signal') as send:
                        marker.write_text(str(os.getpid()))
                        with self.assertRaisesRegex(RuntimeError, 'unexpected namespace probe children'):
                            close(runtime)
                        marker.write_text(str(child.pid))
                        with self.assertRaisesRegex(RuntimeError, 'child identity uncertain'):
                            close(runtime)
                        send.assert_not_called()
                        self.assertIsNone(child.poll())
                finally:
                    child.communicate(b'continue\\n', timeout=10)
                self.assertEqual(0, child.returncode)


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
        with tempfile.TemporaryDirectory() as tmp:
            result = self.reject(['--provider', 'bmf', '--bmf-runtime-root', tmp, '--timeline-operation-editing'])
            self.assertIn('the bmf scenario does not exercise the operation-editing', result.stderr)

    def test_preflight_and_launch_reject_the_same_invalid_distribution(self):
        import json
        with tempfile.TemporaryDirectory() as directory:
            root = self.fake_runtime(directory)
            manifest = root / 'runtime-manifest.properties'
            pinned = manifest.read_text()
            for candidate, data, reason in (
                (root / '..' / root.name, pinned, 'real directory'),
                (root, pinned.replace('0.2.0', '0.3.0'), 'pinned versions'),
                (root, pinned.replace(BMF_SOURCE, '0' * 64), 'pinned distribution'),
                (root, pinned.replace(BMF_BUNDLE, '0' * 64), 'pinned distribution'),
            ):
                with self.subTest(reason=reason):
                    manifest.write_text(data)
                    probe = subprocess.run(
                        [sys.executable, '-IB', str(ENTRY), 'preflight', '--level', 'l3', '--provider',
                         'bmf', '--bmf-runtime-root', str(candidate), '--json'],
                        env={'PATH': '/usr/bin:/bin'}, capture_output=True, timeout=15, text=True)
                    self.assertEqual(1, probe.returncode, probe.stderr)
                    report = json.loads(probe.stdout)['bmf_runtime']
                    self.assertEqual('NOT_RUN', report['certificate'])
                    self.assertIn(reason, report['blockers'][0])
                    result = self.reject(['--provider', 'bmf', '--scenario', 'single-video-no-audio',
                                          '--bmf-runtime-root', str(candidate)])
                    self.assertIn(report['blockers'][0], result.stderr)

    def test_bundle_is_reread_and_incomplete_runtime_is_refused_before_hashing(self):
        import runpy
        check = runpy.run_path(str(ENTRY.parent / '_local_validation/render_stack.py'))['bmf_runtime']
        with tempfile.TemporaryDirectory() as directory:
            root = self.fake_runtime(directory)
            library = root / 'output/bmf/lib/libbuiltin_modules.so'
            path, first = check(root)
            self.assertIsNone(path)
            self.assertEqual('FAIL', first['certificate'])
            library.write_bytes(b'changed')
            self.assertNotEqual(first['digest'], check(root)[1]['digest'])
            library.rename(library.with_suffix('.absent'))
            path, report = check(root)
            self.assertIsNone(path)
            self.assertIn('incomplete', report['blockers'][0])
            self.assertIsNone(report['digest'])

class PgDecisionTest(unittest.TestCase):
    def setUp(self):
        import runpy
        self.suite = runpy.run_path(str(ROOT/'scripts/dev/_local_validation/postgres_suite.py'))
        self.targets = self.suite['inventory'](ROOT)

    def test_external_temporal_is_selected_only_by_dependent_cases(self):
        needs = self.suite['needs_temporal']
        self.assertTrue(needs(self.targets))
        self.assertFalse(needs([]))
        self.assertEqual({target.rsplit('.', 1)[1] for target in self.targets if needs([target])}, {
            'PlatformFfmpegWorkerApplicationTemporalRoleContextTest',
            'WorkflowFoundationIntegrationTest', 'WorkflowProductionAssemblyTest',
        })
        both = [self.targets[0], 'com.example.platform.runtime.WorkflowProductionAssemblyTest']
        self.assertTrue(needs(both))
        self.assertTrue(needs(reversed(both)))

    def test_wrong_archive_selection_rejects_before_allocation(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp)/'unallocated'
            args = [sys.executable, '-IB', str(ENTRY), 'e2e', '--output', str(output),
                    '--offline', '--pg18-only', '--postgres-archive', 'unused']
            for extra, expected in (
                (['--pg18-mode', 'full'], 'require the offline --temporal-archive'),
                (['--pg18-mode', 'targeted', '--pg18-target', self.targets[0],
                  '--temporal-archive', 'unused'], 'no selected PG18 test requires'),
                (['--pg18-mode', 'targeted', '--pg18-target', self.targets[0], '--pg18-target',
                  'com.example.platform.workflow.WorkflowFoundationIntegrationTest'],
                 'require the offline --temporal-archive'),
            ):
                result = subprocess.run(args + extra, capture_output=True, timeout=15, text=True)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(expected, result.stderr)
                self.assertFalse(output.exists())

    def test_temporal_readiness_and_closure_need_empty_workflow_evidence(self):
        import runpy
        from unittest.mock import Mock, patch
        check = runpy.run_path(str(ROOT/'scripts/dev/_local_validation/render_stack.py'))['require_idle_test_namespace']
        busy = '[{"execution": "pending"}]'
        def observe(stage, *responses):
            cmd = Mock(side_effect=responses)
            check(['podman'], {}, 'owned', cmd, stage)
            self.assertEqual(len(responses), cmd.call_count)
            self.assertEqual(['podman','exec','owned','temporal','--address','127.0.0.1:7233',
                              '--namespace','default'], cmd.call_args.args[1][:8])
        with patch('time.sleep'):
            observe('before', RuntimeError('not ready'), '[]')
            observe('after', busy, '{"executions":[]}')
            for stage, values in [('before', [busy]), ('after', [RuntimeError('lost')]),
                                  ('after', [busy]*40), ('before', ['malformed'])]:
                with self.assertRaises((RuntimeError, ValueError)):
                    observe(stage, *values)

    def test_full_and_targeted_keep_original_positions(self):
        plan = self.suite['plan']
        self.assertEqual(('full', list(enumerate(self.targets))), plan(ROOT))
        self.assertEqual(plan(ROOT), plan(ROOT, None, 'full'))
        for slots in ([1], [0, 1, len(self.targets)-1]):
            self.assertEqual(('targeted', [(i, self.targets[i]) for i in slots]),
                             plan(ROOT, [self.targets[i] for i in reversed(slots)], 'targeted'))

    def test_both_public_entries_require_verified_pg_cases_and_resource_closure(self):
        import json, runpy
        from unittest.mock import Mock
        read = runpy.run_path(str(ENTRY))['verified_pg_receipt']
        target = self.targets[1]
        cases = ['verified case']
        verify = Mock(return_value=cases)
        suite = dict(self.suite, verified_cases=verify)
        row = dict(target=target, passed=True, cases=cases, scratch_identity="1:2:3:4", released_database_bytes=1)
        data = dict(executor_closed=True, scope='targeted', targets=[row], passed=True)
        closed = dict(result='PASS', remaining_containers=[], remaining_volumes=[])
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp)
            folder = output/'04-tests/pg18'
            folder.mkdir(parents=True)
            def run(receipt, cleanup=closed):
                (folder/'result.json').write_text(json.dumps(receipt))
                (output/'cleanup.json').write_text(json.dumps(cleanup))
                return read(output, suite, [target], 'targeted')
            self.assertEqual([row], run(data))
            verify.assert_called_once_with(folder/'s1', 1, target)
            for invalid in (dict(data, executor_closed=False), dict(data, targets=[]),
                            dict(data, targets=[dict(row, cases=['invented'])]),
                            dict(data, targets=[dict(row, released_database_bytes=0)]),
                            dict(data, targets=[dict(row, scratch_identity='')])):
                with self.assertRaises(ValueError):
                    run(invalid)
            for field in ('remaining_containers', 'remaining_volumes'):
                with self.assertRaises(ValueError):
                    run(data, dict(closed, **{field: ['unclosed']}))
            verify.return_value = []
            with self.assertRaises(ValueError):
                run(data)
            (folder/'result.json').write_text(json.dumps(dict(data, scope='not_applicable', targets=[],
                    impact='services-readiness', verdict='NOT_APPLICABLE', passed=None)))
            self.assertEqual([], read(output, suite, None, 'not_applicable', 'services-readiness'))
            with self.assertRaises(ValueError):
                read(output, suite, None, 'not_applicable', 'ui-rehearsal')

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
            rel = Path('foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt')
            (root/rel).parent.mkdir(parents=True)
            (root/rel).write_text((ROOT/rel).read_text().replace(
                'H7V2CanonicalOwnershipInvariantTest#saveRevisionCanonicalReloadHasExactContentDigest',
                'H7V2CanonicalOwnershipInvariantTest#other'))
            (root/'applications').mkdir()
            (root/'applications/platform-app').symlink_to(ROOT/'applications/platform-app', target_is_directory=True)
            with self.assertRaisesRegex(ValueError, 'method coverage'):
                self.suite['inventory'](root)

    def test_missing_cross_project_target_fails_full(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for module in ('applications/platform-app', 'modules/assets/artifact-module'):
                (root/module).parent.mkdir(parents=True, exist_ok=True)
                (root/module).symlink_to(ROOT/module, target_is_directory=True)
            rel = Path('foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt')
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

    def test_pg_job_requires_kernel_completion_before_fencing(self):
        import json
        proof = dict(complete=True, job_identity='child', admission_closed=True,
                     kernel_wait='ECHILD', authority='linux-subreaper-waitpid', exit_code=0)
        with tempfile.TemporaryDirectory() as tmp:
            for update in (None, dict(authority='observer'), dict(job_identity='other'),
                           dict(kernel_wait='timeout'), dict(exit_code=False)):
                result = dict(state='COMPLETE', executor_closed=True, identity='child',
                              proof=proof | update if update else None)
                (Path(tmp)/'result.json').write_text(json.dumps(result))
                with self.assertRaisesRegex(RuntimeError, 'completion uncertain'):
                    self.suite['verified_cases'](Path(tmp))

    def test_cleanup_requires_closed_suite_even_on_failure(self):
        import json
        import runpy
        from unittest.mock import patch
        folder = ENTRY.parent/'_local_validation'
        close = runpy.run_path(str(folder/'close_multitrack_runtime.py'))['close']
        with tempfile.TemporaryDirectory() as tmp, patch.object(sys, 'path', [str(folder), *sys.path]):
            root = Path(tmp)
            result = root/'04-tests/pg18/result.json'
            result.parent.mkdir(parents=True)
            commands = []

            def command(name, *args, **kwargs):
                commands.append(name)
                return ''

            for closed in (None, False, 1):
                if closed is not None:
                    result.write_text(json.dumps(dict(executor_closed=closed)))
                with self.assertRaisesRegex(RuntimeError, 'retain resources'):
                    close([], {}, root, 'owned', 'volume', None, command)
                self.assertEqual([], commands)
                self.assertEqual('BLOCKED', json.loads((root/'cleanup.json').read_text())['result'])
            result.write_text(json.dumps(dict(executor_closed=True, passed=False)))
            close([], {}, root, 'owned', 'volume', None, command)
            self.assertIn('multitrack-container-inventory', commands)
            self.assertEqual('PASS', json.loads((root/'cleanup.json').read_text())['result'])
            self.assertFalse(json.loads(result.read_text())['passed'])

    @staticmethod
    def local_owner():
        cid = 'a' * 64
        binding = {'launch': 'local-validation', 'container_id': cid}
        admin = ['podman', 'exec', '-i', '--user', 'postgres', cid, 'psql', '-X', '-v',
                 'ON_ERROR_STOP=1', '-U', 'mp_owner', '-d', 'mp_f8']
        return binding, admin

    def test_scratch_scope_rejects_other_runtime_admin_or_attempt(self):
        binding, admin = self.local_owner()
        for data, args, slot in (({}, admin, 0), (dict(binding, launch='foreign'), admin, 0),
                                 (dict(binding, container_id='b'*64), admin, 0),
                                 (binding, admin[:-1]+['application'], 0),
                                 (binding, admin, False), (binding, admin, -1),
                                 (binding, admin, '0-other')):
            with self.assertRaisesRegex(RuntimeError, 'unbound'):
                self.suite['attempt_scope'](data, args, slot)

    def test_scratch_release_needs_success_zero_sessions_and_exact_catalog_identity(self):
        import json
        from unittest.mock import patch
        execute = self.suite['run_postgres_suite']
        binding, admin = self.local_owner()
        for fault in ('initial', 'changed', 'failed', 'ambiguous', 'none'):
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                (root/'04-tests').mkdir()
                (root/'07-runtime/private-correction').mkdir(parents=True)
                calls = []
                def command(name, args, input=None, **kwargs):
                    calls.append(name)
                    if name == 'suite-create-s7':
                        return '' if fault == 'initial' else '123:456:789:101'
                    if name == 'suite-fence-s7':
                        self.assertIn('123:456:789:101', input)
                        self.assertLess(input.index('\\gset'), input.index('ALTER ROLE'))
                        if fault == 'changed':
                            raise RuntimeError('identity changed')
                    if name == 'suite-zero-s7':
                        return '0'
                    if name == 'suite-release-s7':
                        self.assertEqual('suite-zero-s7', calls[-2])
                        self.assertEqual(admin + ['-qAt'], args)
                        for term in ("'123:456:789:101'", "d.datname='mp_f8_pgsuite_s7'",
                                     "r.rolname='mp_test_pgsuite_s7'", 'NOT d.datallowconn',
                                     'NOT r.rolcanlogin', 'datid=d.oid OR usesysid=r.oid'):
                            self.assertIn(term, input.split('\\gset')[0])
                        self.assertIn('\\gset\nDROP DATABASE mp_f8_pgsuite_s7;', input)
                        self.assertNotIn('FORCE', input)
                        return '1\n2' if fault == 'ambiguous' else '8192'
                cases = [] if fault == 'failed' else ['ok']
                with patch.dict(execute.__globals__, plan=lambda *_: ('targeted', [(7, 'sample')]),
                                verified_cases=lambda *_: cases):
                    if fault in ('initial', 'changed', 'ambiguous'):
                        with self.assertRaisesRegex(RuntimeError, 'creation identity|identity changed|unconfirmed'):
                            execute(root, ROOT, binding, admin, {}, command)
                        self.assertFalse((root/'04-tests/pg18/result.json').exists())
                    else:
                        self.assertEqual(bool(cases), execute(root, ROOT, binding, admin, {}, command))
                        receipt = json.loads((root/'04-tests/pg18/result.json').read_text())
                        row, = receipt['targets']
                        self.assertEqual(bool(cases), row['passed'])
                        self.assertEqual(8192 if cases else None, row.get('released_database_bytes'))
                self.assertEqual(int(fault in ('none', 'ambiguous')), calls.count('suite-release-s7'))

    def test_unsettled_session_prevents_suite_receipt(self):
        from unittest.mock import patch
        execute = self.suite['run_postgres_suite']
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'04-tests').mkdir()
            (root/'07-runtime/private-correction').mkdir(parents=True)
            with patch.dict(execute.__globals__, plan=lambda *_: ('targeted', [(0, 'sample')]),
                            verified_cases=lambda *_: ['ok']), patch('time.sleep'):
                with self.assertRaisesRegex(RuntimeError, 'still in use'):
                    binding, admin = self.local_owner()
                    def occupied(name, *args, **kwargs):
                        self.assertNotIn('release', name)
                        return '123:456:789:101' if name.startswith('suite-create-') else '1'
                    execute(root, ROOT, binding, admin, {}, occupied)
            with self.assertRaisesRegex(RuntimeError, 'completion unknown'):
                self.suite['require_suite_closed'](root)
            self.assertTrue((root/'07-runtime/private-correction/mp_test_pgsuite_s0-password').exists())

    def test_missing_receipt_blocks(self):
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(FileNotFoundError):
            self.suite['verified_cases'](Path(tmp))

class BindingEvidenceTest(unittest.TestCase):
    @staticmethod
    def encode(*fields):
        return ''.join(f'{len(value.encode())}:{value}' for value in fields)

    def setUp(self):
        import base64
        import runpy
        self.reader = runpy.run_path(str(ENTRY.parent/'_local_validation/binding_selection.py'))
        self.catalog = []
        for name, version in [('bmf.cpu.v1', '1.2.0'), ('ffmpeg.cpu.native-pull.v1', '1.3.0')]:
            pin = self.encode('ProviderBindingPin', 'providerId', name.split('.')[0], 'implementationId',
                              name, 'version', version, 'contractVersion', 'v', 'profileReference', 'p', '1', '裁剪')
            candidate = self.encode('p25a.provider-candidate.v3', 'bindingPin', pin, 'descriptor', 'd',
                                    'executionContract', 'e', 'capabilityProfile', 'p', 'staticCompatibility', 's')
            self.catalog.append(base64.b64encode(candidate.encode()).decode())
        self.catalog.sort()

    def payload(self, policy='13:bmf', count='2'):
        return self.encode('binding-selection-v1', 'policy', self.encode('bmf-preferred-homogeneous-v1') + policy,
                           count, *self.catalog)

    def test_selection_includes_both_implementations_under_each_policy(self):
        for tag, expected in [('13:bmf', 'bmf'), ('16:ffmpeg', 'ffmpeg'), ('0', None)]:
            restriction, text, pins = self.reader['selection'](self.payload(tag))
            self.assertEqual(expected, restriction)
            self.assertIn('裁剪', text)
            self.assertEqual({('bmf.cpu.v1', '1.2.0'), ('ffmpeg.cpu.native-pull.v1', '1.3.0')}, pins)

    def test_reject_noncanonical_order_framing_and_missing_provider(self):
        payload = self.payload()
        bad = [payload + '0:', '0' + payload, self.payload(count='02'), payload[:-1]]
        self.catalog.reverse()
        bad.append(self.payload())
        self.catalog.pop()
        bad.append(self.payload(count='1'))
        for value in bad:
            with self.assertRaises(AssertionError):
                self.reader['selection'](value)

    def test_bytes_hashes_and_graph_reference_must_agree(self):
        import hashlib
        bound = dict(plan='计划', candidates=self.payload(), plan_ref='ref', expected_etg_digest='c'*64)
        for key in ['plan', 'candidates']:
            raw = bound[key].encode()
            bound[key + '_bytes'] = len(raw)
            bound[key + '_sha256'] = hashlib.sha256(raw).hexdigest()
        bound.update(plan_digest=bound['plan_sha256'], candidate_set_digest=bound['candidates_sha256'])
        graph = dict(plan_ref='ref', plan_digest=bound['plan_digest'], graph_digest='c'*64)
        verify = self.reader['verified_binding']
        self.assertEqual(('bmf', '计划'), verify(bound.copy(), graph)[:2])
        for key, value in bound.items():
            with self.subTest(key=key), self.assertRaises(AssertionError):
                verify({**bound, key: value + (1 if isinstance(value, int) else 'x')}, graph)
        with self.assertRaises(ValueError):
            self.reader['binding_sql']("rj_'")


class RenderDeliveryTest(unittest.TestCase):
    def setUp(self):
        import hashlib
        import runpy
        self.module = runpy.run_path(str(ENTRY.parent/'_local_validation/render_delivery.py'))
        self.job = 'rj_' + 'a'*32
        self.body = b'private test bytes'
        self.master = dict(id='master', state='AVAILABLE', kind='RENDER_MASTER', bytes=len(self.body),
                           digest=hashlib.sha256(self.body).hexdigest())
        self.facts = dict(job=dict(id=self.job, status='COMPLETED', timeline_revision_id='rev'),
                          graph_execution=dict(final_artifact_id='master', failure_code=None),
                          artifacts=[dict(kind='DERIVED_MEDIA'), self.master])

    def completed(self):
        import json
        replies = iter(['COMPLETED', json.dumps(self.facts)])
        return self.module['completed_render'](lambda sql: next(replies), self.job, 'rev', 1)

    def test_master_requires_graph_reference(self):
        self.assertEqual((self.facts, self.master), self.completed())
        for invalid in [None, [], [self.facts['graph_execution']], dict(final_artifact_id=None)]:
            self.facts['graph_execution'] = invalid
            with self.assertRaisesRegex(AssertionError, 'missing graph result'):
                self.completed()

    def test_only_available_unique_master_on_the_pinned_revision(self):
        from unittest.mock import patch
        for record, updates in [(self.master, dict(id='other')), (self.master, dict(state='QUARANTINED')),
                                (self.facts['job'], dict(timeline_revision_id='other')),
                                (self.facts['graph_execution'], dict(failure_code='FAILED')),
                                (self.facts, dict(artifacts=[self.master, self.master]))]:
            with patch.dict(record, updates), self.assertRaises(AssertionError):
                self.completed()

    def test_equal_bytes_are_not_interchangeable_across_attempts(self):
        from unittest.mock import patch
        graph = dict(final_artifact_id='master', expected_artifact_id='master', failure_code=None,
                     final_task_id='encode', task_attempt_id='a2', task_generation=12)
        facts = dict(graph_execution=graph, artifacts=[], attempts=[], assignments=[], completions=[])
        source = previous = dict(id='source', digest='b'*64, bytes=2)
        stages = []
        for i, op in enumerate(['decode', 'composite', 'encode']):
            output = self.master.copy() if i == 2 else dict(self.master, id=str(i), kind='DERIVED_MEDIA')
            key = dict(task=op, attempt='a' + str(i), generation=10+i)
            facts['artifacts'].append(output)
            facts['attempts'].append(dict(key, state='SUCCEEDED'))
            facts['assignments'].append(key)
            facts['completions'].append(dict(key, artifact=output['id']))
            stages.append(dict(taskId=op, attemptId=key['attempt'], generation=10+i,
                               operation=op, inputArtifactId=previous['id'], inputContentDigest=previous['digest'],
                               inputBytes=previous['bytes'], producedBytes=output['bytes'],
                               stagedBytes=output['bytes'], stagedDigest=output['digest']))
            previous = output
        verify = self.module['committed_chain']
        self.assertEqual(self.master, verify(facts, stages[::-1], source, 'master'))
        for row, override in [
                (facts['completions'][0], dict(artifact='1')), (facts['assignments'][0], dict(generation=22)),
                (facts['attempts'][0], dict(state='FAILED')), (graph, dict(task_attempt_id='a1')),
                (facts['artifacts'][0], dict(state='QUARANTINED')), (stages[1], dict(stagedBytes=4)),
                (stages[2], dict(inputArtifactId='0')), (stages[1], dict(stagedDigest='0'*64)),
                (stages[2], dict(operation='decode')), (stages[0], dict(taskId='foreign'))]:
            with self.subTest(override=override), patch.dict(row, override), self.assertRaises(AssertionError):
                verify(facts, stages, source, 'master')

    def test_private_receipt_and_bytes_remain_bound(self):
        import contextlib
        import io
        import json
        from unittest.mock import patch
        view = dict(deliveryId='dlv_' + 'a'*32, projectId='project-fr-e2e', sourceRenderJobId=self.job,
                    timelineRevisionId='rev', artifactId=self.master['id'], status='READY', resultPath='result')

        def reply(status, data):
            stream = io.BytesIO(data)
            stream.headers = {"Content-Type": "video/mp4"}
            stream.status = status
            return stream

        def launch(argv, **kwargs):
            self.assertEqual(['sandbox', '/usr/bin/python3', '-IB'], argv[:3])
            self.module['fetch'](*argv[-4:])

        with tempfile.TemporaryDirectory() as tmp, contextlib.chdir(tmp), \
                patch('subprocess.run', side_effect=launch), patch('urllib.request.urlopen') as http:
            root = Path.cwd()
            Path('binding.json').write_text(json.dumps(dict(scratch=tmp, network_namespace='fixture')))
            with self.assertRaisesRegex(RuntimeError, 'binding required'):
                self.module['fetch']('split-delivery', self.job, 'rev', self.master['id'])
            http.assert_not_called()
            Path('token').write_text('fixture')
            created = json.dumps(view).encode()
            with patch('os.readlink', return_value='fixture'):
                for key, (video, receipt) in self.module['OUTPUTS'].items():
                    replay = key == self.module['REPLAY_KEY']
                    replies = [reply(201, created)]
                    if replay:
                        replies.append(reply(200, created))
                    http.side_effect = replies + [reply(200, created), reply(200, self.body)]
                    result, path = self.module['download'](['sandbox'], {}, root, key, self.job, 'rev', self.master)
                    self.assertEqual(root/video, path)
                    self.assertEqual(self.body, path.read_bytes())
                    self.assertEqual(result, json.loads((root/receipt).read_text()))
                    self.assertEqual(key, http.call_args_list[-3].args[0].get_header('Idempotency-key'))
                    if replay:
                        self.assertEqual(result['repeatCreateHttp'], 200)
                        self.assertEqual(result['contentType'], 'video/mp4')
                        self.assertEqual(http.call_args_list[-4].args[0].data, http.call_args_list[-3].args[0].data)
                        self.assertEqual(key, http.call_args_list[-4].args[0].get_header('Idempotency-key'))
                http.side_effect = [reply(201, created), reply(200, b'{"deliveryId":"wrong"}')]
                with self.assertRaisesRegex(AssertionError, 'delivery idempotency'):
                    self.module['fetch'](self.module['REPLAY_KEY'], self.job, 'rev', self.master['id'])
                key = 'split-delivery'
                for field in ('artifactId', 'timelineRevisionId', 'sourceRenderJobId', 'deliveryId', 'projectId'):
                    http.side_effect = [reply(201, created), reply(200, json.dumps(view | {field: 'other'}).encode())]
                    with self.assertRaises(AssertionError):
                        self.module['fetch'](key, self.job, 'rev', self.master['id'])
                for data in (b'x'*len(self.body), self.body[:-1]):
                    http.side_effect = [reply(201, created), reply(200, created), reply(200, data)]
                    with self.assertRaises(AssertionError):
                        self.module['download'](['sandbox'], {}, root, key, self.job, 'rev', self.master)


if __name__=='__main__':
    unittest.main()
