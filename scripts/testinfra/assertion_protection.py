"""Exact PG18 assertion inventory shared by offline unit checks and contract A28."""
import hashlib
import json
from pathlib import Path
import runpy

_layout = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'project_paths.py'))

import re


def test_bodies(text):
    """Identify test blocks without treating braces in SQL, strings or comments as code."""
    mask = re.sub(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/',
                  lambda m: ' ' * len(m[0]), text)
    methods = {}
    for match in re.finditer(r'@Test\b(?:(?!@Test\b)[^{])*?\bvoid\s+(\w+)\s*\([^)]*\)[^{]*\{', mask):
        name = match[1]
        if name in methods or '@Disabled' in match[0]:
            raise AssertionError('ambiguous or disabled test ' + name)
        start = match.end() - 1
        depth = 1
        i = start + 1
        while depth:
            depth += (mask[i] == '{') - (mask[i] == '}')
            i += 1
        body = text[start:i]
        methods[name] = (hashlib.sha256(body.encode()).hexdigest(), len(re.findall(r'\bassert\w*\s*\(', body)))
    return methods

CONTRACTS = Path(__file__).parent / 'contracts'


def reviewed_tests(root):
    """Check both historical sets against the reviewed changes, including delegated assertions."""
    def require(ok, item):
        if not ok:
            raise AssertionError('test protection mismatch: ' + item)

    revision = json.loads((CONTRACTS/'test-equivalence.json').read_bytes())['canonical_inventory']
    def baseline(name):
        raw = (CONTRACTS/name).read_bytes()
        require(hashlib.sha256(raw).hexdigest() == revision['inputs'][name], name)
        return json.loads(raw)

    classes = baseline('target-classes.json')
    targets = baseline('target-28.json')
    migrated = baseline('migrated-test-bodies.json')
    require(len(classes) == len({x['path'] for x in classes}) == 6, 'core classes')
    require(len(targets) == len({(t['class'], t['method']) for t in targets}) == 28, 'core targets')
    require(sum(t['assertions'] for t in targets) == 322, 'prior core calls')
    require(len(migrated) == 6 and sum(r['assertions'] for r in migrated) == 93, 'prior migrated calls')
    support = [row['assertion_source'] for row in classes if 'assertion_source' in row]
    require({Path(row['path']).stem for row in support} == {
        'CanonicalRevisionTransactions', 'GenerationLeaseAssertions'}, 'inherited and delegated tests')

    files = {row['path']: row['sha256'] for row in classes + support}
    files.update(revision['files'])
    require(len(files) == 17 and {Path(p).stem for p in files} >= {
        'CanonicalMigrationInventory', 'SourceVisualSnapshotFixture', 'TestDatabaseSchema'
    }, 'fixture and migration owners')
    sources = {}
    for path, expected in files.items():
        raw = (root/_layout['source_path'](path)).read_bytes()
        require(hashlib.sha256(raw).hexdigest() == expected, path)
        sources[Path(path).stem] = raw.decode()

    inventory = []
    revisions = revision['methods']
    used = set()
    for entry in classes + migrated:
        path = entry['path']
        name = Path(path).stem
        methods = test_bodies(sources[name])
        if 'methods' in entry:
            expected = entry['methods']
            require(methods.keys() == expected.keys(), path)
        else:
            expected = {t['method']: t['body_sha256'] for t in targets if t['class'] == name}
            require(len(expected) == entry['selected'], name)
        for method, digest in expected.items():
            key = name + '.' + method
            actual, calls = methods[method]
            if key in revisions:
                item = revisions[key]
                require(digest == item['previous'] and item['reason'] and calls == item['calls'], key)
                digest = item['current']
                used.add(key)
            require(digest == actual, key)
            if 'methods' not in entry:
                require(calls > 0, key)
            inventory.append(dict(path=path, method=method, assertions=calls, body_sha256=actual,
                                  current_class_digest_verified=True, runtime_executed=False))

    require(used == revisions.keys() and len(used) == 9, 'exact reviewed methods')
    require(len(inventory) == 58, '28 original and 30 migrated methods')
    require(sum(x['assertions'] for x in inventory[:28]) == 282, 'direct calls including three inventory delegations')
    require(sum(x['assertions'] for x in inventory[28:]) == 104, 'migrated calls')
    # The three former literal lists now run the same checked loop over all 14 versions.
    for owner, count in [('SchemaEquivalenceVerificationTest', 2), ('H7V2CanonicalOwnershipInvariantTest', 1)]:
        require(sources[owner].count('CanonicalMigrationInventory.assertApplied(') == count, owner)
    require(len(test_bodies(sources['CanonicalRevisionTransactions'])) == 25, 'inherited transaction cases')
    return inventory
