from fractions import Fraction
import importlib
import math
import os
import sys
import bmf
from bmf.lib._bmf.sdk import Rational
ff = importlib.import_module('bmf.builder.ff_filter')

from gbmf_v1.audio import AuthoredAudioTrim, ReverseSourceClockAudio, SourceClockAudio
from gbmf_v1.temporal import HeldPicture, PictureActivation, ReverseCapture, ReverseRead, mapped_cadence, reverse_picture



def main():
    def displayed_picture(picture, turn, w, h):
        # The pinned BMF decoder already applies the accepted container display matrix.
        # Both representation and render paths receive displayed axes here.
        picture = ff.ff_filter(picture, 'scale', w + ':' + h + ':flags=lanczos')
        return ff.ff_filter(picture, 'setsar', '1')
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

    source, output, operation, start, duration, raster = sys.argv[1:7]
    print('BMF_GRAPH_START ' + operation, flush=True)
    audio_params = {'codec': 'aac', 'sample_rate': 48000, 'channels': 2}
    options = {'output_path': output, 'format': 'mp4',
               'video_params': {'codec': 'libx264', 'pix_fmt': 'yuv420p'},
               'audio_params': audio_params}
    if operation == 'decode' and len(sys.argv) > 7 and sys.argv[7] == 'reverse':
        mode, rate, position, speed, exact_duration = sys.argv[7:12]
        selection = {'mode': mode, 'fps': rate, 'position': position, 'speed': speed, 'duration': exact_duration}
        reverse_picture(source, output, duration, selection, sys.argv[12:16], options,
                        normalize_pixels, source_picture, editing_intermediate, logical_grid is not None)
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
        if audio is not None and len(sys.argv) == 9:
            # The 48 kHz composite may decode a padded last AAC packet.
            samples = math.ceil(Fraction(extent) * audio_params['sample_rate'])
            audio = ff.atrim(audio, end_sample=str(samples))
        video = editing_intermediate(video, options)
        video.encode(audio, options).run()
    if not os.path.isfile(output) or os.path.getsize(output) == 0:
        raise RuntimeError('BMF graph produced no media output')
    print('BMF_GRAPH_DONE ' + operation + ' size=' + str(os.path.getsize(output)), flush=True)


if __name__ == '__main__':
    main()
