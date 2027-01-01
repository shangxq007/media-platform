"""Local database opt-in must not open the controller's host database or Secret."""
from pathlib import Path
import json
import os
import tempfile
import unittest
from unittest.mock import patch
from controlled_launch import birth,EXECUTOR
from state import PolicyError
import local_pg18
from local_runtime import local_test_options

class LocalAdmission(unittest.TestCase):
    def test_host_network_binding_rejected_before_password_or_output(self):
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary);binding=root/'binding.json'
            data=dict(container_id='a'*64,identity=birth(os.getpid()),
                      network_namespace=os.readlink('/proc/self/ns/net'),
                      user_namespace=os.readlink('/proc/self/ns/user'),
                      source=str(EXECUTOR.parents[2]),runtime_dirs=[],ca=str(root/'ca'),
                      scratch=str(root/'scratch'),run='local',attempt='a1',launch='a'*32)
            binding.write_text(json.dumps(data));binding.chmod(0o600)
            output=root/'not-created'
            with patch.object(local_pg18,'private_file',side_effect=AssertionError('password must not be read')) as secret:
                with self.assertRaisesRegex(PolicyError,'host network'):
                    local_pg18.execute(binding,root/'secret',root/'classpath',output)
                secret.assert_not_called()
            self.assertFalse(output.exists())

    def test_missing_completion_is_failure_even_when_observer_closes(self):
        from unittest.mock import Mock
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            binding=dict(container_id='a'*64, network_namespace='net:[fixture]',
                         source=str(root), runtime_dirs=[], ca=str(root/'ca'), run='local', attempt='a1')
            cp=root/'cp'
            cp.write_text(str(root))
            secret=root/'secret'
            secret.write_text('synthetic-only')
            secret.chmod(0o600)
            job=Mock(output='',stderr_output='')
            job.start.return_value='child'
            job.observe.return_value=dict(reachable=True,complete=True,wait_result='ECHILD')
            job.confirm_complete.return_value=None
            job.close.return_value=True
            out=root/'result'
            with patch.multiple(local_pg18, protected_json=lambda _:binding, sandbox_prefix=lambda _:[],
                                ProcessJob=lambda *_:job, tree_digest=lambda _: 'fixture'), \
                    patch('cli.manifest',return_value=b'fixture'):
                self.assertEqual(1,local_pg18.execute(root/'binding',secret,cp,out))
            job.close.assert_called_once_with()
            result=json.loads((out/'result.json').read_text())
            self.assertTrue(result['executor_closed'])
            self.assertEqual('QUARANTINED',result['state'])
            self.assertIsNone(result['proof'])

    def test_local_options_are_limited_to_exact_worker_and_workflow_targets(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = EXECUTOR.parents[2]
            inventory = (source / 'foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt')
            entries = inventory.read_text().splitlines()
            slot = entries.index('local com.example.platform.runtime.render.WorkerRenderIntegrationIT')
            registration = entries.index('local com.example.platform.runtime.P0_5WorkflowActivityRegistrationTest')
            role = entries.index('local com.example.platform.runtime.PlatformFfmpegWorkerApplicationTemporalRoleContextTest')
            workflows = {entries.index('local com.example.platform.workflow.WorkflowFoundationIntegrationTest'),
                         entries.index('local com.example.platform.runtime.WorkflowProductionAssemblyTest')}
            root = Path(tmp).resolve()
            binding = dict(run='pgsuite', attempt='s' + str(slot), source=str(source), runtime_dirs=[str(root)])
            self.assertEqual([], local_test_options(dict(binding, run='canon')))
            self.assertEqual([], local_test_options(dict(binding, attempt='s' + str(slot + 1))))
            self.assertEqual([], local_test_options(dict(binding, attempt='s0' + str(role))))
            with self.assertRaisesRegex(PolicyError, 'unique'):
                local_test_options(binding)
            (root / '_platform-app/classes/java/test').mkdir(parents=True)
            runtime = root / '_ffmpeg-provider-module/ffmpeg-runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl'
            with self.assertRaisesRegex(PolicyError, 'missing'):
                local_test_options(binding)
            runtime.mkdir(parents=True)
            (runtime / 'ffmpeg').touch(mode=0o700)
            with self.assertRaisesRegex(PolicyError, 'tool'):
                local_test_options(binding)
            (runtime / 'ffprobe').touch(mode=0o700)
            self.assertEqual(['--tmpfs', '/usr/local', '--ro-bind', str(runtime),
                              '/usr/local/lib/media-platform/ffmpeg', '--remount-ro', '/usr/local'],
                             local_test_options(binding))
            self.assertEqual(local_test_options(binding),
                             local_test_options(dict(binding, attempt='s' + str(registration))))
            for n in range(len(entries)):
                expected = []
                if n in workflows:
                    expected = ['--setenv', 'EP07_TEMPORAL_TARGET', '127.0.0.1:7233']
                elif n in {slot, registration, role}:
                    expected = local_test_options(binding)
                    if n == role:
                        expected += ['--setenv', 'FFMPEG_WORKER_CONTEXT', 'true', '--setenv', 'TEMPORAL_NAMESPACE', 'default']
                self.assertEqual(expected, local_test_options(dict(binding, attempt=f's{n}')))
            with self.assertRaisesRegex(PolicyError, 'unique'):
                local_test_options(dict(binding, runtime_dirs=[str(root), str(root)]))
            (runtime / 'ffprobe').rename(runtime / 'other')
            (runtime / 'ffprobe').symlink_to(runtime / 'other')
            with self.assertRaisesRegex(PolicyError, 'tool'):
                local_test_options(binding)
            runtime.rename(runtime.parent / 'moved')
            runtime.symlink_to(runtime.parent / 'moved', target_is_directory=True)
            with self.assertRaisesRegex(PolicyError, 'redirected'):
                local_test_options(binding)

    def test_secret_input_requires_private_regular_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary);p=root/'secret';p.write_text('synthetic');p.chmod(0o644)
            with self.assertRaises(PolicyError):local_pg18.private_file(p)
            p.chmod(0o600);self.assertEqual(p,local_pg18.private_file(p))
            link=root/'link';link.symlink_to(p)
            with self.assertRaises(PolicyError):local_pg18.private_file(link)
