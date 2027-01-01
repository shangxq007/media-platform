import hashlib
import json
import runpy
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

HERE = Path(__file__).resolve().parent
api = runpy.run_path(str(HERE/'_local_validation/service_images.py'))
guard = runpy.run_path(str(HERE/'storage_guard.py'))


class ReuseTest(unittest.TestCase):
    def test_resolution_never_combines_half_pairs(self):
        env = {'IMAGE_STORE': '/approved', 'IMAGE_INDEX_SHA256': 'a'*64}
        self.assertEqual(api['supply_args'](None, None, env),
                         ['--image-store', '/approved', '--image-index-sha256', 'a'*64])
        for p, d in [('/partial', None), (None, 'a'*64), ('relative', 'b'*64), ('/bad', 'x')]:
            with self.assertRaises(ValueError):
                api['supply_args'](p, d, env)

    def test_checkout_is_read_only_and_metadata_is_private(self):
        import subprocess
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            subprocess.run(['/usr/bin/git', 'init', '-q'], cwd=root, check=True)
            (root/'src').mkdir()
            item = root/'src/input'
            item.write_bytes(b'first')
            subprocess.run(['/usr/bin/git', 'add', 'src/input'], cwd=root, check=True)
            args, first = api['source_view'](root, Path('/work'))
            self.assertEqual(args, ['--tmpfs', '/work', '--ro-bind', str(root/'src'), '/work/src', '--remount-ro', '/work'])
            item.write_bytes(b'changed')
            self.assertNotEqual(first, api['source_view'](root, Path('/work'))[1])
            (root/'src/private').touch()
            split, _ = api['source_view'](root, Path('/work'))
            self.assertEqual(split, ['--tmpfs', '/work', '--dir', '/work/src',
                                     '--ro-bind', str(item), '/work/src/input', '--remount-ro', '/work'])
            item.unlink()
            item.symlink_to(root/'src/private')
            with self.assertRaisesRegex(ValueError, 'redirected'):
                api['source_view'](root, Path('/work'))

    def test_partial_start_reclaims_only_private_owned_volume(self):
        close = runpy.run_path(str(HERE/'_local_validation/close_multitrack_runtime.py'))['close']
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'07-runtime').mkdir()
            api['lifecycle'](root, 'test', 'declare', volume='db')
            with self.assertRaises(FileExistsError):
                api['lifecycle'](root, 'test', 'declare', volume='db')
            names = []
            def command(name, argv, environment):
                names.append(name)
                if name == 'multitrack-owned-volumes':
                    return 'db'
                if name == 'multitrack-volume-owner':
                    return json.dumps([dict(Name='db', Driver='local', Labels={'media-platform.f8-run':owner})])
                return ''
            import sys
            sys.path.insert(0, str(HERE/'_local_validation'))
            try:
                owner = 'neighbor'
                with self.assertRaisesRegex(RuntimeError, 'ownership'):
                    close([], {}, root, 'test', 'db', None, command, before_suite=True)
                self.assertNotIn('multitrack-remove-volume', names)
                owner = 'test'
                close([], {}, root, 'test', 'db', None, command, before_suite=True)
                self.assertEqual(names.count('multitrack-remove-volume'), 1)
            finally:
                sys.path.pop(0)

    def test_nested_test_and_application_scratch_share_only_their_own_build(self):
        verify = api['verify_build']
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            outputs = root/'03-build/outputs'
            outputs.mkdir(parents=True)
            ca = root/'07-runtime/private-correction/ca.crt'
            ca.parent.mkdir(parents=True)
            ca.touch()
            (outputs.parent/'source-identity.json').write_text(json.dumps({'sha256': 'a'*64}))
            for name in ('04-tests/pg18/s1/scratch', '07-runtime/apps-42'):
                scratch = root/name
                scratch.mkdir(parents=True)
                verify([str(outputs)], scratch, 'a'*64, ca)
                with self.assertRaisesRegex(ValueError, 'source changed'):
                    verify([str(outputs)], scratch, 'b'*64, ca)
                with self.assertRaisesRegex(ValueError, 'exactly one'):
                    verify([str(outputs)]*2, scratch, 'a'*64, ca)
                with self.assertRaisesRegex(ValueError, 'another run'):
                    verify([str(outputs)], root, 'a'*64, ca)

            ci = [str(root/'classes'), str(root/'deps')]
            (outputs.parent/'source-identity.json').write_text(json.dumps(dict(
                owner='artifact-isolation', sha256='a'*64,
                inputs=hashlib.sha256(json.dumps(ci).encode()).hexdigest())))
            verify(ci, root/'04-tests', 'a'*64, ca)
            with self.assertRaisesRegex(ValueError, 'isolation inputs'):
                verify(ci[::-1], root/'04-tests', 'a'*64, ca)

    def test_compile_cache_rejects_writes_and_cached_verdicts(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'03-build').mkdir()
            outputs = api['CompileOutputs']
            for generation, digest in [(tmp, None), (None, '1'*64), (tmp, '1'*64)]:
                with self.assertRaises(ValueError):
                    outputs(generation, digest, 'unused', root)
            miss = outputs(None, None, 'unused', root)
            self.assertEqual(miss.flags, ['--no-build-cache'])
            (root/'build.stdout').write_text('> Task :app:test FROM-CACHE\n')
            with self.assertRaisesRegex(ValueError, 'unexpected cached task'):
                miss.receipt(root)

    def test_build_never_reads_service_inputs(self):
        self.assertIsNone(api['resolve'](SimpleNamespace(build_only=True), {}, True))

    def test_writable_source_is_refused_before_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            args = SimpleNamespace(build_only=False, offline=True, image_store=Path(tmp),
                                   image_index_sha256='0'*64)
            with self.assertRaisesRegex(RuntimeError, 'writable image supply'):
                api['resolve'](args, guard, False)
            self.assertFalse(list(Path(tmp).iterdir()))

    def test_source_requires_one_exact_role(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for entry, data in [('images', []), ('layers', [{'id':'layer'}])]:
                index = root/('vfs-'+entry)/(entry+'.json')
                index.parent.mkdir()
                index.write_text(json.dumps(data))
            with self.assertRaisesRegex(ValueError, 'missing or ambiguous'):
                api['source_ids'](root, False)

    def test_no_import_on_hit_and_consumer_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            (out/'07-runtime').mkdir()
            private = out/'private'
            private.mkdir()
            for count in (1, 2):
                lease = object.__new__(api['ImageLease'])
                lease.root = out/'sealed'
                lease.mapping = {'uidmap': [1], 'gidmap': [1]}
                lease.ids = list(api['PAIRS'][0][:count])
                lease.identity = {'images':lease.ids}
                lease.verify = lambda: None
                commands = []
                def command(name, argv, environment):
                    commands.append(dict(name=name, exit_code=0))
                    self.assertFalse({'pull', 'load'} & set(argv))
                    if name=='private-store':
                        return json.dumps(dict(host=dict(security=dict(rootless=True), idMappings=lease.mapping),
                            store=dict(graphRoot=str(private/'storage'),runRoot=str(private/'runroot'),
                                       configFile=str(private/'storage.conf'), graphDriverName='vfs',containerStore={'number':0})))
                    return lease.ids[api['ROLES'].index(argv[-1])]
                api['services'](out, command, {}, private, 'test', lease)
                self.assertEqual(len(commands), 1+2*count)
                receipt = out/'07-runtime/image-source.json'
                self.assertFalse(receipt.exists())
                for i, label in enumerate(('pg', 'temporal')[:count]):
                    ident = str(i+1)*64
                    observed = dict(Id=ident, Image='0'*64, State=dict(Running=True, Pid=42))
                    with self.assertRaisesRegex(ValueError, 'running service'):
                        lease.running(out, i, observed)
                    lease.running(out, i, dict(observed, Image=lease.ids[i]))
                    (out/('create-'+label+'.stdout')).write_text(ident)
                    commands.extend([dict(name='create-'+label, exit_code=0),
                                     dict(name='inspect-'+ident[:12], exit_code=0)])
                (out/'commands.json').write_text(json.dumps(commands))
                lease.verify_receipt(out)
                commands.append(dict(name='load-pg', exit_code=0))
                (out/'commands.json').write_text(json.dumps(commands))
                with self.assertRaisesRegex(ValueError, 'unexpected'):
                    lease.verify_receipt(out)
                receipt.unlink()
                (private/'storage.conf').unlink()

    def test_ordered_dependency_mounts_and_invalidation(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            b = out/'03-build'
            cache = out/'modules-2'
            classes = b/'outputs/classes'
            classes.mkdir(parents=True)
            suffix = Path('files-2.1/group/example/1')/hashlib.sha1(b'9').hexdigest().lstrip('0')/'lib.jar'
            jar = cache/suffix
            jar.parent.mkdir(parents=True)
            jar.write_bytes(b'9')  # 39-digit Gradle address
            cp = b/'platform-app-test-classpath.txt'
            original = str(classes)+':/dependency-supply/modules-2/'+str(suffix)
            cp.write_text(original)
            self.assertEqual(api['runtime_inputs'](out, cache), [str(jar)])
            self.assertEqual(cp.read_text(), str(classes)+':'+str(jar))
            self.assertEqual(list(b.rglob('*.jar')), [])
            cp.write_text(original)
            jar.write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError, 'differs'):
                api['runtime_inputs'](out, cache)
            jar.unlink()
            with self.assertRaises(FileNotFoundError):
                api['runtime_inputs'](out, cache)


if __name__ == '__main__':
    unittest.main()
