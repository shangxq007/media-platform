"""CPU presentation selection and bounded private reverse storage."""
from fractions import Fraction
import importlib
import math
import os
import sys
import bmf
from bmf.lib._bmf.sdk import Rational
ff = importlib.import_module('bmf.builder.ff_filter')

class PictureActivation(bmf.Module):
    def __init__(self, node, options):
        self.rate = Fraction(options['rate'])
        self.phase = Fraction(options['phase'])
        self.speed = Fraction(options.get('speed', '1'))
        self.clock = Rational(self.rate.denominator, self.rate.numerator)
        self.last_frame = None
        self.last_timestamp = None

    def process(self, task):
        incoming = task.get_inputs()[0]
        outgoing = task.get_outputs()[0]
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                if self.last_frame is not None:
                    # Give the downstream fps node a successor tick for the last actual
                    # presentation. EOF alone can flush before that sample is emitted.
                    terminal = bmf.VideoFrame(self.last_frame.frame())
                    terminal.pts = self.last_frame.pts + 1
                    terminal.time_base = self.clock
                    guard = bmf.Packet(terminal)
                    guard.timestamp = self.last_timestamp + 1
                    outgoing.put(guard)
                outgoing.put(packet)
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            native = packet.get(bmf.VideoFrame)
            clock = native.time_base
            time = Fraction(native.pts * clock.num, clock.den)
            # The first output tick at or after native PTS activates this frame.
            # Negative ticks retain the preceding frame for output tick zero.
            tick = math.ceil((time - self.phase) * self.rate / self.speed)
            # Reuse pixel storage without the decoder's old FFmpeg stream clock.
            frame = bmf.VideoFrame(native.frame())
            frame.pts = tick
            frame.time_base = self.clock
            result = bmf.Packet(frame)
            result.timestamp = packet.timestamp
            self.last_frame, self.last_timestamp = frame, packet.timestamp
            outgoing.put(result)
        return bmf.ProcessResult.OK

class PictureSelection:
    # Traverse native PTS in decode presentation order, keeping just the
    # predecessor. Selection visits the exact output grid in ascending source
    # order. The reverse cursor excludes ties; the hold point includes them.
    def __init__(self, options):
        self.reverse = options['mode'] == 'reverse'
        self.fps = Fraction(options['fps'])
        self.phase = Fraction(options['position'])
        self.speed = Fraction(options['speed'])
        self.count = math.ceil(Fraction(options['duration']) * self.fps)
        self.remaining = self.count
        self.previous = None
        if not 0 < self.count <= (3600 if self.reverse else 7200):
            raise ValueError('Mapped picture exceeds the bounded output-frame budget')

    def advance(self, successor):
        before = self.remaining
        while self.remaining:
            delta = Fraction(self.remaining - 1, 1) * self.speed / self.fps
            cursor = self.phase - delta if self.reverse else self.phase
            if successor is not None and (successor < cursor or not self.reverse and successor == cursor):
                break
            if self.previous is None:
                raise ValueError('Mapped picture has no native presentation at the requested source time')
            self.remaining -= 1
        return before - self.remaining

    def accept(self, native):
        clock = native.time_base
        selected = self.advance(Fraction(native.pts * clock.num, clock.den))
        previous = self.previous
        self.previous = native if self.remaining else None
        return previous, selected


def picture_packet(native, tick, fps):
    frame = bmf.VideoFrame(native)
    frame.time_base = Rational(fps.denominator, fps.numerator)
    frame.pts = tick
    result = bmf.Packet(frame)
    result.timestamp = math.floor(Fraction(tick * 1000000, 1) / fps)
    return result


class HeldPicture(bmf.Module):
    def __init__(self, node, options):
        self.selection = PictureSelection(options)
        self.held = None

    def process(self, task):
        incoming, outgoing = task.get_inputs()[0], task.get_outputs()[0]
        plan = self.selection
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                if plan.advance(None):
                    self.held = plan.previous
                for tick in range(plan.count + 1):
                    outgoing.put(picture_packet(self.held.frame(), tick, plan.fps))
                outgoing.put(packet)
                self.held = None
                plan.previous = None
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            if plan.remaining:
                native, amount = plan.accept(packet.get(bmf.VideoFrame))
                if amount:
                    self.held = native
        return bmf.ProcessResult.OK


def release_file_cache(fd, start, length):
    # The spool is disk-backed, not tmpfs. Keep its already-used cache
    # reclaimable and do not retain a file-duration-worth of dirty pages.
    os.posix_fadvise(fd, start, length, os.POSIX_FADV_DONTNEED)


class ReverseBacking:
    def __init__(self, spool, width, pixels, byte_limit, window):
        self.file = spool
        self.fd = spool.fileno()
        self.max_dimension = width
        self.max_pixels = pixels
        stat = os.fstatvfs(self.fd)
        self.byte_limit = min(byte_limit, max(0, stat.f_bavail * stat.f_frsize - 64 * 1024 * 1024))
        self.window = window
        self.order = []
        self.shapes = None
        self.frame_bytes = 0
        self.count = 0
        self.decoded = 0
        self.synced = 0
        self.block_start = -1
        self.block = None
        self.reads = 0

    def append(self, frame, repetitions):
        import numpy as np
        import bmf.hmp as hmp
        width, height = frame.width(), frame.height()
        if max(width, height) > self.max_dimension or width * height > self.max_pixels:
            raise ValueError('Reverse picture source raster exceeds the bounded execution raster')
        planes = [np.ascontiguousarray(hmp.to_numpy(x)) for x in frame.data()]
        shapes = tuple(plane.shape for plane in planes)
        if self.shapes is None:
            self.shapes = shapes
            self.width, self.height = width, height
            self.info = frame.pix_info()
            self.frame_bytes = sum(plane.nbytes for plane in planes)
        if shapes != self.shapes or any(plane.dtype != np.uint8 for plane in planes):
            raise ValueError('Reverse picture requires a stable decoded source raster')
        if (self.count + 1) * self.frame_bytes > self.byte_limit:
            raise ValueError('Reverse picture workspace is exhausted; export a shorter range or use a smaller source')
        try:
            for plane in planes:
                view = memoryview(plane).cast('B')
                while view:
                    size = self.file.write(view)
                    if not size:
                        raise OSError('Short reverse picture workspace write')
                    view = view[size:]
            self.order.extend([self.count] * repetitions)
            self.count += 1
            if self.count * self.frame_bytes - self.synced >= 64 * 1024 * 1024:
                self.flush()
        except OSError as exc:
            raise RuntimeError('Could not write the bounded reverse picture workspace') from exc

    def flush(self):
        if self.count * self.frame_bytes > self.synced:
            os.fdatasync(self.fd)
            # Linux evicts only complete pages. Revisit the partial boundary.
            start = self.synced // 4096 * 4096
            end = self.count * self.frame_bytes
            release_file_cache(self.fd, start, end - start)
            self.synced = end

    def picture(self, index):
        import numpy as np
        import bmf.hmp as hmp
        block_start = index // self.window * self.window
        if block_start != self.block_start:
            self.block = None
            offset = block_start * self.frame_bytes
            size = min(self.window, self.count - block_start) * self.frame_bytes
            self.block = os.pread(self.fd, size, offset)
            if len(self.block) != size:
                raise RuntimeError('Incomplete reverse picture workspace')
            release_file_cache(self.fd, offset, size)
            self.block_start = block_start
            self.reads += 1
        offset = (index - block_start) * self.frame_bytes
        planes = []
        for shape in self.shapes:
            length = math.prod(shape)
            # Copy the selected picture only. Packets must not hold references
            # to the whole window when the scheduler advances.
            plane = np.frombuffer(self.block, np.uint8, length, offset).copy().reshape(shape)
            planes.append(hmp.from_numpy(plane))
            offset += length
        return hmp.Frame(planes, self.width, self.height, self.info)


class ReverseCapture(bmf.Module):
    def __init__(self, node, options):
        self.selection = PictureSelection(options)

    def process(self, task):
        incoming = task.get_inputs()[0]
        plan = self.selection
        while not incoming.empty():
            packet = incoming.get()
            if packet.timestamp == bmf.Timestamp.EOF:
                remaining = plan.advance(None)
                if remaining:
                    reverse_backing.append(plan.previous.frame(), remaining)
                plan.previous = None
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            reverse_backing.decoded += 1
            if plan.remaining:
                native, amount = plan.accept(packet.get(bmf.VideoFrame))
                if amount:
                    reverse_backing.append(native.frame(), amount)
        return bmf.ProcessResult.OK


class ReverseRead(bmf.Module):
    def __init__(self, node, options):
        self.fps = Fraction(options['fps'])
        self.tick = 0
        self.index = None
        self.native = None

    def process(self, task):
        # Source node publishes one packet per invocation. BMF's bounded
        # output queues apply backpressure rather than queuing the whole edit.
        outgoing = task.get_outputs()[0]
        order = reverse_backing.order
        if self.tick > len(order):
            self.native = None
            reverse_backing.block = None
            outgoing.put(bmf.Packet.generate_eof_packet())
            task.set_timestamp(bmf.Timestamp.DONE)
        else:
            index = order[max(len(order) - self.tick - 1, 0)]
            if index != self.index:
                self.native = None
                self.native = reverse_backing.picture(index)
                self.index = index
            outgoing.put(picture_packet(self.native, self.tick, self.fps))
            self.tick += 1
        return bmf.ProcessResult.OK


def mapped_cadence(video, rate, duration):
    # Otherwise BMF defaults the H.264 link to 25 Hz. The single guard
    # presentation covers the downstream fps filter's final authored tick.
    video = ff.ff_filter(video, 'fps', 'fps=' + rate + ':start_time=0:round=up')
    video = ff.trim(video, duration=duration)
    return ff.ff_filter(video, 'tpad', stop='1', stop_mode='clone')


def reverse_picture(source, output, duration, specification, limits, options, normalize_pixels, source_picture, editing_intermediate, logical_grid):
    global reverse_backing
    import tempfile
    # Use the attempt's existing disk-backed output mount. Linux makes this
    # file anonymous (or unlinks it on open), including on abrupt process exit.
    with tempfile.TemporaryFile(dir=os.path.dirname(os.path.abspath(output)), buffering=0) as spool:
        reverse_backing = ReverseBacking(spool, *(int(token) for token in limits))
        graph = bmf.graph()
        # This BMF decoder ends on the decoded presentation clock,
        # after reordering. Do not seek past a needed predecessor.
        # Round the optimization outward; selection never uses this
        # approximate timestamp.
        scan_end = float(Fraction(specification['position']) + Fraction(2, 1000000))
        picture = graph.decode({'input_path': source, 'end_time': scan_end,
                                'dec_params': {'threads': '2'}})['video']
        capture = normalize_pixels(source_picture(picture))
        if logical_grid:
            # Subsampled HMP tensor views can omit the terminal chroma row/column
            # of an odd raster. Retain the existing 4:4:4 editing format before
            # crossing the spool boundary, while FFmpeg still owns the full planes.
            capture = ff.ff_filter(capture, 'format', 'yuv444p')
        bmf.py_module(capture, 'reverse_capture', specification, entry='__main__:ReverseCapture')
        graph.run()
        if len(reverse_backing.order) != math.ceil(Fraction(specification['duration']) * Fraction(specification['fps'])):
            raise RuntimeError('Incomplete reverse picture selection')
        reverse_backing.flush()
        video = bmf.graph().py_module('reverse_read', {'fps': specification['fps']}, entry='__main__:ReverseRead')
        video = mapped_cadence(video, specification['fps'], duration)
        if not logical_grid:
            video = normalize_pixels(video)
        video = ff.ff_filter(video, 'setparams', 'range=limited:colorspace=bt470bg')
        # This is an internal intermediate. Disable x264's temporal
        # lookahead and reordering so its decoded queue cannot grow
        # by dozens of full native-raster pictures.
        options['video_params'].update(threads=2, tune='zerolatency')
        video = editing_intermediate(video, options)
        video.encode(None, options).run()
        print('BMF_REVERSE_PICTURE distinct=%d decoded=%d windows=%d spool_bytes=%d read_window_bytes=%d' %
              (reverse_backing.count, reverse_backing.decoded, reverse_backing.reads,
               reverse_backing.count * reverse_backing.frame_bytes,
               min(reverse_backing.window, reverse_backing.count) * reverse_backing.frame_bytes), flush=True)
