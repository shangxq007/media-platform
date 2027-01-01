"""CPU native-clock trim, retime and reverse operators for stereo PCM."""
from fractions import Fraction
import math
import bmf
from bmf.lib._bmf.sdk import Rational

class AuthoredAudioTrim(bmf.Module):
    # Apply the clip's exact half-open bounds on the native sample
    # lattice, before any filter that reads across sample times.
    def __init__(self, node, options):
        self.start = Fraction(options['start'])
        self.end = Fraction(options['end'])

    def process(self, task):
        import numpy as np
        import bmf.hmp as hmp
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            frame = packet.get(bmf.AudioFrame)
            rate = int(frame.sample_rate)
            clock = frame.time_base
            first = math.floor(Fraction(frame.pts * clock.num * rate, clock.den) + Fraction(1, 2))
            start, end = math.ceil(self.start * rate), math.ceil(self.end * rate)
            if first >= end or start >= end:
                continue
            length = min(frame.nsamples, end - first)
            prefix = min(length, max(0, start - first))
            # Provide the symmetric sample-rate filter with a fixed
            # held right margin, only if the last in-trim sample
            # actually exists. Never bridge a gap or a packet edge.
            pad = (max(64, math.ceil(Fraction(64 * rate, 48000)))
                   if first + length == end and rate != 48000 and prefix < length else 0)
            if length == frame.nsamples and not prefix and not pad:
                outgoing.put(packet)
                continue
            planes = []
            for plane in hmp.to_numpy(frame.planes):
                samples = np.empty(length + pad, dtype=plane.dtype)
                samples[:prefix] = 0
                samples[prefix:length] = plane[prefix:length]
                samples[length:] = samples[length - 1]
                planes.append(hmp.from_numpy(samples))
            bounded = bmf.AudioFrame(planes, frame.layout, True)
            bounded.sample_rate = rate
            bounded.pts = frame.pts
            bounded.time_base = clock
            wrapped = bmf.Packet(bounded)
            wrapped.timestamp = packet.timestamp
            outgoing.put(wrapped)
        return bmf.ProcessResult.OK

class SourceClockAudio(bmf.Module):
    # Bounded streaming resampler. Exact rational phase at every packet
    # boundary, followed by linear interpolation on the 48 kHz lattice.
    def __init__(self, node, options):
        self.rate = Fraction(options['speed'])
        self.source = Fraction(options['start']) * 48000
        duration = Fraction(options['duration']) * 48000
        self.count = math.ceil(duration)
        self.end = self.source + self.rate * duration
        self.trim = math.ceil(Fraction(options['authored_end']) * 48000)
        self.denominator = math.lcm(self.source.denominator, self.rate.denominator)
        self.origin = int(self.source * self.denominator)
        self.step = int(self.rate * self.denominator)
        self.written = 0
        self.previous = None
        self.previous_end = None

    def process(self, task):
        import numpy as np
        from bmf.lib._bmf import sdk
        import bmf.hmp as hmp
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                if self.written != self.count or self.previous_end is None or self.previous_end < self.end:
                    raise ValueError('Retimed audio source does not cover the planned samples')
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            if self.written >= self.count and self.previous_end >= self.end:
                continue
            native = packet.get(bmf.AudioFrame)
            clock = native.time_base
            first = math.floor(Fraction(native.pts * clock.num * 48000, clock.den) + Fraction(1, 2))
            if (self.previous_end is not None and self.previous_end < first
                    and self.previous_end < self.end and first > self.source):
                raise ValueError('Retimed audio source contains a missing sample interval')
            end = min(first + native.nsamples, self.trim)
            if end <= first:
                continue
            planes = np.asarray(hmp.to_numpy(native.planes), dtype=np.float32)[:, :end-first]
            if self.previous_end == first:
                planes = np.concatenate((self.previous, planes), axis=1)
                first -= 1
            self.previous = planes[:, -1:].copy()
            self.previous_end = end
            # An exact position can consume the final packet sample
            # directly. Fractional positions normally need a real
            # successor. Only the authored exclusive end permits hold.
            limit = self.count if end == self.trim else min(
                self.count, math.floor((end - 1 - self.source) / self.rate) + 1)
            if limit <= self.written:
                continue
            phase = self.origin + self.written * self.step - first * self.denominator
            if phase < 0:
                raise ValueError('Retimed audio source contains a missing sample interval')
            count = limit - self.written
            index = np.empty(count, dtype=np.intp)
            mix = np.empty(count, dtype=np.float64)
            for i in range(count):
                index[i], remainder = divmod(phase, self.denominator)
                mix[i] = remainder / self.denominator
                phase += self.step
            # Copy exact and held samples instead of involving
            # their neighbors in the interpolation arithmetic.
            result = planes[:, index].copy()
            interpolate = (mix != 0) & (index < planes.shape[1] - 1)
            left = index[interpolate]
            weight = mix[interpolate]
            result[:, interpolate] = planes[:, left] * (1 - weight) + planes[:, left + 1] * weight
            out = bmf.AudioFrame([hmp.from_numpy(np.ascontiguousarray(ch)) for ch in result],
                                 sdk.kLAYOUT_STEREO, True)
            out.sample_rate = 48000
            out.pts = self.written
            out.time_base = Rational(1, 48000)
            wrapped = bmf.Packet(out)
            wrapped.timestamp = packet.timestamp
            outgoing.put(wrapped)
            self.written = limit
        return bmf.ProcessResult.OK

class ReverseSourceClockAudio(bmf.Module):
    # Buffer only the sample interval used by this bounded export. The
    # right anchor is one canonical PCM sample before the exclusive
    # source cursor. An interior extent never changes the clip bounds.
    def __init__(self, node, options):
        import numpy as np
        self.speed = Fraction(options['speed'])
        self.hi = Fraction(options['hi']) * 48000
        duration = Fraction(options['duration']) * 48000
        self.count = math.ceil(duration)
        self.lo = self.hi - self.speed * duration
        self.trim = math.ceil(Fraction(options['trim_start']) * 48000)
        self.trim_end = math.ceil(Fraction(options['trim_end']) * 48000)
        self.first = max(self.trim, math.floor(self.lo - 1))
        self.end = min(self.trim_end, math.ceil(self.hi))
        if not 0 < self.end - self.first <= 30 * 4 * 48000 + 2:
            raise ValueError('Reverse audio exceeds the bounded source sample window')
        self.samples = np.empty((2, self.end - self.first), dtype=np.float32)
        self.available = np.zeros(self.end - self.first, dtype=np.bool_)

    def process(self, task):
        import numpy as np
        from bmf.lib._bmf import sdk
        import bmf.hmp as hmp
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                if not self.available.all():
                    raise ValueError('Reversed source audio contains a missing sample interval')
                phase = self.hi - 1
                denominator = math.lcm(phase.denominator, self.speed.denominator)
                origin = int(phase * denominator)
                step = int(self.speed * denominator)
                for start in range(0, self.count, 4096):
                    length = min(4096, self.count - start)
                    index = np.empty(length, dtype=np.intp)
                    mix = np.empty(length, dtype=np.float64)
                    position = origin - start * step
                    for i in range(length):
                        sample, remainder = divmod(max(self.trim * denominator, position), denominator)
                        index[i] = sample - self.first
                        mix[i] = remainder / denominator
                        position -= step
                    values = self.samples[:, index].copy()
                    interpolate = (mix != 0) & (index < self.samples.shape[1] - 1)
                    left = index[interpolate]
                    weight = mix[interpolate]
                    values[:, interpolate] = self.samples[:, left] * (1 - weight) + self.samples[:, left + 1] * weight
                    frame = bmf.AudioFrame([hmp.from_numpy(np.ascontiguousarray(ch)) for ch in values],
                                           sdk.kLAYOUT_STEREO, True)
                    frame.sample_rate = 48000
                    frame.time_base = Rational(1, 48000)
                    frame.pts = start
                    result = bmf.Packet(frame)
                    result.timestamp = start * 1000000 // 48000
                    outgoing.put(result)
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            native = packet.get(bmf.AudioFrame)
            clock = native.time_base
            first = math.floor(Fraction(native.pts * clock.num * 48000, clock.den) + Fraction(1, 2))
            lo, hi = max(first, self.first), min(first + native.nsamples, self.end)
            if lo < hi:
                self.samples[:, lo-self.first:hi-self.first] = np.asarray(hmp.to_numpy(native.planes))[:, lo-first:hi-first]
                self.available[lo-self.first:hi-self.first] = True
        return bmf.ProcessResult.OK
