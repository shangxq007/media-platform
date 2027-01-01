"""Translate stable Gradle identities using the checked-in projectDir declarations."""
from pathlib import Path
import re


def project_paths(root):
    text = (root / 'settings.gradle.kts').read_text()
    ids = [item.lstrip(':') for block in re.findall(r'(?m)^include\(([^)]*)\)', text)
           for item in re.findall(r'"([\w:-]+)"', block)]
    paths = {name: name.replace(':', '/') for name in ids}
    rows = re.findall(r'(?m)^project\(":(.*?)"\)\.projectDir = file\("(.*?)"\)$', text)
    if not ids or len(paths) != len(ids) or len(rows) != text.count('.projectDir') or len(dict(rows)) != len(rows):
        raise ValueError('ambiguous Gradle projects or projectDir declarations')
    for name, directory in rows:
        if name == 'platform-algorithms' and directory == 'foundation/platform-algorithms':
            if ('platform-algorithms:graph', directory + '/graph') not in rows:
                raise ValueError('missing nested graph project')
            continue
        if name not in paths or not re.fullmatch(r'[\w-]+(?:/[\w-]+)+', directory):
            raise ValueError('invalid projectDir mapping')
        paths[name] = directory
    if len(set(paths.values())) != len(paths):
        raise ValueError('duplicate project root')
    return paths


PROJECT_PATHS = project_paths(Path(__file__).resolve().parents[1])
PROJECT_IDS = {directory: name for name, directory in PROJECT_PATHS.items()}


def source_path(path):
    """Translate project-relative paths in historical assertion records, preserving original digests."""
    if str(path).startswith('platform-algorithms/graph/'):
        return PROJECT_PATHS['platform-algorithms:graph'] + str(path)[len('platform-algorithms/graph'):]
    name, sep, tail = str(path).partition('/')
    return PROJECT_PATHS.get(name, name) + sep + tail


def test_roots(root):
    for name, directory in PROJECT_PATHS.items():
        base = root / directory / 'src/test/java'
        if base.is_dir():
            yield name, base
