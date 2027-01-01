"""Run with python3 -B. Exercise the packaged production draw method using NumPy."""
import json
import math
import sys
import types
from unittest.mock import patch
import unittest
from fractions import Fraction
from pathlib import Path
import numpy as np

root = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(root / 'providers/bmf-provider-module/src/main/python'))
with patch.dict(sys.modules, {'bmf': types.SimpleNamespace(Module=object)}):
    from gbmf_v1.picture import ShapeMask


class HardMaskTest(unittest.TestCase):
    def test_shared_vectors(self):
        for row in json.loads((root / 'contracts/media/hard-mask-vectors.json').read_text()):
            w, h = row['size']
            x, y = row['pixel']
            image = np.full((h, w, 4), 127, dtype=np.uint8)
            # A held sampled value can be fractional. Static wire coordinates are integers.
            width, height = row['extent']
            for shape in ('RECTANGLE', 'ELLIPSE'):
                for invert in (False, True):
                    with self.subTest(name=row['name'], shape=shape, invert=invert):
                        options = dict(shape=[shape, *row['center'], int(width), height, row['angle'], 0, str(int(invert))],
                                       curves=f'MASK_WIDTH=0@{width}@HOLD', first_local='0', rate='24')
                        alpha = ShapeMask(0, options).draw(image)[y, x, 3]
                        self.assertEqual(alpha, 127 if row[shape.lower()] != invert else 0)

    def test_fractional_fixed_edge(self):
        for mode in ('LINEAR', 'SMOOTHSTEP', 'CUBIC_BEZIER:125000:400000:650000:975000'):
            curves = f'MASK_CENTER_X=0@500000@{mode}|5/24@502501@LINEAR~MASK_WIDTH=0@26250@{mode}|5/24@21248@LINEAR'
            mask = ShapeMask(0, dict(shape=['ELLIPSE', 500000, 501250, 26250, 500000, 0, 0, '0'],
                                               curves=curves, first_local='0', rate='24'))
            image = np.full((400, 800, 4), 255, dtype=np.uint8)
            for frame in range(6):
                mask.clock = Fraction(frame, 24)
                with self.subTest(mode=mode, frame=frame):
                    self.assertEqual(list(mask.draw(image)[200, 409:411, 3]), [255, 0])


if __name__ == '__main__':
    unittest.main()
