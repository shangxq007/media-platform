#!/usr/bin/python3
"""Exchange one centred pinhole pose with OpenCV FileStorage, with explicit physical gate and frame."""
from contextlib import contextmanager
import argparse
import json
import math
from pathlib import Path

import cv2
import numpy as np

AXES = np.diag([1., -1., -1.])


@contextmanager
def storage(path, mode):
    store=cv2.FileStorage(str(path),mode)
    try:
        if not store.isOpened():
            raise ValueError("Cannot open camera exchange file")
        yield store
    finally:
        store.release()


def write(path, manifest, evaluation, width, height):
    if manifest["manifestDigest"] != evaluation["manifestDigest"] or manifest["evaluator"] != "perspective-camera.v1":
        raise ValueError("Expected a sample from this immutable perspective manifest")
    if manifest["convention"] != "rhs-y-up-minus-z-forward.camera-to-frame.column-vector.T*R.metres.v1":
        raise ValueError("Unsupported reference frame convention")
    if min(width, height) < 1:
        raise ValueError("A positive raster is required")
    setup, sample = manifest["setup"], evaluation["sample"]
    gate = [setup["gateWidthMm"], setup["gateHeightMm"]]
    if not math.isclose(gate[0] / gate[1], width / height, rel_tol=1e-10):
        raise ValueError("Raster and active gate aspect differ")
    x, y, z, w = [sample["orientation"][k] for k in "xyzw"]
    rotation = np.array([[1-2*(y*y+z*z),2*(x*y-w*z),2*(x*z+w*y)],
                         [2*(x*y+w*z),1-2*(x*x+z*z),2*(y*z-w*x)],
                         [2*(x*z-w*y),2*(y*z+w*x),1-2*(x*x+y*y)]])
    world_to_cv = AXES @ rotation.T
    center = np.array([sample["positionM"][k] for k in "xyz"])
    focal = sample["focalMm"]
    matrix = np.array([[width*focal/gate[0],0,(width-1)/2],[0,height*focal/gate[1],(height-1)/2],[0,0,1.]])
    with storage(path, cv2.FILE_STORAGE_WRITE) as store:
        for key,value in {"image_width":width,"image_height":height,"camera_matrix":matrix,
                          "distortion_coefficients":np.zeros((1,5)),"rvec":cv2.Rodrigues(world_to_cv)[0],
                          "tvec":-world_to_cv @ center,"active_gate_mm":np.array(gate),"frame_id":setup["frameId"],
                          "scale":setup["scale"],"shot_local_seconds":sample["time"],"projection_source":"AUTHORED_IDEAL"}.items():
            store.write(key,value)


def read(path):
    with storage(path, cv2.FILE_STORAGE_READ) as store:
        def field(key):
            n=store.getNode(key)
            if n.empty(): raise ValueError("Required explicit mapping field: "+key)
            return n
        width,height=(field(k).real() for k in ("image_width","image_height"))
        gate=field("active_gate_mm").mat().ravel()
        k=field("camera_matrix").mat()
        if not all(math.isfinite(v) and v.is_integer() and v>0 for v in (width,height)) or gate.shape!=(2,) or not np.isfinite(gate).all() or np.any(gate<=0) or k.shape!=(3,3) or not np.isfinite(k).all():
            raise ValueError("Invalid pinhole matrix, gate or raster")
        f=k[0,0]*gate[0]/width
        expected=np.array([[f*width/gate[0],0,(width-1)/2],[0,f*height/gate[1],(height-1)/2],[0,0,1.]])
        if f<=0 or not math.isclose(width/height,gate[0]/gate[1]) or not np.allclose(k,expected,atol=1e-9,rtol=1e-12):
            raise ValueError("Off-centre principal point, skew or incompatible fit")
        if np.any(field("distortion_coefficients").mat()!=0):
            raise ValueError("Lens distortion is outside this exchange")
        if field("projection_source").string()!="AUTHORED_IDEAL":
            raise ValueError("Calibration provenance cannot be inferred")
        rv=field("rvec").mat().reshape(-1)
        tv=field("tvec").mat().reshape(-1)
        if rv.size!=3 or tv.size!=3 or not np.isfinite(rv).all() or not np.isfinite(tv).all():
            raise ValueError("Expected finite Rodrigues rotation and translation vectors")
        r=cv2.Rodrigues(rv)[0]
        center=-r.T @ tv
        world_rotation=r.T @ AXES
        axis=cv2.Rodrigues(world_rotation)[0].reshape(3)
        angle=np.linalg.norm(axis)
        q=np.r_[axis*math.sin(angle/2)/angle if angle else np.zeros(3),math.cos(angle/2)]
        return {"frameId":field("frame_id").string(),"scale":field("scale").string(),
                "time":field("shot_local_seconds").string(),"focalMm":f,"gateWidthMm":gate[0],"gateHeightMm":gate[1],
                "positionM":dict(zip("xyz",center)),"orientation":dict(zip("xyzw",q))}


if __name__=="__main__":
    cli=argparse.ArgumentParser(description=__doc__)
    modes=cli.add_subparsers(dest="mode",required=True)
    out=modes.add_parser("export")
    for key in ("manifest","evaluation","yaml"): out.add_argument(key,type=Path)
    out.add_argument("--width",type=int,default=1920);out.add_argument("--height",type=int,default=1080)
    modes.add_parser("import").add_argument("yaml",type=Path)
    args=cli.parse_args()
    if args.mode=="export":
        write(args.yaml,json.loads(args.manifest.read_bytes()),json.loads(args.evaluation.read_bytes()),args.width,args.height)
    else:
        print(json.dumps(read(args.yaml),indent=2,allow_nan=False))
