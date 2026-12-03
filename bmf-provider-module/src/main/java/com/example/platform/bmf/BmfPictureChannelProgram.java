package com.example.platform.bmf;

/** Private streaming module embedded in the approved BMF graph program. */
final class BmfPictureChannelProgram {
    private BmfPictureChannelProgram() {}

    static final String MODULE = """
            # Inserted into the private BMF multitrack graph. Each packet owns one output raster.


            def channel_progress(mode, elapsed):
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

                def cubic(t, a, b):
                    s = 1 - t
                    return t * (3 * s * (s * a + t * b) + t * t)

                lo, hi = 0., 1.
                for _ in range(56):
                    u = (lo + hi) / 2
                    if cubic(u, x1, x2) < elapsed:
                        lo = u
                    else:
                        hi = u
                return cubic((lo + hi) / 2, y1, y2)


            def channel_sample(keys, time):
                if time <= keys[0][0]:
                    return keys[0][1]
                for left, right in zip(keys, keys[1:]):
                    if time == right[0]:
                        return right[1]
                    if time < right[0]:
                        progress = channel_progress(left[2], float((time - left[0]) / (right[0] - left[0])))
                        return left[1] + (right[1] - left[1]) * progress
                return keys[-1][1]


            class PictureChannels(bmf.Module):
                def __init__(self, node, options):
                    self.clock = Fraction(options['first_local'])
                    self.interval = 1 / Fraction(options['rate'])
                    self.width, self.height = options['raster']
                    self.transform = options['base']
                    self.pivot = options['pivot']
                    self.curves = {}
                    for channel in options['curves'].split('~'):
                        name, samples = channel.split('=')
                        keys = []
                        for key in samples.split('|'):
                            time, value, easing = key.split('@')
                            mode, *points = easing.split(':')
                            keys.append((Fraction(time), float(value), (mode, *(int(p) / 1e6 for p in points))))
                        self.curves[name] = keys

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
                    output = np.zeros((self.height, self.width, 4), dtype=np.uint8)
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
                        frame = bmf.VideoFrame(hmp.Frame([hmp.from_numpy(image)], self.width, self.height, source.frame().pix_info()))
                        frame.copy_props(source)
                        result = bmf.Packet(frame)
                        result.timestamp = packet.timestamp
                        outgoing.put(result)
                        self.clock += self.interval
                    return bmf.ProcessResult.OK
            """;
}
