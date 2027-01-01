"""Scheduling and process signals for the packaged graph operator."""
import contextlib
from io import StringIO
import os
from pathlib import Path
import sys
import types
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'main/python'))
with patch.dict(sys.modules, {'bmf': types.SimpleNamespace(Module=object),
                              'bmf.builder.ff_filter': types.SimpleNamespace()}):
    from gbmf_v1.multitrack import offset_motion, run_encoder


def picture(start, elapsed='0', animated=True):
    fx = '1;1;1;0;0;0;1;' + elapsed + ';1;0'
    return ['V', start] + ['0'] * 14 + [fx + (';motion=curve' if animated else '')]


class MotionClockTest(unittest.TestCase):
    def test_later_animation_needs_its_own_clock_even_at_local_zero(self):
        self.assertTrue(offset_motion([picture('0'), picture('1')]))
        self.assertTrue(offset_motion([picture('1/24')]))
        self.assertTrue(offset_motion([picture('0', '1/3')]))

    def test_unanimated_offset_and_common_start(self):
        self.assertFalse(offset_motion([picture('0'), picture('1', animated=False)]))
        self.assertFalse(offset_motion([picture('0'), picture('0')]))

    def test_bound_graph_rejection_has_explicit_process_signal(self):
        def rejected():
            raise RuntimeError('basic_string: construction from null is not valid')
        errors = StringIO()
        with contextlib.redirect_stderr(errors), self.assertRaises(SystemExit) as exit_status:
            run_encoder(rejected)
        self.assertEqual(exit_status.exception.code, os.EX_DATAERR)
        self.assertEqual(errors.getvalue().splitlines()[-1], 'MEDIA_GRAPH_REJECTED_V1')

    def test_other_runtime_failures_propagate(self):
        def interrupted():
            raise RuntimeError('output unavailable')
        with self.assertRaisesRegex(RuntimeError, 'output unavailable'):
            run_encoder(interrupted)


if __name__ == '__main__':
    unittest.main()
