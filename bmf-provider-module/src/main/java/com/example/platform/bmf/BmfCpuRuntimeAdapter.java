package com.example.platform.bmf;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.render.domain.renderplan.RenderDependency.WipeDirection;
import com.example.platform.render.domain.renderplan.RenderDependency.WipeCurve;
import com.example.platform.render.domain.renderplan.RenderDependency;
import com.example.platform.execution.domain.ExecutionInputId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.workerfabric.domain.providernative.ExecutionCommand;
import com.example.platform.workerfabric.domain.providernative.ProcessInvocationSpec;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeExecutionFailure;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeFailureCode;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeOutputFiles;
import com.example.platform.workerfabric.domain.providernative.RuntimeAdapter;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionBundle;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Invokes the versioned BMF Graph program through the worker's typed process boundary.
 *
 * <p>The program is a decode → optional authored source trim → encode pipeline. It is kept with
 * the provider source so a deployed Worker runs exactly the graph verified by this build. The
 * Python runtime and BMF libraries are separately pinned worker dependencies.
 */
public final class BmfCpuRuntimeAdapter implements RuntimeAdapter<BmfCpuTranscodePlan> {
    private static final String INPUT_PREFIX = "@platform-materialized-input:";

    static final String DISPLAY_FILTER = """
            def displayed_picture(picture, turn, w, h):
                # The pinned BMF decoder already applies the accepted container display matrix.
                # Both representation and render paths receive displayed axes here.
                picture = ff.ff_filter(picture, 'scale', w + ':' + h + ':flags=lanczos')
                return ff.ff_filter(picture, 'setsar', '1')
            """;

    static final String REPRESENTATION_PROGRAM = """
            import importlib
            import sys
            import bmf
            ff = importlib.import_module('bmf.builder.ff_filter')
            source, output, operation, _, _, raster, turn, role, matrix, level = sys.argv[1:]
            w, h = raster.split('x')
            graph = bmf.graph({'hungry_check': 1})
            picture = graph.decode({'input_path': source, 'dec_params': {'threads': '2'}})['video']
            picture = ff.ff_filter(picture,'scale',w+':'+h+':flags=lanczos:in_color_matrix='+matrix+':in_range='+level+
                                   ':out_color_matrix=bt601:out_range=tv')
            picture = ff.ff_filter(picture,'setsar','1')
            picture = ff.ff_filter(picture,'setparams','range=limited:colorspace=bt470bg:color_primaries=bt709:color_trc=bt709')
            picture = ff.ff_filter(picture, 'setpts', 'PTS-STARTPTS')
            params = {'codec':'libx264','pix_fmt':'yuv420p','threads':2,'preset':'veryfast',
                      'crf': '27' if role == 'EDIT_PROXY_V1' else '9', 'bf':0,
                      'x264-params':'range=tv:colorprim=bt709:transfer=bt709:colormatrix=bt470bg'}
            bmf.encode(picture,None,{'output_path':output,'format':'mp4','video_params':params,
                                     'mux_params':{'movflags':'+write_colr'},'vsync':'vfr'}).run()
            """;

    static final String GRAPH_PROGRAM = """
            from fractions import Fraction
            import importlib
            import math
            import os
            import sys
            import bmf
            from bmf.lib._bmf.sdk import Rational
            ff = importlib.import_module('bmf.builder.ff_filter')
            # DISPLAY_FILTER
            processing = None
            if sys.argv[-1].startswith('picture-v1='):
                processing = sys.argv.pop()[11:].split(':')
            logical_grid = processing[1:3] if processing and processing[-1] == 'grid2' else None
            def editing_intermediate(video, options):
                if logical_grid:
                    # Sample clocks operate on the native picture. Resolve the square-pixel
                    # editing lattice once, before the compositor evaluates crop or masks.
                    # A narrow crop can enlarge one column by dozens of delivery pixels.
                    # Preserve its samples across the internal codec boundary.
                    options['video_params'].update(pix_fmt='yuv444p', crf='0')
                    video = ff.ff_filter(video, 'format', 'yuv444p')
                    return displayed_picture(video, processing[0], *logical_grid)
                return video

            def source_picture(video):
                if processing and Fraction(processing[6]):
                    # The demuxer may rebase against container start (including codec delay).
                    # Anchor its first decoded picture to the Artifact's shared A/V clock.
                    first = Fraction(processing[6]) * int(processing[7])
                    if first.denominator != 1:
                        raise ValueError('Unrepresentable native picture origin')
                    video = ff.ff_filter(video,'settb','1/'+processing[7])
                    video = ff.ff_filter(video,'setpts','PTS-STARTPTS+'+str(first.numerator))
                if processing and processing[1] != '0' and not logical_grid:
                    video = displayed_picture(video,*processing[:3])
                if processing and processing[5] == 'sdr1':
                    # Untagged SDR uses the platform's declared BT.601 limited assumption.
                    matrix = 'bt709' if processing[4] == 'bt709' else 'bt601'
                    level = 'pc' if processing[3] == 'full' else 'tv'
                    video = ff.ff_filter(video,'scale','iw:ih:in_color_matrix='+matrix+':in_range='+level+
                                         ':out_color_matrix=bt601:out_range=tv')
                    video = ff.ff_filter(video,'setparams','range=limited:colorspace=bt470bg:color_primaries=bt709:color_trc=bt709')
                return video
            def normalize_pixels(video):
                # Convert with the native frame's color description before rewrapping the planes.
                video = ff.ff_filter(video, 'scale', 'iw:ih:out_color_matrix=bt601:out_range=tv')
                return ff.ff_filter(video, 'format', 'yuv420p')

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


            def reverse_picture(source, output, duration, specification, limits, options):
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
                    bmf.py_module(normalize_pixels(source_picture(picture)), 'reverse_capture', specification, entry='__main__:ReverseCapture')
                    graph.run()
                    if len(reverse_backing.order) != math.ceil(Fraction(specification['duration']) * Fraction(specification['fps'])):
                        raise RuntimeError('Incomplete reverse picture selection')
                    reverse_backing.flush()
                    video = bmf.graph().py_module('reverse_read', {'fps': specification['fps']}, entry='__main__:ReverseRead')
                    video = normalize_pixels(mapped_cadence(video, specification['fps'], duration))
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

            source, output, operation, start, duration, raster = sys.argv[1:7]
            print('BMF_GRAPH_START ' + operation, flush=True)
            audio_params = {'codec': 'aac', 'sample_rate': 48000, 'channels': 2}
            options = {'output_path': output, 'format': 'mp4',
                       'video_params': {'codec': 'libx264', 'pix_fmt': 'yuv420p'},
                       'audio_params': audio_params}
            if operation == 'decode' and len(sys.argv) > 7 and sys.argv[7] == 'reverse':
                mode, rate, position, speed, exact_duration = sys.argv[7:12]
                reverse_picture(source, output, duration, {'mode': mode, 'fps': rate, 'position': position,
                    'speed': speed, 'duration': exact_duration}, sys.argv[12:16], options)
            elif operation == 'audio-decode':
                streams = bmf.graph().decode({'input_path': source})
                reverse = len(sys.argv) == 13 and sys.argv[7] == 'reverse'
                if reverse or len(sys.argv) == 12:
                    if reverse:
                        upper, speed, exact_duration, trim_start, trim_end = sys.argv[8:13]
                    else:
                        speed, exact_start, exact_duration, trim_start, trim_end = sys.argv[7:12]
                    # Planar format conversion alone keeps the input rate and layout.
                    audio = ff.ff_filter(streams['audio'], 'aformat', sample_fmts='fltp')
                    audio = bmf.py_module(audio, 'authored_audio_trim',
                        {'start': trim_start, 'end': trim_end}, entry='__main__:AuthoredAudioTrim')
                    audio = ff.ff_filter(audio, 'aresample', '48000:ocl=stereo:clev=1')
                    audio = ff.ff_filter(audio, 'aformat', sample_fmts='fltp', channel_layouts='stereo')
                    # Suppress source frequencies above the new Nyquist when accelerating.
                    if Fraction(speed) > 1:
                        audio = ff.ff_filter(audio, 'lowpass', frequency=str(float(Fraction(21000) / Fraction(speed))))
                    if reverse:
                        audio = bmf.py_module(audio, 'reverse_source_clock_audio',
                            {'speed': speed, 'hi': upper, 'duration': exact_duration,
                             'trim_start': trim_start, 'trim_end': trim_end}, entry='__main__:ReverseSourceClockAudio')
                    else:
                        audio = bmf.py_module(audio, 'source_clock_audio',
                            {'speed': speed, 'start': exact_start, 'duration': exact_duration,
                             'authored_end': trim_end}, entry='__main__:SourceClockAudio')
                else:
                    audio = ff.atrim(streams['audio'], start=start, duration=duration)
                    audio = ff.asetpts(audio, 'PTS-STARTPTS')
                    audio = ff.ff_filter(audio, 'aresample', '48000:ocl=stereo:clev=1')
                ff.encode(None, audio, options).run()
            else:
                streams = bmf.graph().decode({'input_path': source})
                video = source_picture(streams['video']) if operation == 'decode' else streams['video']
                # Verified original JPEGs are the only untimed pictures admitted by the source path.
                # Still samples are identical throughout the bounded source window, including a crop.
                with open(source, 'rb') as ingress:
                    still = operation == 'decode' and ingress.read(3) == bytes((255, 216, 255))
                held = operation == 'decode' and len(sys.argv) > 7 and sys.argv[7] == 'hold'
                if held:
                    mode, rate, position, exact_duration = sys.argv[7:11]
                    video = bmf.py_module(normalize_pixels(video), 'held_picture',
                        {'mode': mode, 'fps': rate, 'position': position, 'speed': '1',
                         'duration': exact_duration}, entry='__main__:HeldPicture')
                    video = mapped_cadence(video, rate, duration)
                elif still:
                    if not 0 < float(duration) <= 60:
                        raise ValueError('Invalid still-photo source window')
                    video = ff.ff_filter(video, 'scale', 'ceil(iw/2)*2:ceil(ih/2)*2')
                    video = ff.ff_filter(video, 'tpad', stop_duration=str(float(duration) + 0.1), stop_mode='clone')
                    video = ff.fps(video, '24')
                    video = ff.setpts(ff.trim(video, duration=duration), 'PTS-STARTPTS')
                elif operation == 'decode' and len(sys.argv) in (9, 10):
                    rate, phase = sys.argv[7:9]
                    speed = sys.argv[9] if len(sys.argv) == 10 else '1'
                    # FFmpeg only sees the supported output cadence, not the authored
                    # phase denominator. The exact comparison happens on native PTS.
                    video = bmf.py_module(normalize_pixels(video), 'picture_activation',
                        {'rate': rate, 'phase': phase, 'speed': speed}, entry='__main__:PictureActivation')
                    video = ff.ff_filter(video, 'fps', 'fps=' + rate + ':start_time=0:round=up')
                    video = ff.trim(video, duration=duration)
                    # Leave a terminal hold in the intermediate. The next BMF fps
                    # filter can drop its last frame; the authored placement clips
                    # the hold and keeps the last distinct sample visible.
                    video = ff.ff_filter(video, 'tpad', stop='1', stop_mode='clone')
                elif float(duration) > 0:
                    video = ff.setpts(ff.trim(video, start=start, duration=duration), 'PTS-STARTPTS')
                if operation in ('encode', 'encode-multitrack'):
                    video = ff.scale(video, raster)
                    video = ff.ff_filter(video, 'setsar', '1')
                    if len(sys.argv) == 9:
                        rate, extent = sys.argv[7:9]
                        video = ff.ff_filter(video, 'tpad', stop_duration=extent, stop_mode='clone')
                        video = ff.fps(video, rate)
                        video = ff.trim(video, duration=extent)
                # BMF's yuv420p encoder can narrow full-range samples while
                # carrying the input's full-range flag into the bitstream.
                # Convert the samples and explicitly describe the result at the
                # H.264 boundary. Use the same matrix for all intermediates:
                # mixed inputs must not acquire the first clip's YUV matrix.
                if still or operation != 'decode' or len(sys.argv) not in (9, 10):
                    video = normalize_pixels(video)
                video = ff.ff_filter(video, 'setparams', 'range=limited:colorspace=bt470bg')
                if processing and processing[5] == 'sdr1':
                    video = ff.ff_filter(video,'setparams','range=limited:colorspace=bt470bg:color_primaries=bt709:color_trc=bt709')
                    options['video_params']['x264-params'] = 'range=tv:colorprim=bt709:transfer=bt709:colormatrix=bt470bg'
                    options['mux_params'] = {'movflags': '+write_colr'}
                audio = streams['audio'] if operation == 'encode-multitrack' else None
                video = editing_intermediate(video, options)
                video.encode(audio, options).run()
            if not os.path.isfile(output) or os.path.getsize(output) == 0:
                raise RuntimeError('BMF graph produced no media output')
            print('BMF_GRAPH_DONE ' + operation + ' size=' + str(os.path.getsize(output)), flush=True)
            """.replace("# DISPLAY_FILTER", DISPLAY_FILTER);

    /**
     * Multi-input composite program: every input is decoded, reset to PTS 0, normalized to the
     * bounded output resolution/frame rate and concatenated. The lowerer guarantees contiguous,
     * fully covering inputs, so concatenation preserves every timeline position; a gap is rejected
     * before this program is ever produced.
     */
    static final String COMPOSITE_GRAPH_PROGRAM = """
            import importlib
            import os
            import sys
            import bmf
            ff = importlib.import_module('bmf.builder.ff_filter')
            count = int(sys.argv[1])
            inputs = sys.argv[2:2 + count]
            output = sys.argv[2 + count]
            duration = sys.argv[3 + count]
            rate, raster = sys.argv[4 + count:6 + count]
            print('BMF_GRAPH_START composite inputs=' + str(count), flush=True)
            graph = bmf.graph()
            clips = []
            for path in inputs:
                video = graph.decode({'input_path': path})['video']
                video = ff.setpts(video, 'PTS-STARTPTS')
                video = ff.scale(video, raster)
                video = ff.fps(video, rate)
                # BMF drops the final frame of every decoded/normalized segment; holding exactly one
                # frame restores the authored frame count without duplicating visible content.
                video = ff.ff_filter([video], 'tpad', stop='1', stop_mode='clone')
                clips.append(video)
            composed = clips[0] if len(clips) == 1 else ff.concat(*clips, n=len(clips), v=1, a=0)
            composed.encode(None, {'output_path': output, 'format': 'mp4',
                                   'video_params': {'codec': 'libx264', 'pix_fmt': 'yuv420p'}}).run()
            if not os.path.isfile(output) or os.path.getsize(output) == 0:
                raise RuntimeError('BMF composite graph produced no media output')
            print('BMF_GRAPH_DONE composite expected=' + duration + ' size=' + str(os.path.getsize(output)), flush=True)
            """;

    /** Builds a native BMF graph from typed, extent-relative placements. */
    static final String MULTITRACK_GRAPH_PROGRAM = """
            from fractions import Fraction
            import importlib
            import math
            import os
            import re
            import sys
            import bmf

            ff = importlib.import_module('bmf.builder.ff_filter')
            count = int(sys.argv[1])
            paths = sys.argv[2:2 + count]
            output, duration, rate, raster = sys.argv[2 + count:6 + count]
            canvas_width, canvas_height = map(int, raster.split('x'))
            placements = [value.split(',') for value in sys.argv[6 + count:6 + 2 * count]]
            subtitles = [value.split(',') for value in sys.argv[6 + 2 * count:]]
            # Bound the native filters' private per-input caches as well as
            # scheduler edge queues. On unequal branches the early source must
            # wait for the filter's hunger signal rather than filling its cache.
            def scale_points(placement):
                return ([p.split(';') for p in placement[18].split('~')[4].split('|')]
                        if len(placement) == 19 else [])

            def uses_scaled_viewport(points):
                return any(int(p[1]) != 1000000 for p in points)

            pictures = [p for p in placements if p[0] == 'V']
            if any(';layer=' in p[16] for p in pictures):
                # Each unfused filter owns a pool. Bound their combined concurrency on layered jobs.
                os.environ['BMF_FILTERGRAPH_THREADS'] = '2'
            options = {'hungry_check': 1}
            partial_motion = any(';motion=' in p[16] and Fraction(p[16].split(';')[7]) > 0 for p in pictures)
            # A layer blend synchronizes two RGBA overlay branches. Keep their first-frame
            # demand independent on interior ranges, including a scaled legacy backdrop.
            layer_range = any(';layer=' in p[16] and (Fraction(p[1]) > 0 or Fraction(p[16].split(';')[7]) > 0)
                              for p in pictures)
            separate_filters = (layer_range or ((partial_motion or any(';mask=' in p[16] for p in pictures))
                                and not any(uses_scaled_viewport(scale_points(p)) for p in pictures)))
            if separate_filters:
                # The mask or picture-channel input can start on a later clock than the overlay.
                # Both must be able to request their own first frame through bounded queues.
                options['optimize_graph'] = False
            graph = bmf.graph(options)

            def decode_picture(path):
                return graph.decode({'input_path': path, 'dec_params': {'threads': '2'}})['video']

            print('BMF_GRAPH_START multitrack-composite inputs=' + str(count), flush=True)

            # PICTURE_CHANNEL_MODULE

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

            def transformed(video, placement, fx, animated_scale, mask, blur, spatial, motion, shape):
                # kind,start,end,gain,mute,pan,posx,posy,scalex,scaley,rot,cropl,cropr,cropt,cropb,opacity,fx
                px = round(float(placement[6]) * canvas_width)
                py = round(float(placement[7]) * canvas_height)
                sx, sy = float(placement[8]), float(placement[9])
                rot = float(placement[10])
                opacity = float(placement[15])
                brightness, contrast, saturation = float(fx[0]), float(fx[1]), float(fx[2])
                grayscale = fx[3] == '1'
                fade_in, fade_out = float(fx[4]), float(fx[5])
                effect_enabled = fx[6] == '1'
                authored_duration, dissolve_duration = float(fx[8]), float(fx[9])
                video = ff.ff_filter(video, 'format', 'rgba')
                if effect_enabled:
                    if brightness != 0 or contrast != 1:
                        value = '(val*' + str(1 + brightness) + '-127.5)*' + str(contrast) + '+127.5'
                        video = ff.ff_filter(video, 'lutrgb',
                                             'r=' + value + ':g=' + value + ':b=' + value)
                    saturation = 0 if grayscale else saturation
                    if saturation != 1:
                        weights = (0.299, 0.587, 0.114)
                        coefficients = []
                        for output_channel, out_name in enumerate('rgb'):
                            for input_channel, in_name in enumerate('rgb'):
                                coefficient = (1 - saturation) * weights[input_channel]
                                if input_channel == output_channel:
                                    coefficient += saturation
                                coefficients.append(out_name + in_name + '=' + str(coefficient))
                        video = ff.ff_filter(video, 'colorchannelmixer', ':'.join(coefficients))
                if effect_enabled and blur:
                    video = bmf.py_module(ff.ff_filter(video, 'format', 'rgba'), 'source_box_blur',
                                          {'radius': blur}, entry='__main__:SourceBoxBlur')
                if mask:
                    keys, start, _, elapsed = mask
                    first_tick = math.ceil(Fraction(start) * output_rate)
                    first_local = Fraction(elapsed) + first_tick / output_rate - Fraction(start)
                    video = bmf.py_module(ff.ff_filter(video, 'format', 'rgba'), 'source_mask',
                                          {'keys': keys, 'first_local': str(first_local), 'rate': rate},
                                          entry='__main__:SourceMask')
                if shape:
                    video = bmf.py_module(ff.ff_filter(video, 'format', 'rgba'), 'source_shape', shape, entry='__main__:ShapeMask')
                if spatial:
                    # Source dimensions become known to FFmpeg here. Its signed int dimensions
                    # keep 2*N*m + U-1 below 2**53. The quotient is at least 1/2_000_000
                    # from a distinct integer, larger than its binary64 rounding error.
                    def edges(axis, low, high):
                        def boundary(token):
                            micros = Fraction(token) * 1_000_000
                            if micros.denominator != 1 or not 0 <= micros <= 1_000_000:
                                raise ValueError('Expected a canonical source crop edge')
                            return 'floor((2*' + axis + '*' + str(micros.numerator) + '+999999)/2000000)'
                        first = 'min(' + axis + '-1,' + boundary(low) + ')'
                        return first, 'max(1,' + boundary(high) + '-' + first + ')'
                    left, width = edges('iw', placement[11], placement[12])
                    top, height = edges('ih', placement[13], placement[14])
                    video = ff.ff_filter(video, 'crop', 'w=' + width + ':h=' + height
                                         + ':x=' + left + ':y=' + top + ':exact=1')
                else:
                    cl, cr, ct, cb = map(float, placement[11:15])
                    video = ff.ff_filter(video, 'crop', 'w=max(1,round(iw*' + str(cr - cl)
                                         + ')):h=max(1,round(ih*' + str(cb - ct) + ')):x=round(iw*' + str(cl)
                                         + '):y=round(ih*' + str(ct) + '):exact=1')
                if spatial and not motion:
                    if spatial[0] == '1':
                        video = ff.ff_filter(video, 'hflip')
                    if spatial[1] == '1':
                        video = ff.ff_filter(video, 'vflip')
                if not animated_scale:
                    width = max(1, int(round(canvas_width * sx)))
                    height = max(1, int(round(canvas_height * sy)))
                    video = ff.ff_filter(video, 'scale', str(width) + 'x' + str(height))
                video = ff.ff_filter(video, 'setsar', '1')
                if rot != 0 and not animated_scale:
                    angle = str(rot) + '*PI/180'
                    video = ff.ff_filter(video, 'rotate', 'angle=' + angle
                                         + ':ow=rotw(' + angle + '):oh=roth(' + angle
                                         + '):fillcolor=none')
                if len(fx) in (11, 14):
                    if len(fx) == 14:
                        t0, a0, span, a1 = fx[10:]
                        ramp = a0 + '+(' + a1 + '-' + a0 + ')*clip((T-(' + t0 + '))/(' + span + '),0,1)'
                    else:
                        keys = [sample.split('@') for sample in fx[10].removeprefix('opacity=').split('~')]
                        ramp = keys[0][1]
                        for (t0, a0), (t1, a1) in zip(keys, keys[1:]):
                            ramp += '+(' + a1 + '-' + a0 + ')*clip((T-(' + t0 + '))/((' + t1 + ')-(' + t0 + ')),0,1)'
                    video = ff.ff_filter(video, 'geq', r='r(X,Y)', g='g(X,Y)', b='b(X,Y)',
                                         a='alpha(X,Y)*(' + ramp + ')', interpolation='nearest')
                elif opacity < 1 and not motion:
                    video = ff.ff_filter(video, 'colorchannelmixer', 'aa=' + str(opacity))
                if effect_enabled and fade_in > 0:
                    video = ff.ff_filter(video, 'fade', 't=in:st=0'
                                         + ':d=' + str(fade_in) + ':alpha=1')
                if effect_enabled and fade_out > 0:
                    video = ff.ff_filter(video, 'fade', 't=out:st=' + str(authored_duration - fade_out)
                                         + ':d=' + str(fade_out) + ':alpha=1')
                if dissolve_duration > 0:
                    video = ff.ff_filter(video, 'fade', 't=in:st=0'
                                         + ':d=' + str(dissolve_duration) + ':alpha=1')
                return video, px, py

            def smoothstep_expression(u):
                return '((' + u + ')*(' + u + ')*(3-2*(' + u + ')))'

            def motion_expression(samples, axis, start, elapsed, clock):
                points = [sample.split(';') for sample in samples.split('|')]
                local = '(' + clock + '-(' + start + ')+(' + elapsed + '))'
                expression = points[0][axis]
                for left, right in zip(points, points[1:]):
                    delta = str(int(right[axis]) - int(left[axis]))
                    span = str(Fraction(right[0]) - Fraction(left[0]))
                    u = 'clip((' + local + '-(' + left[0] + '))/(' + span + '),0,1)'
                    q = smoothstep_expression(u) if left[-1] == 'S' else u
                    expression += '+(' + delta + ')*' + q
                return expression

            def position_layer(layer, samples, start, elapsed, static_x=0, static_y=0, pushes=(), vertical=None, offset=(0, 0)):
                points = [sample.split(';') for sample in samples.split('|')] if samples else []
                moving = points and any(point[1:3] != points[0][1:3] for point in points[1:])
                if points and not moving:
                    static_x = (int(points[0][1]) * canvas_width + 500000) // 1000000
                    static_y = (int(points[0][2]) * canvas_height + 500000) // 1000000
                if not moving and not pushes and vertical is None:
                    return layer, round(static_x + offset[0]), round(static_y + offset[1])

                def coordinate(axis, pixels, clock):
                    # Both filters see the same output frame lattice. Keep the provider's
                    # placement precision at 1/256 output pixel and snap exact pixel holds.
                    frame = 'floor(' + clock + '*(' + rate + ')+0.5)'
                    grid = '(' + frame + '/(' + rate + '))'
                    value = str(static_x if axis == 1 else static_y)
                    if moving:
                        authored = motion_expression(samples, axis, start, elapsed, grid)
                        value = 'floor((' + authored + ')*' + str(pixels) + '*256/1000000+0.5)/256'
                    if offset[axis - 1]:
                        value = '(' + value + '+(' + str(offset[axis - 1]) + '))'
                    if axis == 2 and vertical is not None:
                        value = '(' + value + '+floor((' + vertical(frame) + ')*256+0.5)/256)'
                    translation = push_pixels(pushes, axis, frame)
                    if translation:
                        value = '(' + value + '+(' + translation + '))'
                    return value

                x = coordinate(1, canvas_width, 't')
                y = coordinate(2, canvas_height, 't')
                fx = 'mod(' + coordinate(1, canvas_width, 'T') + ',1)'
                fy = 'mod(' + coordinate(2, canvas_height, 'T') + ',1)'
                shifted = 'gt(mod(' + x + ',1)+mod(' + y + ',1),0)'

                # FFmpeg overlay truncates coordinates even in RGB. Split out the integer
                # portion and sample only the subject at the complementary fractional
                # phase. The one-pixel transparent halo preserves edge contribution
                # and off-canvas clipping without increasing the output canvas.
                layer = ff.ff_filter(layer, 'format', 'gbrap')
                layer = ff.ff_filter(layer, 'pad', 'w=iw+2:h=ih+2:x=1:y=1:color=black@0')
                layer = ff.ff_filter(layer, 'premultiply', inplace=1, enable=shifted)
                # geq evaluates each row from X=0, including when rows are slice-threaded.
                # Cache the phase in each expression's registers once per row, not per pixel.
                phase = 'if(eq(X,0),st(0,' + fx + ')+st(1,' + fy + '),0);'
                sample_at = '(X-ld(0),Y-ld(1))'
                layer = ff.ff_filter(layer, 'geq', r=phase + 'r' + sample_at,
                                     g=phase + 'g' + sample_at, b=phase + 'b' + sample_at,
                                     a=phase + 'alpha' + sample_at, interpolation='bilinear', enable=shifted)
                layer = ff.ff_filter(layer, 'unpremultiply', inplace=1, enable=shifted)
                return layer, 'floor(' + x + ')-1', 'floor(' + y + ')-1'

            output_rate = Fraction(rate)

            def frame_curve(points, axis, origin, first_frame, counter='N', sample_rate=output_rate):
                # Resolve every threshold and the first sample in each interval before
                # conversion to AVExpr doubles. GEQ's N is local to the aligned clip.
                knots = [(Fraction(p[0]) + origin) * sample_rate for p in points]
                cuts = [math.ceil(k) - first_frame for k in knots]
                expression = points[-1][axis]
                for i in range(len(points) - 2, -1, -1):
                    first, end = cuts[i:i+2]
                    if first == end:
                        continue  # No output sample in this exact half-open interval.
                    left, right = int(points[i][axis]), int(points[i+1][axis])
                    span = knots[i+1] - knots[i]
                    phase = first + first_frame - knots[i]
                    if points[i][-1] == 'S' and left != right:
                        u0 = phase / span
                        if end - first == 1:
                            line = str(left + (right - left) * u0 * u0 * (3 - 2 * u0))
                        else:
                            u = '((' + str(u0) + ')+(' + counter + '-(' + str(first) + '))/(' + str(span) + '))'
                            line = str(left) + '+(' + str(right - left) + ')*' + smoothstep_expression(u)
                    else:
                        step = Fraction(right - left) / span
                        line = str(left + step * phase)
                        if end - first > 1 and step:
                            line += '+(' + counter + '-(' + str(first) + '))*(' + str(step) + ')'
                    expression = 'if(lt(' + counter + ',' + str(end) + '),' + line + ',' + expression + ')'
                return 'if(lt(' + counter + ',' + str(cuts[0]) + '),' + points[0][axis] + ',' + expression + ')'

            def scaled_viewport(layer, placement, origin, first_frame, scales, static_x, static_y, pushes, spatial):
                positions = [sample.split(';') for sample in placement[17].split('|')] if placement[17] else []
                moving = positions and any(p[1:3] != positions[0][1:3] for p in positions[1:])
                if positions and not moving:
                    static_x = (int(positions[0][1]) * canvas_width + 500000) // 1000000
                    static_y = (int(positions[0][2]) * canvas_height + 500000) // 1000000

                def coordinate(axis, size, static):
                    if not moving:
                        return str(static)
                    value = frame_curve(positions, axis, origin, first_frame)
                    return 'floor((' + value + ')*' + str(size) + '*256/1000000+0.5)/256'

                width = canvas_width * Fraction(placement[8])
                height = canvas_height * Fraction(placement[9])
                largest = Fraction(max(int(p[1]) for p in scales), 1000000)
                # Keep detail for the largest effective size, not the authored static
                # footprint. Backing dimensions stay fixed and within the original
                # intermediate pixel budget. The final viewport is always canvas-sized.
                tw = max(canvas_width, math.ceil(width * largest))
                th = max(canvas_height, math.ceil(height * largest))
                budget = 8294400
                if tw * th > budget:
                    fit = math.sqrt(budget / (tw * th))
                    tw = min(max(canvas_width, int(tw * fit)), budget // canvas_height)
                    th = min(th, budget // tw)
                def texture_dimension(axis, limit, factor):
                    return 'max(1,min(' + str(limit) + ',floor((' + str(axis) + ')*' + factor + '+0.5)))'

                # Low-pass from the cropped source at the current effective dimensions.
                # Swscale widens its triangle kernel during reduction, without the
                # ringing of a cubic kernel as fine detail crosses the output lattice.
                # The scaler and GEQ use the same exact aligned frame index (n and N).
                # Padding fixes the downstream raster, so neither geometry nor the
                # frame counter restarts when swscale changes its internal footprint.
                scale_n = '((' + frame_curve(scales, 1, origin, first_frame, 'n') + ')/1000000)'
                layer = ff.ff_filter(layer, 'format', 'gbrap')
                layer = ff.ff_filter(layer, 'premultiply', inplace=1)
                layer = ff.ff_filter(layer, 'scale', 'w=' + texture_dimension(width, tw, scale_n)
                                     + ':h=' + texture_dimension(height, th, scale_n)
                                     + ':eval=frame:flags=bilinear')
                layer = ff.ff_filter(layer, 'setsar', '1')
                # GEQ clamps its sample origin to the penultimate texel. Retain
                # two transparent texels at the right/bottom even at peak zoom.
                layer = ff.ff_filter(layer, 'pad', 'w=' + str(tw + 3) + ':h=' + str(th + 3)
                                     + ':x=1:y=1:color=black@0:eval=frame')

                radians = math.radians(float(placement[10]))
                cos, sin = math.cos(radians), math.sin(radians)
                # Ignore trig residue at quadrantal rotations, where the exact basis is integral.
                if float(placement[10]) % 90 == 0:
                    cos, sin = round(cos), round(sin)
                rw = abs(cos) * float(width) + abs(sin) * float(height)
                rh = abs(sin) * float(width) + abs(cos) * float(height)
                center_x, center_y = (float(spatial[2]), float(spatial[3])) if spatial else (rw / 2, rh / 2)
                multiplier = '((' + frame_curve(scales, 1, origin, first_frame) + ')/1000000)'
                x, y = coordinate(1, canvas_width, static_x), coordinate(2, canvas_height, static_y)
                # Compose in output coordinates before clipping the animated viewport.
                frame = '(N+' + str(first_frame) + ')'
                dx, dy = (push_pixels(pushes, axis, frame) for axis in (1, 2))
                if dx:
                    x = '(' + x + '+(' + dx + '))'
                if dy:
                    y = '(' + y + '+(' + dy + '))'
                phase = ('if(eq(X,0),st(0,' + multiplier + ')+st(1,' + x + ')+st(2,' + y
                         + ')+st(3,' + str(center_x) + '*ld(0))+st(4,' + str(center_y) + '*ld(0))'
                         + '+st(5,' + texture_dimension(width, tw, 'ld(0)') + ')'
                         + '+st(6,' + texture_dimension(height, th, 'ld(0)') + '),0);')
                dx, dy = '(X+0.5-ld(1)-ld(3))', '(Y+0.5-ld(2)-ld(4))'
                # Undo the rotation about the scaled bounds' center, then both
                # effective axes. Convert normalized edge positions to texel centers
                # with the one-pixel transparent halo included.
                u = '((' + str(cos) + '*' + dx + '+' + str(sin) + '*' + dy + ')/((' + str(width) + ')*ld(0))+0.5)'
                v = '((' + str(-sin) + '*' + dx + '+' + str(cos) + '*' + dy + ')/((' + str(height) + ')*ld(0))+0.5)'
                sample_at = '(' + u + '*ld(5)+0.5,' + v + '*ld(6)+0.5)'
                layer = ff.ff_filter(layer, 'geq', r=phase + 'r' + sample_at, g=phase + 'g' + sample_at,
                                     b=phase + 'b' + sample_at, a=phase + 'alpha' + sample_at, interpolation='bilinear')
                layer = ff.ff_filter(layer, 'unpremultiply', inplace=1)
                return ff.ff_filter(layer, 'crop', 'w=' + str(canvas_width) + ':h=' + str(canvas_height) + ':x=0:y=0:exact=1')

            def picture_sides(token):
                if not token:
                    return []
                start, _, elapsed, authored, incoming, outgoing = map(Fraction, token[:6])
                directions = token[6:8] if len(token) >= 8 else ('L', 'L')
                curves = token[8:10] if len(token) == 10 else ('L', 'L')
                origin = start - elapsed
                return [(True, origin, incoming, directions[0], curves[0]),
                        (False, origin + authored - outgoing, outgoing, directions[1], curves[1])]

            def push_pixels(sides, axis, frame):
                directions, extent = (('A', 'D'), canvas_width) if axis == 1 else (('U', 'V'), canvas_height)
                parts = []
                for incoming, cut, length, direction, curve in sides:
                    if direction not in directions:
                        continue
                    p = 'clip((' + frame + '/(' + rate + ')-(' + str(cut) + '))/(' + str(length) + '),0,1)'
                    q = p if curve == 'L' else '(' + p + '*' + p + '*(3-2*' + p + '))'
                    # Left and up travel toward the negative output coordinate.
                    sign = '-' if direction == directions[0] else ''
                    amount = '(' + q + '-1)' if incoming else q
                    parts.append('(' + sign + str(extent) + '*' + amount + ')')
                return '+'.join(parts)

            def frames_visible(onset, end):
                number = 'floor(t*(' + rate + ')+0.5)'
                return '(1+sgn(' + number + '-' + str(onset) + '+0.5))*(1-sgn(' + number + '-' + str(end) + '+0.5))'

            video_inputs = [(path, placement) for path, placement in zip(paths, placements)
                            if placement[0] == 'V']
            layered = any(';layer=' in p[16] for _, p in video_inputs)
            animated_composition = layered or any(';motion=' in placement[16] for _, placement in video_inputs)
            def blank_backdrop():
                frame = ff.trim(decode_picture(video_inputs[0][0]), end_frame=1)
                frame = ff.scale(frame, raster)
                frame = ff.ff_filter(frame, 'format', 'rgba')
                frame = ff.ff_filter(frame, 'colorchannelmixer', 'aa=0')
                frame = ff.ff_filter(frame, 'tpad', stop_duration=duration, stop_mode='clone')
                frame = ff.ff_filter(frame, 'fps', rate)
                return ff.trim(frame, end_frame=math.ceil(Fraction(duration) * output_rate))

            if layered:
                canvas = blank_backdrop()
            else:
                if video_inputs:
                    base = decode_picture(video_inputs[0][0])
                    canvas = ff.ff_filter(ff.scale(base, raster), 'fps', rate)
                else:
                    waveform = graph.decode({'input_path': paths[0]})['audio']
                    canvas = ff.ff_filter(waveform, 'showwaves', 's=' + raster + ':r=' + rate)
                canvas = ff.ff_filter(canvas, 'drawbox', color='black', t='fill')
                canvas = ff.ff_filter(canvas, 'tpad', stop_duration=duration, stop_mode='clone')
                canvas = ff.trim(canvas, duration=duration)
            video_params = {'codec': 'libx264', 'pix_fmt': 'yuv420p', 'threads': 4}
            for path, placement in video_inputs:
                start, end = placement[1], placement[2]
                scales = scale_points(placement)
                animated_scale = uses_scaled_viewport(scales)
                if animated_scale:
                    exact_start, exact_end, elapsed, _, _ = placement[18].split('~')
                    first_frame = math.ceil(Fraction(exact_start) * output_rate)
                    end_frame = math.ceil(Fraction(exact_end) * output_rate)
                    if first_frame >= end_frame:
                        continue
                clip = decode_picture(path)
                clip = ff.ff_filter(clip, 'fps', rate)
                clip = ff.ff_filter(clip, 'tpad', stop='1', stop_mode='clone')
                fx = placement[16].split(';')
                layer = fx.pop()[6:].split('!') if fx[-1].startswith('layer=') else None
                blend, *geometry = layer[0].split(':') if layer else ['NORMAL']
                spatial = fx.pop()[8:].split('|') if fx[-1].startswith('spatial=') else None
                motion = fx.pop()[7:].split('!') if fx[-1].startswith('motion=') else None
                blur = int(fx.pop()[5:]) if fx[-1].startswith('blur=') else 0
                mask = fx.pop()[5:].split('|') if fx[-1].startswith('mask=') else None
                if layer:
                    video_params['preset'] = 'veryfast'
                if mask or spatial or motion or layer:
                    # Preserve fine transformed color and alpha edges through the final delivery encode.
                    video_params['crf'] = '16'
                wipe = fx.pop()[5:].split('|') if fx[-1].startswith('wipe=') else None
                sides = [side for side in picture_sides(wipe) if side[2]]
                pushes = [side for side in sides if side[3] in ('A', 'D', 'U', 'V')]
                if wipe and Fraction(wipe[4]):
                    fx[9] = '0'  # Paired picture transitions preserve authored alpha.
                # Evaluate using timestamps relative to the authored clip, then place on output.
                clip = ff.setpts(clip, 'PTS-STARTPTS+' + fx[7] + '/TB')
                shape = None
                if geometry:
                    exact_start, exact_end, elapsed, authored_duration, pivot_x, pivot_y = layer[1:]
                    local = Fraction(elapsed) + math.ceil(Fraction(exact_start) * output_rate) / output_rate - Fraction(exact_start)
                    shape = {'shape': geometry, 'curves': motion[0] if motion else '', 'first_local': str(local), 'rate': rate}
                    if not motion and len(placement) == 17 and len(fx) == 10:
                        motion = ['', *layer[1:]]
                clip, px, py = transformed(clip, placement, fx, animated_scale or motion, mask, blur, spatial, bool(motion), shape)
                if motion:
                    curves, exact_start, exact_end, elapsed, authored_duration, pivot_x, pivot_y = motion
                    first_frame = math.ceil(Fraction(exact_start) * output_rate)
                    end_frame = math.ceil(Fraction(exact_end) * output_rate)
                    if first_frame >= end_frame:
                        continue
                    local = Fraction(elapsed) + first_frame / output_rate - Fraction(exact_start)
                    options = {'first_local': str(local), 'rate': rate, 'raster': [canvas_width, canvas_height],
                               'curves': curves, 'base': [float(placement[i]) for i in (6, 7, 8, 9, 10, 15)],
                               'pivot': [int(pivot_x)/1e6, int(pivot_y)/1e6,
                                         bool(spatial and spatial[0]=='1'), bool(spatial and spatial[1]=='1'), bool(spatial)]}
                    clip = bmf.py_module(ff.ff_filter(clip, 'format', 'rgba'), 'picture_channels', options,
                                         entry='__main__:PictureChannels')
                    clip = ff.ff_filter(clip, 'settb', 'expr=' + str(1 / output_rate))
                    clip = ff.setpts(clip, 'N+' + str(first_frame))
                    clip, px, py = position_layer(clip, '', start, elapsed, pushes=pushes)
                    visible = frames_visible(first_frame, end_frame)
                elif animated_scale:
                    origin = Fraction(exact_start) - Fraction(elapsed)
                    clip = ff.ff_filter(clip, 'settb', 'expr=' + str(1 / output_rate))
                    clip = ff.setpts(clip, 'N+' + str(first_frame))
                    clip = scaled_viewport(clip, placement, origin, first_frame, scales, px, py, pushes, spatial)
                    # The scale filter changes the texture size per frame. Keep its viewport
                    # output on a bounded BMF edge before the overlay requests its next input.
                    # Otherwise filter fusion can leave both sides waiting for a hunger signal.
                    clip = bmf.py_module(clip, 'pass_through', {}, entry='bmf.modules.pass_through:pass_through')
                    px, py = 0, 0
                    visible = frames_visible(first_frame, end_frame)
                else:
                    if wipe or mask:
                        timing = wipe if wipe else mask[1:]
                        first_frame = math.ceil(Fraction(timing[0]) * output_rate)
                        end_frame = math.ceil(Fraction(timing[1]) * output_rate)
                        if first_frame >= end_frame:
                            continue
                        clip = ff.ff_filter(clip, 'settb', 'expr=' + str(1 / output_rate))
                        clip = ff.setpts(clip, 'N+' + str(first_frame))
                        visible = frames_visible(first_frame, end_frame)
                    else:
                        clip = ff.setpts(clip, 'PTS-STARTPTS+' + start + '/TB')
                        visible = '(1+sgn(t-' + start + '+0.000000001))*(1-sgn(t-' + end + '+0.000000001))'
                    position = placement[17] if len(placement) > 17 else ''
                    offset = (0, 0)
                    if spatial:
                        angle = math.radians(float(placement[10]))
                        w = max(1, round(canvas_width * float(placement[8])))
                        h = max(1, round(canvas_height * float(placement[9])))
                        rw = abs(w * math.cos(angle)) + abs(h * math.sin(angle))
                        rh = abs(w * math.sin(angle)) + abs(h * math.cos(angle))
                        offset = float(spatial[2]) - rw / 2, float(spatial[3]) - rh / 2
                    if position or pushes or spatial:
                        clip, px, py = position_layer(clip, position, start, fx[7], px, py, pushes, offset=offset)
                masks = [side for side in sides if side not in pushes]
                if masks:
                    # Both participants use the shared cut on the exact output lattice.
                    alpha = 'alpha(X,Y)'
                    for incoming, cut, length, direction, curve in masks:
                        test = 'lt' if incoming else 'gte'
                        vertical = direction in ('T', 'B')
                        extent = canvas_height if vertical else canvas_width
                        coordinate = 'Y' if vertical else 'X'
                        offset = re.sub(r'\\bt\\b', 'T', str(py if vertical else px))
                        # Only the mask edge is eased. Decode, source PTS and placement stay linear.
                        magnitude = 1 if curve == 'S' else extent
                        step = magnitude / (length * output_rate)
                        edge0 = -cut * magnitude / length
                        denom = math.lcm(edge0.denominator, step.denominator)
                        edge = '(' + str(int(edge0 * denom)) + '+(N+' + str(first_frame)
                        edge += ')*' + str(int(step * denom)) + ')'
                        if curve == 'S':
                            # Compare in integer space at ordinary frame lattices, including center ties.
                            # Normalize unusually large periods before multiplying the cubic.
                            if 6 * extent * denom**3 < 2**53:
                                d = str(denom)
                                n = 'clip(' + edge + ',0,' + d + ')'
                                edge = str(extent) + '*' + n + '*' + n + '*(3*' + d + '-2*' + n + ')'
                                denom = denom**3
                            else:
                                p = 'clip(' + edge + '/' + str(denom) + ',0,1)'
                                edge = str(extent) + '*' + p + '*' + p + '*(3-2*' + p + ')'
                                denom = 1
                        center = '(' + coordinate + '+0.5+(' + offset + '))'
                        if direction in ('R', 'B'):
                            center = '(' + str(extent) + '-' + center + ')'
                        center += '*' + str(denom)
                        alpha += '*' + test + '(' + center + ',' + edge + ')'
                    clip = ff.ff_filter(clip, 'geq', r='r(X,Y)', g='g(X,Y)', b='b(X,Y)',
                            a=alpha, interpolation='nearest')
                if animated_composition:
                    # Synchronize every layer in the animated composition. A canvas extended
                    # from a shorter source can carry rounded timestamps after tpad and overlay.
                    # The outgoing layer must also release its last frame at the exact cut.
                    canvas = ff.ff_filter(canvas, 'settb', 'expr=' + str(1 / output_rate))
                    canvas = ff.setpts(canvas, 'N')
                if blend == 'NORMAL':
                    canvas = ff.overlay(canvas, clip, x=str(px), y=str(py), enable=visible, format='rgb')
                else:
                    if (motion or animated_scale) and px == 0 and py == 0:
                        # The sampled picture is already canvas-sized. Add transparent frame
                        # ticks on its own stream so a delayed placement never needs a second
                        # full-duration decoder and overlay to schedule its first picture.
                        placed = ff.trim(clip, end_frame=end_frame - first_frame)
                        placed = ff.ff_filter(placed, 'format', 'rgba')
                        placed = ff.setpts(placed, 'PTS-STARTPTS')
                        output_frames = math.ceil(Fraction(duration) * output_rate)
                        placed = ff.ff_filter(placed, 'tpad', start=first_frame, stop=output_frames-end_frame, color='black@0')
                        placed = ff.ff_filter(placed, 'settb', 'expr=' + str(1 / output_rate))
                        placed = ff.setpts(placed, 'N')
                    else:
                        placed = ff.overlay(blank_backdrop(), clip, x=str(px), y=str(py), enable=visible, format='rgb')
                    pair = ff.ff_filter([ff.ff_filter(canvas, 'format', 'rgba'), ff.ff_filter(placed, 'format', 'rgba')],
                                        'hstack', inputs=2, shortest=1)
                    canvas = bmf.py_module(pair, 'picture_blend', {'mode': blend}, entry='__main__:LayerBlend')
            if layered:
                # RGB code zero is presentation black. A carried YUV limited-range flag
                # would make premultiply add a 16-code pedestal to transparent RGB.
                canvas = ff.ff_filter(ff.ff_filter(canvas, 'format', 'gbrap'), 'setrange', 'full')
                canvas = ff.ff_filter(canvas, 'premultiply', inplace=1)
                canvas = ff.ff_filter(canvas, 'format', 'gbrp')

            def still_at_output_rate(path):
                block = decode_picture(path)
                # Duplicate pixels first, then assign one exact output-frame tick to each duplicate.
                block = ff.ff_filter(block, 'format', 'rgba')
                frames = -(-Fraction(duration) * output_rate // 1)
                block = ff.loop(block, loop=frames - 1, size=1, start=0)
                block = ff.ff_filter(block, 'settb', 'expr=' + str(1 / output_rate))
                return ff.setpts(block, 'N')

            if subtitles:
                raster_paths = {fields[index] for fields in subtitles for index in (5, 8, 12) if len(fields) > index and fields[index]}
                print('BMF_SUBTITLE_RASTERS unique=' + str(len(raster_paths)) + ' layers=' + str(len(subtitles))
                      + ' bytes=' + str(sum(os.path.getsize(path) for path in raster_paths)), flush=True)
            def cue_opacity(layer, samples, start, elapsed, envelope=None):
                authored = any(point.split(';')[3] != '1000000' for point in samples.split('|'))
                if not authored and envelope is None:
                    return layer
                alpha = motion_expression(samples, 3, start, elapsed, 'T') if authored else '1000000'
                gain = '(' + alpha + ')/1000000'
                if envelope is not None:
                    gain += '*(' + envelope('N') + ')'
                return ff.ff_filter(layer, 'geq', r='r(X,Y)', g='g(X,Y)', b='b(X,Y)',
                                    a='alpha(X,Y)*' + gain, interpolation='nearest')

            def cue_progress(origin, length, frame):
                # N is the output frame count for this still raster, including a cropped render.
                # Convert the exact origin and length to that lattice before AVExpr evaluation.
                origin, length = origin * output_rate, length * output_rate
                denominator = math.lcm(origin.denominator, length.denominator)
                return ('clip(((' + frame + ')*' + str(denominator) + '-(' + str(int(origin * denominator))
                        + '))/(' + str(int(length * denominator)) + '),0,1)')

            for onset, end, start, elapsed, samples, path, *style in subtitles:
                block = still_at_output_rate(path)
                if style and style[0]:
                    fade_start, fade_duration, selected_path = style[:3]
                    begin = Fraction(start) - Fraction(elapsed) + Fraction(fade_start)
                    local = 'clip((T-(' + str(begin) + '))/(' + fade_duration + '),0,1)'
                    selected = ff.ff_filter(still_at_output_rate(selected_path), 'geq',
                                            r='r(X,Y)', g='g(X,Y)', b='b(X,Y)',
                                            a='alpha(X,Y)*' + local, interpolation='nearest')
                    block = ff.overlay(block, selected, x='0', y='0', format='rgb')
                    block = ff.ff_filter(block, 'format', 'rgba')
                animation = style[7].split(';') if len(style) > 7 else None
                decoration = style[3:7] if len(style) >= 7 and style[3] else None
                alpha, vertical = None, None
                if animation:
                    cue_duration, entrance, exit, fade_in, slide = map(Fraction, animation)
                    cue_origin = Fraction(start) - Fraction(elapsed)
                    if fade_in or exit:
                        def alpha(frame):
                            gain = cue_progress(cue_origin, entrance, frame) if fade_in else '1'
                            if exit:
                                gain += '*(1-' + cue_progress(cue_origin + cue_duration - exit, exit, frame) + ')'
                            return gain
                    if slide:
                        def vertical(frame):
                            return (str(slide * canvas_height / 1000000) + '*(1-'
                                    + cue_progress(cue_origin, entrance, frame) + ')')
                    if decoration:
                        first, last, offset, sprite_path = decoration
                        size = style[8]
                        block = ff.ff_filter(block, 'pad', 'w=max(iw,' + str(int(offset) + int(size))
                                             + '):h=max(ih,' + size + '):x=0:y=0:color=black@0')
                        block = ff.overlay(block, still_at_output_rate(sprite_path), x=offset, y='0',
                                           enable=frames_visible(first, last), format='rgb')
                        block = ff.ff_filter(block, 'format', 'rgba')
                block, px, py = position_layer(cue_opacity(block, samples, start, elapsed, alpha), samples, start, elapsed,
                                               vertical=vertical)
                canvas = ff.overlay(canvas, block, x=str(px), y=str(py), enable=frames_visible(onset, end), format='rgb')
                if decoration and not animation:
                    first, last, offset, sprite_path = decoration
                    sprite = cue_opacity(still_at_output_rate(sprite_path), samples, start, elapsed)
                    sprite, sprite_x, sprite_y = position_layer(sprite, samples, start, elapsed)
                    canvas = ff.overlay(canvas, sprite, x='(' + str(sprite_x) + ')+' + offset, y=str(sprite_y),
                                        enable=frames_visible(first, last), format='rgb')

            audio_inputs = []
            for path, placement in zip(paths, placements):
                if placement[0] != 'A':
                    continue
                start, end = placement[1], placement[2]
                gain, mute, pan = placement[3], placement[4], placement[5]
                audio = graph.decode({'input_path': path})['audio']
                sample_rate = Fraction(48000)
                # Keep physical placement on the existing decimal clock for every gain state.
                delay_samples = round(Fraction(start) * sample_rate)
                envelope_spec = placement[17].split('~') if len(placement) == 18 else None
                if envelope_spec is not None:
                    exact_start, elapsed, rendered_duration, samples, *edges = envelope_spec
                    origin = Fraction(exact_start) - Fraction(elapsed)
                    fade_in, fade_out, crossfade_in, crossfade_out = map(Fraction, (edges + ['0'] * 4)[:4])
                    rendered_end = Fraction(rendered_duration)
                if envelope_spec is not None and (fade_out or crossfade_out):
                    # Keep every output sample strictly before the exact outgoing edge.
                    # FFmpeg duration trimming can round a fractional end down.
                    exact_end = min(origin + rendered_end, Fraction(duration))
                    length = max(0, math.ceil(exact_end * sample_rate) - delay_samples)
                    audio = ff.atrim(audio, end_sample=str(length))
                else:
                    audio = ff.atrim(audio, duration=str(float(Fraction(end) - Fraction(start))))
                audio = ff.asetpts(audio, 'PTS-STARTPTS')
                level = 0.0 if mute == '1' else float(gain)
                if envelope_spec is not None and level != 0:

                    def envelope(points):
                        # Local sample n lands at n + delay_samples, even when the authored
                        # edge or key lies between two physical output samples.
                        return '(' + frame_curve(points, 1, origin, delay_samples, 'n', sample_rate) + ')/1000000'

                    factors = []
                    if samples:
                        points = [key.split(';') for key in samples.split('|')]
                        if any(int(p[1]) != 1000000 for p in points):
                            factors.append(envelope(points))
                    # Keep the authored edge on the clip clock. Only the shared
                    # cut can extend the outgoing end beyond that clock.
                    clip_end = rendered_end - crossfade_out
                    for attack in (fade_in, crossfade_in):
                        if attack:
                            factors.append(envelope([('0', '0'), (str(attack), '1000000')]))
                    for release, edge_end in ((fade_out, clip_end), (crossfade_out, rendered_end)):
                        if release:
                            factors.append(envelope([(str(edge_end - release), '1000000'), (str(edge_end), '0')]))
                    if factors:
                        audio = ff.ff_filter(audio, 'aresample', '48000')
                        audio = ff.ff_filter(audio, 'aformat', channel_layouts='stereo')
                        env = '*'.join(factors)
                        audio = ff.ff_filter(audio, 'aeval', exprs='val(0)*' + env + '|val(1)*' + env,
                                             channel_layout='stereo')
                audio = ff.adelay(audio, delays=str(delay_samples) + 'S', all=1)
                audio = ff.ff_filter(audio, 'aformat', channel_layouts='stereo')
                audio = ff.ff_filter(audio, 'volume', str(level))
                left = (1.0 - float(pan)) / 2.0
                right = (1.0 + float(pan)) / 2.0
                audio = ff.ff_filter(audio, 'pan', 'stereo|c0=' + str(left) + '*c0|c1=' + str(right) + '*c1')
                # A separate padding node must stop producing silence even when the
                # downstream trim has already received its last sample.
                padded = ff.ff_filter(audio, 'apad', 'whole_dur=' + duration)
                audio_inputs.append(ff.atrim(padded, duration=duration))

            mixed = None
            if audio_inputs:
                mixed = (ff.amix(audio_inputs, inputs=len(audio_inputs), duration='first', dropout_transition=0)
                         if len(audio_inputs) > 1 else audio_inputs[0])
                mixed = ff.ff_filter(mixed, 'volume', str(len(audio_inputs) / 2))
                mixed = ff.ff_filter(mixed, 'aformat', sample_fmts='s16')
            if separate_filters or layered:
                # The overlay can repeat the terminal picture while its inputs flush.
                canvas = ff.trim(canvas, end_frame=math.ceil(Fraction(duration) * output_rate))
            encoder = canvas.encode(mixed, {'output_path': output, 'format': 'mp4',
                                  'video_params': video_params,
                                  'audio_params': {'codec': 'aac', 'sample_rate': 48000, 'channels': 2}})
            if layered:
                # Bound buffering in *frames*, including each 8 MiB HD RGBA stream.
                # The installed BMF builder serializes node metadata to the engine.
                graph.generate_config_file(file_name='')
                config = graph.get_graph_config()
                for node in config.get_nodes():
                    node.get_meta_info().queue_length_limit = 2
                graph.run_by_config(config)
            else:
                encoder.run()
            if not os.path.isfile(output) or os.path.getsize(output) == 0:
                raise RuntimeError('BMF multitrack graph produced no media output')
            print('BMF_GRAPH_DONE multitrack-composite size=' + str(os.path.getsize(output)), flush=True)
            """.replace("# PICTURE_CHANNEL_MODULE", BmfPictureChannelProgram.MODULE);

    private static String fxToken(BmfCpuTranscodePlan.TimedInput input) {
        var e = input.effect();
        return e.brightness() + ";" + e.contrast() + ";" + e.saturation() + ";"
                + (e.grayscale() ? "1" : "0") + ";" + e.fadeInSeconds() + ";"
                + e.fadeOutSeconds() + ";" + (e.enabled() ? "1" : "0") + ";"
                + seconds(input.elapsed()) + ";" + seconds(input.authoredDuration()) + ";"
                + seconds(input.dissolveDuration()) + input.opacityKeys().map(k -> k.multiKey() ? ";opacity=" + k.samples().canonicalSamples() : ";" + k.firstTime().toString()
                        + ";" + k.firstValue() + ";" + k.lastTime().subtract(k.firstTime()).toString() + ";" + k.lastValue()).orElse("")
                + (input.wipeDirection() != null || input.outgoingWipeDuration().ticks() > 0
                    ? ";wipe=" + input.start() + "|" + input.end() + "|" + input.elapsed()
                        + "|" + input.authoredDuration()
                        + "|" + (input.wipeDirection() != null ? input.dissolveDuration() : MediaTime.ZERO)
                        + "|" + input.outgoingWipeDuration() + wipeDirectionSuffix(input) : "")
                + e.mask().map(m -> ";mask=" + m.samples() + "|" + input.start() + "|" + input.end() + "|" + input.elapsed()).orElse("")
                + (e.blurRadiusPixels() == 0 ? "" : ";blur=" + e.blurRadiusPixels())
                + e.animation().map(a -> ";motion=" + a.samples() + "!" + input.start() + "!" + input.end() + "!"
                        + input.elapsed() + "!" + input.authoredDuration() + "!" + (long)input.transform().pivotXMicros() + "!" + (long)input.transform().pivotYMicros()).orElse("");
    }

    private final Path python;
    private final long reverseWorkspaceBytes;

    public BmfCpuRuntimeAdapter(Path python) {
        this(python, BmfReversePictureWorkspace.DEFAULT_BYTES);
    }

    BmfCpuRuntimeAdapter(Path python, long reverseWorkspaceBytes) {
        this.reverseWorkspaceBytes = BmfReversePictureWorkspace.requireLimit(reverseWorkspaceBytes);
        Objects.requireNonNull(python, "python");
        if (!python.isAbsolute() || !python.equals(python.normalize())) {
            throw new IllegalArgumentException("BMF Python must be an absolute normalized path");
        }
        this.python = python;
    }

    @Override
    public RuntimeExecutionBundle adapt(BmfCpuTranscodePlan plan, RuntimeExecutionContext context) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(context, "context");
        if (!plan.executableTaskId().equals(context.executableTaskId())
                || !plan.providerBindingPin().equals(context.providerBindingPin())) {
            throw new ProviderNativeExecutionFailure(ProviderNativeFailureCode.RUNTIME_BINDING_MISMATCH,
                    "BMF runtime requires the exact task and provider binding");
        }
        var window = plan.sourceWindow();
        var invocation = plan.compositeInputs().isEmpty()
                ? singleInvocation(plan, window)
                : compositeInvocation(plan);
        var command = new ExecutionCommand(context.executableTaskId(), context.providerBindingPin(),
                context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0, invocation);
        return new RuntimeExecutionBundle(context.executableTaskId(), context.providerBindingPin(),
                context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), List.of(command));
    }

    private ProcessInvocationSpec singleInvocation(BmfCpuTranscodePlan plan, java.util.Optional<BmfCpuTranscodePlan.SourceWindow> window) {
        if (plan.representation() != null) {
            var profile = plan.representation();
            return ProcessInvocationSpec.of(python.toString(),List.of("-s","-c",REPRESENTATION_PROGRAM,
                    materializedInputToken(plan.inputId()),ProviderNativeOutputFiles.RENDER_OUTPUT,
                    plan.operation().operationKey(),"0","0",rasterToken(plan),Integer.toString(profile.rotation()),
                    profile.purpose().name(),profile.inputMatrix(),profile.inputRange()));
        }
        var arguments = new java.util.ArrayList<>(List.of("-s", "-c", GRAPH_PROGRAM,
                materializedInputToken(plan.inputId()), ProviderNativeOutputFiles.RENDER_OUTPUT,
                plan.operation().operationKey(), window.map(value -> seconds(value.start())).orElse("0"),
                window.map(value -> plan.operation() == BmfOperation.AUDIO_DECODE
                        ? coveredAudioDuration(value.outputDuration()) : seconds(value.outputDuration())).orElse("0"),
                rasterToken(plan)));
        var temporal = window.filter(value -> value.reversed() || value.holdDuration().isPresent());
        if (temporal.isPresent()) {
            var sample = temporal.orElseThrow();
            if (sample.holdDuration().isPresent()) {
                arguments.addAll(List.of("hold", frameRateToken(sample), sample.start().toString(),
                        sample.outputDuration().toString()));
            } else if (plan.operation() == BmfOperation.DECODE) {
                arguments.addAll(List.of("reverse", frameRateToken(sample), sample.start().add(sample.duration()).toString(),
                        rateToken(sample), sample.outputDuration().toString()));
                arguments.addAll(BmfReversePictureWorkspace.tokens(reverseWorkspaceBytes));
            } else {
                var trim = sample.audioTrim().orElseThrow();
                arguments.addAll(List.of("reverse", sample.start().add(sample.duration()).toString(),
                        rateToken(sample), sample.outputDuration().toString(), trim.start().toString(), trim.end().toString()));
            }
        } else if (plan.operation() == BmfOperation.DECODE && window.flatMap(BmfCpuTranscodePlan.SourceWindow::pictureRate).isPresent()) {
            var sample = window.orElseThrow();
            var rate = sample.pictureRate().orElseThrow();
            arguments.add(rate.numerator() + "/" + rate.denominator());
            arguments.add(sample.start().ticks() + "/" + sample.start().timeScale());
            if (sample.retimed()) arguments.add(rateToken(sample));
        } else if (plan.operation() == BmfOperation.AUDIO_DECODE
                && window.filter(BmfCpuTranscodePlan.SourceWindow::retimed).isPresent()) {
            var sample = window.orElseThrow();
            arguments.add(rateToken(sample));
            arguments.add(sample.start().ticks() + "/" + sample.start().timeScale());
            var exact = sample.outputDuration();
            arguments.add(exact.ticks() + "/" + exact.timeScale());
            var trim = sample.audioTrim().orElseThrow();
            arguments.add(trim.start().ticks() + "/" + trim.start().timeScale());
            arguments.add(trim.end().ticks() + "/" + trim.end().timeScale());
        } else if (plan.compositeFrameRate().isPresent()) {
            var rate = plan.compositeFrameRate().orElseThrow();
            arguments.add(rate.numerator() + "/" + rate.denominator());
            arguments.add(seconds(plan.compositeDuration().orElseThrow()));
        }
        if (plan.pictureProcessing()!=null) arguments.add("picture-v1="+plan.pictureProcessing().canonical());
        return ProcessInvocationSpec.of(python.toString(), arguments);
    }

    private static String frameRateToken(BmfCpuTranscodePlan.SourceWindow sample) {
        var rate = sample.pictureRate().orElseThrow();
        return rate.numerator() + "/" + rate.denominator();
    }

    private static String rateToken(BmfCpuTranscodePlan.SourceWindow sample) {
        return sample.speedNumerator() + "/" + sample.speedDenominator();
    }

    private ProcessInvocationSpec compositeInvocation(BmfCpuTranscodePlan plan) {
        var arguments = new java.util.ArrayList<String>();
        arguments.add("-s");
        arguments.add("-c");
        boolean multitrack = plan.operation() == BmfOperation.MULTITRACK_COMPOSITE;
        arguments.add(multitrack ? MULTITRACK_GRAPH_PROGRAM : COMPOSITE_GRAPH_PROGRAM);
        arguments.add(Integer.toString(plan.compositeInputs().size()));
        for (var input : plan.compositeInputs()) {
            arguments.add(materializedInputToken(input.inputId()));
        }
        arguments.add(ProviderNativeOutputFiles.RENDER_OUTPUT);
        arguments.add(seconds(plan.compositeDuration().orElseThrow()));
        var rate = plan.compositeFrameRate().orElseThrow();
        arguments.add(rate.numerator() + "/" + rate.denominator());
        arguments.add(rasterToken(plan));
        if (multitrack) {
            for (var input : plan.compositeInputs()) {
                var t = input.transform();
                arguments.add((input.audio() ? "A" : "V") + "," + seconds(input.start()) + ","
                        + seconds(input.end()) + "," + input.gain() + ","
                        + (input.mute() ? "1" : "0") + "," + input.balance() + ","
                        + t.x() + "," + t.y() + "," + t.scaleX() + ","
                        + t.scaleY() + "," + t.degrees() + "," + t.cropToken() + ","
                        + t.opacity() + "," + fxToken(input) + t.spatialToken()
                        + (input.effect().layer().equals(PictureLayer.NORMAL) ? "" : ";layer=" + input.effect().layer().samples()
                                + "!" + input.start() + "!" + input.end() + "!" + input.elapsed() + "!" + input.authoredDuration()
                                + "!" + (long)input.transform().pivotXMicros() + "!" + (long)input.transform().pivotYMicros())
                        + input.positionKeys().map(p -> "," + p.canonicalSamples())
                                .orElse(input.scaleKeys().isPresent() ? "," : "")
                        + input.scaleKeys().map(k -> "," + input.start() + "~" + input.end() + "~" + input.elapsed()
                                + "~" + input.authoredDuration() + "~" + k.canonicalSamples()).orElse("")
                        + audioEnvelopeToken(input));
            }
        }
        for (var cue : plan.subtitles()) {
            arguments.add(cue.firstFrame() + "," + cue.endFrame() + "," + cue.start() + "," + cue.elapsed() + ","
                    + cue.samples() + "," + cue.recipe().width() + "," + cue.recipe().fontSize() + ","
                    + java.util.Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(cue.recipe().text().getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "," + cue.recipe().fontProfile()
                            + cue.encodedStyleSuffix());
        }
        return ProcessInvocationSpec.of(python.toString(), List.copyOf(arguments));
    }

    private static String audioEnvelopeToken(BmfCpuTranscodePlan.TimedInput input) {
        if (input.gainKeys().isEmpty() && !input.fades().active()) return "";
        return "," + input.start() + "~" + input.elapsed() + "~" + input.authoredDuration() + "~"
                + input.gainKeys().map(RenderDependency.GainRamp::canonicalSamples).orElse("")
                + (input.fades().active() ? "~" + input.fades().in() + "~" + input.fades().out() : "")
                + (input.fades().hasCrossfade() ? "~" + input.fades().crossfadeIn() + "~" + input.fades().crossfadeOut() : "");
    }

    private static String rasterToken(BmfCpuTranscodePlan plan) {
        return plan.raster().width() + "x" + plan.raster().height();
    }

    public static String materializedInputToken(ExecutionInputId inputId) {
        return INPUT_PREFIX + Objects.requireNonNull(inputId, "inputId").value();
    }

    private static String coveredAudioDuration(MediaTime time) {
        var rate = BigDecimal.valueOf(48_000);
        // Audio intermediates supply whole samples through the fractional end.
        // The composite stage still limits output to samples inside the extent.
        return BigDecimal.valueOf(time.ticks()).multiply(rate)
                .divide(BigDecimal.valueOf(time.timeScale()), 0, RoundingMode.CEILING)
                .divide(rate, 9, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }

    private static String wipeDirectionSuffix(BmfCpuTranscodePlan.TimedInput input) {
        String incoming = wipeDirectionToken(input.wipeDirection());
        String outgoing = wipeDirectionToken(input.outgoingWipeDirection());
        boolean smoothIn = input.wipeCurve() == WipeCurve.SMOOTHSTEP;
        boolean smoothOut = input.outgoingWipeCurve() == WipeCurve.SMOOTHSTEP;
        String axes = "|" + incoming + "|" + outgoing;
        if (smoothIn || smoothOut) return axes + (smoothIn ? "|S" : "|L") + (smoothOut ? "|S" : "|L");
        return incoming.equals("L") && outgoing.equals("L") ? "" : axes;
    }

    private static String wipeDirectionToken(WipeDirection direction) {
        return switch (direction) {
            case null -> "L";
            case LEFT_TO_RIGHT -> "L";
            case RIGHT_TO_LEFT -> "R";
            case TOP_TO_BOTTOM -> "T";
            case BOTTOM_TO_TOP -> "B";
            case PUSH_LEFT -> "A";
            case PUSH_RIGHT -> "D";
            case PUSH_UP -> "U";
            case PUSH_DOWN -> "V";
        };
    }

    static String seconds(MediaTime time) {
        Objects.requireNonNull(time, "time");
        return BigDecimal.valueOf(time.ticks())
                .divide(BigDecimal.valueOf(time.timeScale()), 9, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }
}
