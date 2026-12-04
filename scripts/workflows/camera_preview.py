#!/usr/bin/python3
"""Render the platform's sampled perspective camera in the original depth-landmark study."""
import hashlib
import json
import math
import subprocess
import sys
from pathlib import Path

import cv2
import numpy as np

SCENE = Path(__file__).resolve().parents[2] / "contracts/media/camera/depth-landmarks.v1.json"


def bgr(color):
    return tuple(bytes.fromhex(color.removeprefix("#"))[::-1])


def project(position, pose, width, height, gate_width, gate_height):
    """Conjugate quaternion rotates the displacement from frame space into camera space."""
    center = np.array([pose["positionM"][axis] for axis in "xyz"])
    quat = pose["orientation"]
    vector = -np.array([quat[axis] for axis in "xyz"])
    delta = np.asarray(position) - center
    cross = 2 * np.cross(vector, delta)
    x, y, z = delta + quat["w"] * cross + np.cross(vector, cross)
    if z >= -0.001:
        return None
    fx = width * pose["focalMm"] / gate_width
    fy = height * pose["focalMm"] / gate_height
    return ((width - 1) / 2 + fx * x / -z, (height - 1) / 2 - fy * y / -z, -z, fx)


def render(request, output):
    shot = json.loads(Path(request).read_bytes())
    plan = shot["cameraPreview"]
    scene = json.loads(SCENE.read_bytes())
    width, height, fps = plan["width"], plan["height"], plan["fps"]
    if (plan["scene"] != scene["id"] or plan["evaluator"] != "perspective-camera.v1"
            or plan["convention"] != "rhs-y-up-minus-z-forward.camera-to-frame.column-vector.T*R.metres.v1"
            or (width, height, fps) != (1920, 1080, 24) or not 1 <= len(plan["samples"]) <= 240):
        raise ValueError("Unsupported camera preview contract or raster")
    cmd = ["ffmpeg", "-nostdin", "-v", "error", "-f", "rawvideo", "-pix_fmt", "bgr24",
           "-s", f"{width}x{height}", "-r", str(fps), "-i", "pipe:0", "-an", "-c:v", "libopenh264",
           "-threads", "1", "-b:v", "8000k", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-y", str(output)]
    with subprocess.Popen(cmd, stdin=subprocess.PIPE) as encoder:
        try:
            for pose in plan["samples"]:
                image = np.empty((height, width, 3), dtype=np.uint8)
                image[:] = bgr(scene["background"])
                visible = []
                for mark in scene["landmarks"]:
                    point = project(mark["positionM"], pose, width, height, plan["gateWidthMm"], plan["gateHeightMm"])
                    if point is not None:
                        x, y, depth, fx = point
                        radius = max(1, round(fx * mark["radiusM"] / depth))
                        if -radius < x < width + radius and -radius < y < height + radius:
                            visible.append((depth, x, y, radius, mark))
                for _, x, y, radius, mark in sorted(visible, key=lambda row: -row[0]):
                    # A planar circular marker faces the lens. It is an illustrative depth cue.
                    cv2.circle(image, (round(x), round(y)), min(radius, 4 * width), bgr(mark["color"]), -1, cv2.LINE_AA)
                encoder.stdin.write(memoryview(image))
        finally:
            encoder.stdin.close()
        if encoder.wait():
            raise RuntimeError("Could not encode the camera preview")
    digest = hashlib.file_digest(Path(output).open("rb"), "sha256").hexdigest()
    return {"implementation":"opencv-landmark-preview.v1", "sceneSha256":hashlib.sha256(SCENE.read_bytes()).hexdigest(),
            "manifestDigest":shot["shotVersion"], "frames":len(plan["samples"]), "fps":fps, "outputDigest":digest}


if __name__ == "__main__":
    print("CAMERA_PRODUCTION " + json.dumps(render(*sys.argv[1:]), sort_keys=True))
