#!/usr/bin/env python3
"""Score every N58 chart path and application stage against the original limits."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import sys

STAGES = ('ChromePreview', 'BmfDecoded', 'ChromePlayback')
SOURCE_LIMIT = 'chartPatchInteriorMaxAbsChannelToDecodedSource'
IDEAL_LIMIT = 'chartPatchInteriorMaxAbsChannelToIdealAuthored'
PLAYBACK_LIMIT = 'chromeDecodedPlaybackVsIndependentDecoderPatchMaxChannel'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def rgb(value, label):
    require(isinstance(value, list) and len(value) == 3 and all(
        type(c) in (int, float) and math.isfinite(c) and 0 <= c <= 255 for c in value),
        f'{label}: expected three 8-bit RGB channel values')
    return value


def score(chart, initial, extension):
    """Use the initial reference for the original sources and only extend its coverage."""
    limits = initial['thresholds']
    for key in (SOURCE_LIMIT, IDEAL_LIMIT, PLAYBACK_LIMIT):
        require(type(limits[key]) in (int, float) and math.isfinite(limits[key]) and 0 <= limits[key] <= 255,
                f'invalid original tolerance: {key}')
    require(extension['thresholds'] == limits and extension['patches'] == initial['patches'],
            'supplement must preserve the original tolerances and patch interiors')
    originals = initial['control']
    controls = extension['control']
    require(all(name in controls and controls[name] == original and
                extension['files'][name] == initial['files'][name] for name, original in originals.items()),
            'supplement must preserve all original input identities and reference RGB values')
    require(set(controls) == {*originals, 'partial601.mp4'}, 'expected originals and partial601.mp4')
    require(set(chart) == set(controls), 'measured chart must cover every original input and partial601.mp4')
    patches = {p['name']: p for p in initial['patches']}
    require(len(patches) == len(initial['patches']) and patches, 'patch names must be unique and nonempty')
    checks = []

    def compare(source, patch, stage, metric, observed, reference):
        delta = [round(abs(a-b), 10) for a, b in zip(observed, reference, strict=True)]
        maximum = max(delta)
        checks.append({'source': source, 'patch': patch, 'stage': stage, 'metric': metric,
                       'observed': observed, 'reference': reference, 'absoluteChannelDifference': delta,
                       'maxChannelDifference': maximum, 'limit': limits[metric], 'pass': maximum <= limits[metric]})

    for source in sorted(controls):
        group = chart[source]
        require(group['identity'] == extension['files'][source], f'{source}: unexpected source digest')
        by_name = {p['name']: p['values'] for p in group['patches']}
        require(set(by_name) == set(patches) and len(group['patches']) == len(patches),
                f'{source}: missing, duplicate or unexpected measured patches')
        for patch, setup in patches.items():
            label = f'{source} {patch}'
            row = by_name[patch]
            reference = rgb(controls[source]['independentlyDecodedInput'][patch], label+' reference')
            ideal = rgb(setup['rgb'], label+' authored')
            require(rgb(row['source'], label+' measured source') == reference and
                    rgb(row['authored'], label+' measured authored') == ideal,
                    f'{label}: measured report does not match the locked reference')
            require(rgb(row['independentControl'], label+' independent control') ==
                    rgb(controls[source]['independentEncodedControl'][patch], label+' fixed control'),
                    f'{label}: measured report does not match the locked x264 control')
            for stage in STAGES:
                values = rgb(row[stage], label+' '+stage)
                compare(source, patch, stage, SOURCE_LIMIT, values, reference)
                compare(source, patch, stage, IDEAL_LIMIT, values, ideal)
            compare(source, patch, 'ChromePlayback', PLAYBACK_LIMIT, row['ChromePlayback'], row['BmfDecoded'])
    failures = [item for item in checks if not item['pass']]
    return {'status': 'FAIL' if failures else 'PASS', 'checks': checks,
            'total': len(checks), 'passed': len(checks)-len(failures), 'failures': failures}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('measurements', type=Path)
    parser.add_argument('initial', type=Path, help='sealed FIXED_REFERENCE_INITIAL.json')
    parser.add_argument('extension', type=Path, help='sealed FIXED_REFERENCE.json with partial601.mp4')
    parser.add_argument('--run', default='candidate')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args(argv)
    read = lambda path: json.loads(path.read_text())
    try:
        report = score(read(args.measurements)['runs'][args.run]['chart'], read(args.initial), read(args.extension))
    except (KeyError, TypeError, ValueError, OSError) as error:
        print(f'Chart input error: {error}', file=sys.stderr)
        return 2
    report['run'] = args.run
    report['originalReferenceSha256'] = hashlib.sha256(args.initial.read_bytes()).hexdigest()
    if args.output:
        args.output.write_text(json.dumps(report, indent=2)+'\n')
    for f in report['failures']:
        print(f"FAIL {f['source']} {f['patch']} {f['stage']} {f['metric']}: "
              f"{f['observed']} vs {f['reference']}; max {f['maxChannelDifference']:g} > {f['limit']:g}")
    print(f"{report['status']} {report['passed']}/{report['total']} chart assertions")
    return int(bool(report['failures']))


if __name__ == '__main__':
    sys.exit(main())
