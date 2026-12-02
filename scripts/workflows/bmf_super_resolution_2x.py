"""Native 2× Real-ESRGAN in the picture worker's BMF graph.

Invoke with admitted request JSON, verified original, output MP4 and pinned weights.
The adapter validates the output again when admitting it to project source media.
"""
from fractions import Fraction
from hashlib import sha256
import importlib
import json
from pathlib import Path
import sys
import subprocess
import time

import bmf
import bmf.hmp as hmp
from bmf.lib._bmf.sdk import Rational, ffmpeg
import numpy as np
import torch
import torch.nn.functional as F

WEIGHTS_SHA256 = "49fafd45f8fd7aa8d31ab2a22d14d91b536c34494a5cfe31eb5d89c2fa266abb"
MAX_PIXELS_ACROSS_FRAMES = 1_600_000


def fraction(value):
    ratio = Fraction(value)
    return f"{ratio.numerator}/{ratio.denominator}"


def inspect(path, *options):
    return json.loads(subprocess.check_output(["ffprobe", "-v", "error", *options, "-of", "json", path],
                                              stdin=subprocess.DEVNULL, timeout=15))


class NativeX2:
    """Evaluate the published x2plus network using its unmodified EMA tensors."""

    def __init__(self, weights):
        with open(weights, "rb") as f:
            if sha256(f.read()).hexdigest() != WEIGHTS_SHA256:
                raise ValueError("Unexpected RealESRGAN_x2plus weights")
            f.seek(0)
            self.state = torch.load(f, map_location="cpu", weights_only=True)["params_ema"]
        torch.set_num_threads(4)
        torch.set_num_interop_threads(1)
        torch.use_deterministic_algorithms(True)

    def conv(self, x, name):
        return F.conv2d(x, self.state[name + ".weight"], self.state[name + ".bias"], padding=1)

    def activate(self, x, name):
        return F.leaky_relu(self.conv(x, name), negative_slope=0.2)

    @torch.inference_mode()
    def __call__(self, rgb):
        if rgb.shape[0] % 2 or rgb.shape[1] % 2:
            raise ValueError("This witness expects an even input raster")
        x = torch.tensor(np.ascontiguousarray(rgb), dtype=torch.float32).permute(2, 0, 1).unsqueeze(0) / 255
        head = self.conv(F.pixel_unshuffle(x, 2), "conv_first")
        body = head
        for block in range(23):
            residual = body
            for dense in range(1, 4):
                parts = [residual]
                path = f"body.{block}.rdb{dense}.conv"
                for conv in range(1, 5):
                    parts.append(self.activate(torch.cat(parts, dim=1), path + str(conv)))
                residual = residual + 0.2 * self.conv(torch.cat(parts, dim=1), path + "5")
            body = body + 0.2 * residual
        x = head + self.conv(body, "conv_body")
        for layer in ("conv_up1", "conv_up2"):
            x = self.activate(F.interpolate(x, scale_factor=2, mode="nearest"), layer)
        x = self.conv(self.activate(x, "conv_hr"), "conv_last")
        return x[0].clamp(0, 1).permute(1, 2, 0).mul(255).round().to(torch.uint8).contiguous().numpy()


class Enhancement(bmf.Module):
    def __init__(self, node, options):
        self.model = NativeX2(options["weights"])
        self.start, self.end, self.rate = (Fraction(options[k]) for k in ("start", "end", "rate"))
        self.size = tuple(options["inputSize"])
        self.expected = int((self.end - self.start) * self.rate)
        self.frames = []
        self.seconds = 0

    def process(self, task):
        source, sink = task.get_inputs()[0], task.get_outputs()[0]
        while not source.empty():
            pkt = source.get()
            if pkt.timestamp == bmf.Timestamp.EOF:
                if len(self.frames) != self.expected:
                    raise ValueError("Source does not supply the complete frame-aligned interval")
                print("ENHANCEMENT_FRAMES " + json.dumps(dict(frameSourceTimes=self.frames, inferenceSeconds=self.seconds)), flush=True)
                sink.put(bmf.Packet.generate_eof_packet())
                task.set_timestamp(bmf.Timestamp.DONE)
                break
            frame = pkt.get(bmf.VideoFrame)
            clock = frame.time_base
            t = Fraction(frame.pts * clock.num, clock.den)
            if not self.start <= t < self.end:
                continue
            pts = (t - self.start) * self.rate
            if pts != len(self.frames):
                raise ValueError("Source interval requires exact consecutive presentations on a constant-rate clock")
            pixels = ffmpeg.reformat(frame, "rgb24").frame().plane(0).numpy()
            if (pixels.shape[1], pixels.shape[0]) != self.size:
                raise ValueError("Source cannot change dimensions within the selected interval")
            start = time.perf_counter()
            result = self.model(pixels)
            self.seconds += time.perf_counter() - start
            self.frames.append(fraction(t))
            picture = bmf.VideoFrame(hmp.Frame(hmp.from_numpy(result), hmp.PixelInfo(hmp.kPF_RGB24)))
            picture.pts = int(pts)
            picture.time_base = Rational(self.rate.denominator, self.rate.numerator)
            pkt_out = bmf.Packet(picture)
            pkt_out.timestamp = pkt.timestamp
            sink.put(pkt_out)
        return bmf.ProcessResult.OK


def main():
    request, source, output, weights = (str(Path(x).resolve()) for x in sys.argv[1:])
    shot = json.loads(Path(request).read_text())
    if shot["pass"] != "SUPER_RESOLUTION_2X":
        raise ValueError("Unsupported picture enhancement pass")
    interval = shot["enhancement"]
    start, end = Fraction(interval["start"]), Fraction(interval["end"])
    digest = sha256(Path(source).read_bytes()).hexdigest()
    if digest != shot["previous"]["contentDigest"]:
        raise ValueError("Source does not match the admitted digest")
    inspected = inspect(source, "-select_streams", "v", "-show_streams", "-show_format")
    video, = inspected["streams"]
    size = (video["width"], video["height"])
    rate = Fraction(video["avg_frame_rate"])
    count = (end - start) * rate
    if (not 0 <= start < end or not 0 < end - start <= 4 or not 0 < rate <= 60
            or count.denominator != 1 or (start * rate).denominator != 1
            or video.get("start_pts") != 0 or Fraction(inspected["format"]["start_time"]) != 0
            or any(x < 2 or x % 2 for x in size)
            or video.get("sample_aspect_ratio") not in (None, "N/A", "1:1")
            or any("rotation" in data for data in video.get("side_data_list", ()))
            or rate != Fraction(video["r_frame_rate"])
            or count * size[0] * size[1] > MAX_PIXELS_ACROSS_FRAMES):
        raise ValueError("2× requires a bounded, frame-aligned interval on an even constant-rate raster")
    ff = importlib.import_module("bmf.builder.ff_filter")
    begin = time.perf_counter()
    graph = bmf.graph()
    graph_video = graph.decode({"input_path": source})["video"]
    picture = bmf.py_module(graph_video, "super_resolution_2x", {
        "weights": weights, "start": fraction(start), "end": fraction(end),
        "rate": fraction(rate), "inputSize": list(size),
    }, entry="__main__:Enhancement", input_manager="immediate")
    ff.encode(picture, None, {"output_path": output, "format": "mp4",
        "video_params": {"codec": "libx264", "crf": 12, "pix_fmt": "yuv420p",
                         "vsync": "vfr", "max_fr": float(rate), "bf": 0, "threads": 1}})
    graph.run()
    result = inspect(output, "-show_frames", "-show_streams")
    derivative, = result["streams"]
    clock = Fraction(derivative["time_base"])
    pts = [int(p["best_effort_timestamp"]) * clock for p in result["frames"]]
    if (derivative["codec_type"] != "video"
            or pts != [Fraction(i, 1) / rate for i in range(int(count))]
            or (derivative["width"], derivative["height"]) != (2 * size[0], 2 * size[1])
            or int(derivative["duration_ts"]) * clock != end - start):
        raise ValueError("Produced picture did not preserve the admitted geometry and time mapping")
    print("ENHANCEMENT_RECEIPT " + json.dumps(dict(
        implementation="RealESRGAN_x2plus", weightsDigest=WEIGHTS_SHA256, scale=2,
        precision="fp32", device="cpu", threads=4, tile=0, prePad=0,
        bmfVersion=bmf.get_version(), bmfCommit=bmf.get_commit(), torchVersion=torch.__version__,
        sourceDigest=digest, sourceInterval=interval, derivativeOrigin=fraction(start),
        inputSize=size, outputSize=(2 * size[0], 2 * size[1]), frameRate=fraction(rate),
        pts=[fraction(t) for t in pts], duration=fraction(end - start),
        outputDigest=sha256(Path(output).read_bytes()).hexdigest(), graphSeconds=time.perf_counter() - begin,
    )), flush=True)


if __name__ == "__main__":
    main()
