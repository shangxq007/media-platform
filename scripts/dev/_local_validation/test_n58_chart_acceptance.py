"""Guard the original N58 chart oracle against exceptions and partial reports."""
import copy
import unittest

from n58_chart_acceptance import score


class ChartAcceptanceTest(unittest.TestCase):
    def setUp(self):
        self.initial = {
            'thresholds': {'chartPatchInteriorMaxAbsChannelToDecodedSource': 5,
                           'chartPatchInteriorMaxAbsChannelToIdealAuthored': 7,
                           'chromeDecodedPlaybackVsIndependentDecoderPatchMaxChannel': 4},
            'patches': [{'name': 'blue', 'rgb': [41, 78, 213], 'interior': [264, 184, 296, 216]}],
            'files': {}, 'control': {},
        }
        for name in ('tagged709.mp4', 'full709.mp4', 'untagged.mp4', 'still.jpg'):
            self.add(self.initial, name)
        self.extended = copy.deepcopy(self.initial)
        self.add(self.extended, 'partial601.mp4')
        self.chart = {name: {'identity': name, 'patches': [{'name': 'blue', 'values': {
            'source': [40, 77, 213], 'authored': [41, 78, 213], 'independentControl': [39, 76, 212],
            'ChromePreview': [41, 78, 208], 'BmfDecoded': [38, 75, 211], 'ChromePlayback': [39, 76, 210],
        }}]} for name in self.extended['control']}

    @staticmethod
    def add(ref, name):
        ref['files'][name] = name
        ref['control'][name] = {'independentlyDecodedInput': {'blue': [40, 77, 213]},
                                'independentEncodedControl': {'blue': [39, 76, 212]}}

    def test_exact_limit_and_all_stages_are_included(self):
        result = score(self.chart, self.initial, self.extended)
        self.assertEqual(('PASS', 35), (result['status'], result['total']))

    def test_reviewed_n58_failure_remains_visible_for_both_709_inputs(self):
        for name in ('tagged709.mp4', 'full709.mp4'):
            self.chart[name]['patches'][0]['values']['ChromePreview'] = [41, 78, 206]
        result = score(self.chart, self.initial, self.extended)
        self.assertEqual('FAIL', result['status'])
        self.assertEqual({'tagged709.mp4', 'full709.mp4'}, {f['source'] for f in result['failures']})
        for failure in result['failures']:
            self.assertEqual(('blue', 'ChromePreview', 7, 5), (
                failure['patch'], failure['stage'], failure['maxChannelDifference'], failure['limit']))

    def test_missing_patch_and_changed_tolerances_are_errors(self):
        self.chart['partial601.mp4']['patches'].clear()
        with self.assertRaisesRegex(ValueError, 'missing, duplicate'):
            score(self.chart, self.initial, self.extended)
        self.extended['thresholds']['chartPatchInteriorMaxAbsChannelToDecodedSource'] = 7
        with self.assertRaisesRegex(ValueError, 'original tolerances'):
            score(self.chart, self.initial, self.extended)

    def test_duplicate_patch_and_wrong_source_digest_are_errors(self):
        group = self.chart['full709.mp4']
        group['patches'].append(group['patches'][0])
        with self.assertRaisesRegex(ValueError, 'missing, duplicate'):
            score(self.chart, self.initial, self.extended)
        group['identity'] = 'wrong'
        with self.assertRaisesRegex(ValueError, 'unexpected source digest'):
            score(self.chart, self.initial, self.extended)


if __name__ == '__main__':
    unittest.main()
