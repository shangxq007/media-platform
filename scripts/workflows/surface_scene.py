#!/usr/bin/python3
"""CPU surface-render activity for bounded indexed meshes in the N91 camera frame."""
import hashlib
import json
import subprocess
import sys
from pathlib import Path

import numpy as np


def mesh_surfaces(scene, clay):
    surfaces = []
    light = np.array([-0.4, 0.8, 0.7])
    light /= np.linalg.norm(light)
    for item in scene["instances"]:
        mesh = scene["meshes"][item["mesh"]]
        points = np.array([[p[k] for k in "xyz"] for p in mesh["vertices"]], dtype=float)
        angle = np.deg2rad(item["yawDegrees"])
        c, s = np.cos(angle), np.sin(angle)
        rotation = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
        points = points @ rotation.T * item["uniformScale"] + [item["translationM"][k] for k in "xyz"]
        rgb = np.array([214, 214, 209]) if clay else np.array(list(bytes.fromhex(item["baseColor"][1:])))
        for face in mesh["triangles"]:
            tri = points[[face[k] for k in "abc"]]
            normal = np.cross(tri[1] - tri[0], tri[2] - tri[0])
            length = np.linalg.norm(normal)
            if length:
                diffuse = 0.34 + 0.66 * max(0., np.dot(normal / length, light))
                surfaces.append((tri, rgb * diffuse, not clay and item["finish"] == "CHECKER"))
    return surfaces


def clipped(points):
    """Clip camera and world coordinates together at the positive depth near plane."""
    polygon = []
    for previous, current in zip(np.roll(points, 1, axis=0), points):
        if (previous[2] >= .01) != (current[2] >= .01):
            polygon.append(previous + (current - previous) * ((.01 - previous[2]) / (current[2] - previous[2])))
        if current[2] >= .01:
            polygon.append(current)
    for i in range(1, len(polygon) - 1):
        yield np.array([polygon[0], polygon[i], polygon[i+1]])


def paint(image, depth, tri, focal, gate, rgb, checked):
    h, w = depth.shape
    z = tri[:, 2]
    x = (w-1)/2 + w * focal / gate[0] * tri[:, 0] / z
    y = (h-1)/2 - h * focal / gate[1] * tri[:, 1] / z
    left, top = max(0, int(np.ceil(min(x)))), max(0, int(np.ceil(min(y))))
    right, bottom = min(w, int(np.floor(max(x))) + 1), min(h, int(np.floor(max(y))) + 1)
    area = (y[1]-y[2])*(x[0]-x[2]) + (x[2]-x[1])*(y[0]-y[2])
    if abs(area) < 1e-9 or left >= right or top >= bottom:
        return
    for row in range(top, bottom, 64):
        region = np.s_[row:min(row+64,bottom), left:right]
        iy, ix = np.ogrid[row:min(row+64,bottom), left:right]
        a = ((y[1]-y[2])*(ix-x[2])+(x[2]-x[1])*(iy-y[2]))/area
        b = ((y[2]-y[0])*(ix-x[2])+(x[0]-x[2])*(iy-y[2]))/area
        c = 1 - a - b
        inv = a/z[0]+b/z[1]+c/z[2]
        inside = (a>=-1e-10)&(b>=-1e-10)&(c>=-1e-10)&(inv>depth[region])
        if not np.any(inside):
            continue
        depth[region][inside] = inv[inside]
        if checked:
            weights = np.stack([a[inside], b[inside], c[inside]], axis=1)/z
            world = weights @ tri[:, 3:] / inv[inside, None]
            pattern = np.floor(world * 4 + 1e-8).astype(np.int64).sum(axis=1) % 2
            image[region][inside] = rgb * (1 - .32 * pattern[:, None])
        else:
            image[region][inside] = rgb


def frame(surfaces, pose, gate, w, h):
    eye = np.array([pose["positionM"][k] for k in "xyz"])
    q = pose["orientation"]
    axis = -np.array([q[k] for k in "xyz"])
    image = np.full((h, w, 3), [37, 43, 52], dtype=np.uint8)
    depth = np.zeros((h,w), dtype=np.float64)
    for world, rgb, checked in surfaces:
        delta = world - eye
        twice = 2 * np.cross(axis, delta)
        camera = delta + q["w"] * twice + np.cross(axis, twice)
        camera[:, 2] *= -1
        for tri in clipped(np.column_stack([camera, world])):
            paint(image, depth, tri, pose["focalMm"], gate, rgb, checked)
    return image


def render(request, output):
    shot = json.loads(Path(request).read_bytes())
    camera = shot["cameraPreview"]
    if (camera["scene"] != "surface-scene.v1" or camera["evaluator"] != "perspective-camera.v1"
            or camera["convention"] != "rhs-y-up-minus-z-forward.camera-to-frame.column-vector.T*R.metres.v1"
            or (camera["width"], camera["height"], camera["fps"]) != (1920,1080,24)
            or not 1 <= len(camera["samples"]) <= 240 or shot["pass"] not in {"PREVIS","FINAL"}):
        raise ValueError("Unsupported surface production")
    scene = camera["surface"]
    surfaces = mesh_surfaces(scene["definition"], shot["pass"] == "PREVIS")
    if not 0 < len(surfaces) <= 4096:
        raise ValueError("A bounded scene with visible-area triangles is required")
    cmd = ["ffmpeg","-nostdin","-v","error","-f","rawvideo","-pix_fmt","rgb24","-s","1920x1080",
           "-r","24","-i","pipe:0","-an","-vf","scale=out_color_matrix=bt709:out_range=tv",
           "-c:v","libopenh264","-threads","1","-b:v","8000k","-pix_fmt","yuv420p","-colorspace","bt709",
           "-color_primaries","bt709","-color_trc","iec61966-2-1","-color_range","tv","-movflags","+faststart",str(output)]
    with subprocess.Popen(cmd, stdin=subprocess.PIPE) as encoder:
        try:
            for pose in camera["samples"]:
                encoder.stdin.write(memoryview(frame(surfaces, pose, (camera["gateWidthMm"],camera["gateHeightMm"]),1920,1080)))
        finally:
            encoder.stdin.close()
        if encoder.wait():
            raise RuntimeError("Surface encoder failed")
    with Path(output).open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {"implementation":"indexed-triangle.cpu.v1","scenePin":scene["pin"],"manifestDigest":shot["shotVersion"],
            "pass":shot["pass"],"outputDigest":digest,"frames":len(camera["samples"]),"fps":24}


if __name__ == "__main__":
    print("CAMERA_PRODUCTION " + json.dumps(render(*sys.argv[1:])))
