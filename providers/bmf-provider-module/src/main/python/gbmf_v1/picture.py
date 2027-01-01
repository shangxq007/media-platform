"""CPU RGBA operators for time-sampled transforms, masks and blending."""
from fractions import Fraction
import math
import bmf

def channel_progress(mode, elapsed, exact=False):
    if elapsed <= 0:
        return 0.
    if elapsed >= 1:
        return 1.
    if mode[0] == 'HOLD':
        return 0.
    if mode[0] == 'LINEAR':
        return elapsed
    if mode[0] == 'SMOOTHSTEP':
        return elapsed * elapsed * (3 - 2 * elapsed)
    x1, y1, x2, y2 = mode[1:]

    if exact:
        # Match the frontend order of operations on authored integer handles.
        x1, y1, x2, y2 = (round(p * 1e6) for p in mode[1:])
        elapsed = float(elapsed.numerator) / float(elapsed.denominator)

    def cubic(t, a, b):
        s = 1 - t
        inner = s * a + t * b
        return t * ((3 * s * inner / 1e6 if exact else 3 * s * inner) + t * t)

    lo, hi = 0., 1.
    for _ in range(56):
        u = (lo + hi) / 2
        if cubic(u, x1, x2) < elapsed:
            lo = u
        else:
            hi = u
    return cubic((lo + hi) / 2, y1, y2)


def channel_sample(keys, time, exact=False):
    number = Fraction if exact else float
    if time <= keys[0][0]:
        return number(keys[0][1])
    for left, right in zip(keys, keys[1:]):
        if time == right[0]:
            return number(right[1])
        if time < right[0]:
            elapsed = (time - left[0]) / (right[0] - left[0])
            progress = channel_progress(left[2], number(elapsed), exact)
            return number(left[1]) + number(right[1] - left[1]) * number(progress)
    return number(keys[-1][1])


def read_channels(text):
    curves = {}
    for channel in filter(None, text.split('~')):
        name, samples = channel.split('=')
        keys = []
        for key in samples.split('|'):
            time, value, easing = key.split('@')
            mode, *points = easing.split(':')
            keys.append((Fraction(time), float(value), (mode, *(int(p) / 1e6 for p in points))))
        curves[name] = keys
    return curves


def load_sampler():
    import os
    import ctypes
    location = os.environ.get('BMF_PICTURE_SAMPLER')
    if not location:
        return None
    fn = ctypes.CDLL(location).bmf_sample_rgba
    fn.argtypes = [ctypes.c_void_p, ctypes.c_ssize_t, ctypes.c_int, ctypes.c_int,
                   ctypes.c_void_p, ctypes.c_int, ctypes.c_int] + [ctypes.c_double] * 9
    fn.restype = None
    return fn

class PictureChannels(bmf.Module):
    def __init__(self, node, options):
        self.clock = Fraction(options['first_local'])
        self.interval = 1 / Fraction(options['rate'])
        self.width, self.height = options['raster']
        self.sample_rgba = load_sampler()
        self.transform = options['base']
        self.pivot = options['pivot']
        self.curves = read_channels(options['curves'])

    def draw(self, source):
        import numpy as np
        values = {k: channel_sample(v, self.clock) for k, v in self.curves.items()}
        x, y, sx, sy, rot, alpha = self.transform
        zoom = values.get('ZOOM', 1e6) / 1e6
        dw = values.get('SCALE_X', sx * 1e6) * zoom * self.width / 1e6
        dh = values.get('SCALE_Y', sy * 1e6) * zoom * self.height / 1e6
        angle = math.radians(values.get('ROTATION', rot * 1e6) / 1e6)
        cs, sn = math.cos(angle), math.sin(angle)
        px = values.get('POSITION_X', x * 1e6) * self.width / 1e6
        py = values.get('POSITION_Y', y * 1e6) * self.height / 1e6
        alpha = values.get('OPACITY', alpha)
        pivot_x, pivot_y, mirror_x, mirror_y, anchored = self.pivot
        if not anchored:
            px += (abs(cs * dw) + abs(sn * dh)) / 2
            py += (abs(sn * dw) + abs(cs * dh)) / 2
        if mirror_x:
            dw = -dw
        if mirror_y:
            dh = -dh
        height, width = source.shape[:2]
        if (angle == 0 and dw == width == self.width and dh == height == self.height
                and px == pivot_x * width and py == pivot_y * height):
            output = source.copy()
            if alpha != 1:
                output[:, :, 3] = np.rint(output[:, :, 3] * alpha)
            return output
        output = np.zeros((self.height, self.width, 4), dtype=np.uint8)
        if self.sample_rgba and source.dtype == np.uint8 and source.strides[1:] == (4, 1):
            self.sample_rgba(source.ctypes.data, source.strides[0], width, height,
                             output.ctypes.data, self.width, self.height, px, py, dw, dh,
                             cs, sn, pivot_x, pivot_y, alpha)
            return output
        x = np.arange(self.width, dtype=np.float64) + .5 - px
        for start in range(0, self.height, 32):
            end = min(start + 32, self.height)
            y = (np.arange(start, end, dtype=np.float64) + .5 - py)[:, None]
            u = (pivot_x + (cs * x + sn * y) / dw) * width
            v = (pivot_y + (cs * y - sn * x) / dh) * height
            inside = (u >= 0) & (u < width) & (v >= 0) & (v < height)
            if not inside.any():
                continue
            u = np.clip(u - .5, 0, width - 1)
            v = np.clip(v - .5, 0, height - 1)
            ix, iy = u.astype(np.intp), v.astype(np.intp)
            fx, fy = u - ix, v - iy
            total = np.zeros((*u.shape, 4))
            for dx, wx in ((0, 1-fx), (1, fx)):
                for dy, wy in ((0, 1-fy), (1, fy)):
                    rgba = source[np.minimum(iy + dy, height - 1), np.minimum(ix + dx, width - 1)]
                    weight = wx * wy * rgba[:, :, 3]
                    total[:, :, :3] += rgba[:, :, :3] * weight[:, :, None]
                    total[:, :, 3] += weight
            total[:, :, :3] /= np.maximum(total[:, :, 3:], 1e-12)
            total[:, :, 3] *= inside * alpha
            output[start:end] = np.clip(np.rint(total), 0, 255).astype(np.uint8)
        return output

    def process(self, task):
        import bmf.hmp as hmp
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            source = packet.get(bmf.VideoFrame)
            image = self.draw(source.frame().plane(0).numpy())
            frame = bmf.VideoFrame(hmp.Frame([hmp.from_numpy(image)], image.shape[1], image.shape[0], source.frame().pix_info()))
            frame.copy_props(source)
            result = bmf.Packet(frame)
            result.timestamp = packet.timestamp
            outgoing.put(result)
            self.clock += self.interval
        return bmf.ProcessResult.OK

def hard_direction(angle):
    quarter = math.floor(angle / 90e6 + .5)
    offset = angle - quarter * 90e6
    radians = offset * (math.pi / 180e6)
    squared = -radians * radians
    c, s, ct, st = 1., radians, 1., radians
    for k in range(2, 21, 2):
        ct *= squared / ((k - 1) * k)
        st *= squared / (k * (k + 1))
        c += ct
        s += st
    if abs(offset) == 45e6:
        s = math.copysign(c, offset)
    cosine, sine = ((c, s), (-s, c), (-c, -s), (s, -c))[quarter % 4]
    c, s = Fraction(cosine), Fraction(sine)
    return c.numerator * s.denominator, s.numerator * c.denominator


def hard_mask_spans(kind, width, height, dimensions, angle):
    # In doubled source millionths a pixel center is (2*x+1)*1e6.
    scale = math.prod(v.denominator for v in dimensions)
    cx, cy, w, h = (v.numerator * (scale // v.denominator) for v in dimensions)
    c, s = hard_direction(angle)
    step = 2000000 * scale
    dx, dy = step//2 - 2*width*cx, step//2 - 2*height*cy
    rx, ry, norm = width*w, height*h, c*c + s*s
    u, v = c*dx + s*dy, c*dy - s*dx
    ux, vx = c*step, -s*step

    def interval(a, b, limit):
        if a == 0:
            return (0, width) if abs(b) <= limit else (0, 0)
        if a < 0:
            a, b = -a, -b
        return max(0, min(width, -((limit+b)//a))), max(0, min(width, (limit-b)//a + 1))

    if kind == 'RECTANGLE':
        ru, rv = math.isqrt(rx*rx*norm - 1), math.isqrt(ry*ry*norm - 1)
        for y in range(height):
            l1, r1 = interval(ux, u-vx*y, ru)
            l2, r2 = interval(vx, v+ux*y, rv)
            left, right = max(l1, l2), min(r1, r2)
            yield (left, right) if left < right else (0, 0)
    else:
        a, b = ux*ry, vx*rx
        length = a*a + b*b
        bound = length * rx*rx * ry*ry * norm
        for y in range(height):
            p, q = (u-vx*y)*ry, (v+ux*y)*rx
            remaining = bound - (a*q - b*p)**2
            yield interval(length, a*p + b*q, math.isqrt(remaining - 1)) if remaining > 0 else (0, 0)


class ShapeMask(PictureChannels):
    def __init__(self, node, options):
        self.shape, *geometry, invert = options['shape']
        self.base = list(map(int, geometry))
        self.invert = invert == '1'
        self.curves = read_channels(options['curves'])
        self.clock = Fraction(options['first_local'])
        self.interval = 1 / Fraction(options['rate'])

    def draw(self, source):
        import numpy as np
        keys = ('MASK_CENTER_X', 'MASK_CENTER_Y', 'MASK_WIDTH', 'MASK_HEIGHT', 'MASK_ANGLE', 'MASK_FEATHER')
        def sample(i, exact=False):
            key = keys[i]
            if key in self.curves:
                return channel_sample(self.curves[key], self.clock, exact)
            return Fraction(self.base[i]) if exact else self.base[i]

        feather = sample(5)
        height, width = source.shape[:2]
        if not feather:
            dimensions = [sample(i, True) for i in range(4)]
            turn = sample(4, True)
            angle = float(turn.numerator) / float(turn.denominator)
            out = source.copy()
            for row, (left, right) in enumerate(hard_mask_spans(self.shape, width, height, dimensions, angle)):
                if self.invert:
                    out[row, left:right, 3] = 0
                else:
                    out[row, :left, 3] = 0
                    out[row, right:, 3] = 0
            return out
        cx, cy, w, h, angle = (sample(i) for i in range(5))
        rx, ry = w * width / 2e6, h * height / 2e6
        theta = math.radians(angle / 1e6)
        c, s = math.cos(theta), math.sin(theta)
        if angle % 90e6 == 0:
            c, s = round(c), round(s)
        band = feather * min(width, height) / 1e6
        dx = np.arange(width) + .5 - cx * width / 1e6
        out = source.copy()
        for row in range(0, height, 64):
            end = min(row + 64, height)
            dy = (np.arange(row, end) + .5 - cy * height / 1e6)[:, None]
            u, v = c * dx + s * dy, c * dy - s * dx
            dist = (np.minimum(rx - np.abs(u), ry - np.abs(v)) if self.shape == 'RECTANGLE'
                    else (1 - np.sqrt((u / rx)**2 + (v / ry)**2)) * min(rx, ry))
            coverage = np.clip(.5 + dist / band, 0, 1)
            if self.invert:
                coverage = 1. - coverage
            out[row:end, :, 3] = np.floor(source[row:end, :, 3] * coverage + .5)
        return out


class LayerBlend(PictureChannels):
    def __init__(self, node, options):
        self.mode = options['mode']
        self.clock = self.interval = 0

    def draw(self, pair):
        import numpy as np
        backdrop, source = np.split(pair, 2, axis=1)
        out = backdrop.copy()
        for row in range(0, len(out), 64):
            upper = source[row:row+64]
            if not upper[:, :, 3].any():
                continue
            lower = backdrop[row:row+64]
            if np.all(lower[:, :, 3] == 255):
                # With an opaque accumulated layer, the difference from its
                # original color has one factor for each 8-bit input.
                b = lower[:, :, :3].astype(np.uint32)
                s = upper[:, :, :3].astype(np.uint32)
                a = upper[:, :, 3:]
                change = (b * (255-s) if self.mode == 'MULTIPLY' else (255-b) * s)
                delta = (change * a + 32512) // 65025
                out[row:row+64, :, :3] = b - delta if self.mode == 'MULTIPLY' else b + delta
                continue
            b = lower.astype(np.float32) / 255
            s = upper.astype(np.float32) / 255
            a, d = s[:, :, 3:], b[:, :, 3:]
            bs, ss = b[:, :, :3], s[:, :, :3]
            color = bs * ss if self.mode == 'MULTIPLY' else 1 - (1 - bs) * (1 - ss)
            alpha = a + d * (1 - a)
            premul = a * (1 - d) * ss + a * d * color + (1 - a) * d * bs
            out[row:row+64, :, :3] = np.rint(255 * np.clip(premul / np.maximum(alpha, 1e-12), 0, 1))
            out[row:row+64, :, 3:] = np.rint(255 * alpha)
        return out


class SourceMask(bmf.Module):
    def __init__(self, node, options):
        keys, _, feather = options['keys'].partition('!')
        (t0, x0), (t1, x1) = [key.split('@') for key in keys.split('~')]
        self.feather = Fraction(int(feather), 1000000) if feather else 0
        self.start, self.end = Fraction(t0), Fraction(t1)
        self.left, self.right = int(x0), int(x1)
        self.local_time = Fraction(options['first_local'])
        self.frame_interval = 1 / Fraction(options['rate'])

    def apply_mask(self, rgba, width):
        progress = min(1, max(0, (self.local_time - self.start) / (self.end - self.start)))
        edge = Fraction(self.left + (self.right - self.left) * progress, 1000000)
        half = min(Fraction(self.feather, 2), edge, 1 - edge)
        if half == 0:
            # Exact pixel-center ties stay outside, as in the hard-edge mask.
            rgba[:, math.ceil(width * edge - Fraction(1, 2)):, 3] = 0
            return
        import numpy as np
        # Exact rational source pixel-center samples, before crop or any viewport scale.
        start = (edge + half - Fraction(1, 2 * width)) / (2 * half)
        step = Fraction(1, width) / (2 * half)
        denominator = math.lcm(start.denominator, step.denominator)
        n = int(start * denominator)
        stride = int(step * denominator)
        columns = np.fromiter((max(0, min(255, (255 * (n - x * stride) + denominator // 2) // denominator))
                               for x in range(width)), dtype=np.uint16, count=width)
        rgba[:, :, 3] = (rgba[:, :, 3].astype(np.uint16) * columns + 127) // 255

    def process(self, task):
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            source = packet.get(bmf.VideoFrame)
            frame = bmf.VideoFrame(source.frame().clone())
            frame.copy_props(source)
            rgba = frame.frame().plane(0).numpy()
            self.apply_mask(rgba, frame.width)
            result = bmf.Packet(frame)
            result.timestamp = packet.timestamp
            outgoing.put(result)
            self.local_time += self.frame_interval
        return bmf.ProcessResult.OK

class SourceBoxBlur(bmf.Module):
    def __init__(self, node, options):
        self.radius = int(options['radius'])

    @staticmethod
    def pass_axis(rgb, radius, axis):
        import numpy as np
        pad = [(0, 0)] * 3
        pad[axis] = (radius, radius)
        prefix = np.pad(rgb, pad, mode='edge').cumsum(axis=axis, dtype=np.int32)
        zero = np.take(prefix, [0], axis=axis) * 0
        prefix = np.concatenate((zero, prefix), axis=axis)
        span = 2 * radius + 1
        if axis == 1:
            return (prefix[:, span:] - prefix[:, :-span] + radius) // span
        return (prefix[span:] - prefix[:-span] + radius) // span

    def process(self, task):
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            source = packet.get(bmf.VideoFrame)
            frame = bmf.VideoFrame(source.frame().clone())
            frame.copy_props(source)
            rgb = frame.frame().plane(0).numpy()[:, :, :3]
            rgb[:] = self.pass_axis(self.pass_axis(rgb, self.radius, 1), self.radius, 0)
            result = bmf.Packet(frame)
            result.timestamp = packet.timestamp
            outgoing.put(result)
        return bmf.ProcessResult.OK
