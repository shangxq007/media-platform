"""Keep infrastructure boundaries and migrated business test bodies executable."""
from pathlib import Path
import re
import socket
import errno
import unittest

from assertion_protection import reviewed_tests

WORK=Path(__file__).resolve().parents[2]


class Boundaries(unittest.TestCase):
    def test_network_denial_is_actually_inherited(self):
        for family in (socket.AF_INET,socket.AF_INET6,socket.AF_UNIX):
            with self.assertRaises(OSError) as caught:socket.socket(family,socket.SOCK_STREAM)
            self.assertEqual(errno.EPERM,caught.exception.errno)
    def test_no_parallel_container_database_path(self):
        hits=[]
        for path in WORK.rglob('*.java'):
            if re.search(r'^import org\.testcontainers',path.read_text(),re.M):hits.append(str(path.relative_to(WORK)))
        self.assertEqual([],hits)
        for name in ('build.gradle.kts','modules/assets/media-module/build.gradle.kts'):
            self.assertNotIn('org.testcontainers:',(WORK/name).read_text())
        for name in ('scripts/local-test.sh','infra/scripts/local-test.sh','scripts/test/observe-connections.sh','scripts/test/observe-connections-state.sh','scripts/neon'):
            self.assertFalse((WORK/name).exists(),name)
    def test_migrated_business_bodies_match_reviewed_equivalence(self):
        inventory = reviewed_tests(WORK)
        self.assertEqual(30, len(inventory[28:]))
        self.assertTrue(all(not row['runtime_executed'] for row in inventory))

    def test_changed_delegate_or_test_is_rejected(self):
        from unittest.mock import patch
        original = Path.read_bytes
        for name, text in (
            ('CanonicalMigrationInventory', 'V14__event_scope.sql'),
            ('CanonicalMigrationInventory', 'MigrationState.SUCCESS'),
            ('CanonicalMigrationInventory', '-1975529748'),
            ('SchemaEquivalenceVerificationTest', 'CanonicalMigrationInventory.assertApplied'),
            ('CanonicalRevisionTransactions', 'forgedActorCannotSelectCanonicalRevisionAuthor'),
            ('GenerationLeaseAssertions', 'void verify'),
            ('SourceVisualOwnershipIntegrityIT', 'fk_svd_stream_artifact'),
            ('SourceVisualSnapshotFixture', 'TestDatabaseSchema.migrateApplication()'),
            ('SourceVisualDescriptionSnapshotIT', 'SOURCE_VISUAL_SNAPSHOT_CONFLICT'),
            ('SourceVisualDescriptionSnapshotIT', '@Test'),
        ):
            def changed(path):
                data = original(path)
                if path.name == name + '.java':
                    self.assertIn(text.encode(), data)
                    return data.replace(text.encode(), b'', 1)
                return data
            with self.subTest(target=name, change=text), patch.object(Path, 'read_bytes', changed):
                with self.assertRaisesRegex(AssertionError, name + r'\.java'):
                    reviewed_tests(WORK)

if __name__=='__main__':unittest.main(verbosity=2)
