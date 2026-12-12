"""Local CLIP passage retrieval for a bounded, explicitly granted set of originals.

The private Worker grant fixes project, source bytes, stream, common playback origin,
authorised queries and local model locations. This adapter has no Timeline writer.
"""
import argparse
from datetime import datetime, timezone
from fractions import Fraction
import hashlib
import json
import os
from pathlib import Path
import stat

import av
import numpy as np
from local_clip_encoder import encode_images


def grant_is_current(grant):
    expiry=grant.get("expiresAt")
    if not isinstance(expiry,str):
        return False
    try:
        parsed=datetime.fromisoformat(expiry.replace("Z","+00:00"))
    except ValueError:
        return False
    return parsed.tzinfo is not None and parsed.astimezone(timezone.utc)>datetime.now(timezone.utc)


def weight_sha256(path):
    path=Path(path)
    try:
        fd=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    except OSError as failure:
        raise PermissionError("Authorized local embedding weights are unavailable") from failure
    try:
        metadata=os.fstat(fd)
        if not stat.S_ISREG(metadata.st_mode):
            raise PermissionError("Authorized local embedding weights are unavailable")
        with os.fdopen(fd,"rb") as stream:
            fd=-1
            return hashlib.file_digest(stream,"sha256").hexdigest()
    finally:
        if fd>=0:os.close(fd)


def frames(grant):
    records, images = [], []
    if not 1 <= grant["maxFrames"] <= 24:
        raise ValueError("Source grant must specify a bounded sample count")
    for asset in grant["sources"]:
        path = Path(asset["original"])
        with path.open("rb") as f:
            if hashlib.file_digest(f,"sha256").hexdigest()!=asset["contentDigest"]:
                raise ValueError("Original changed; refresh authorization and observation")
        wanted = asset["sampleOrdinals"]
        if wanted != sorted(set(wanted)) or not wanted or wanted[0]<0 or wanted[-1]>4095 or len(images)+len(wanted)>grant["maxFrames"]:
            raise ValueError("Invalid source sampling budget")
        selected = set(wanted)
        with av.open(path) as media:
            stream=next(s for s in media.streams.video if s.index==asset["streamIndex"])
            origin=Fraction(asset["commonOrigin"])
            for ordinal,frame in enumerate(media.decode(stream)):
                if ordinal>wanted[-1]:
                    break
                if ordinal not in selected:
                    continue
                if frame.pts is None or frame.duration is None or frame.duration<=0:
                    raise ValueError("Unverified native frame interval")
                start=frame.pts*frame.time_base-origin
                end=start+frame.duration*frame.time_base
                image=frame.to_image().convert("RGB")
                images.append(image)
                records.append({"artifactId":asset["artifactId"],"contentDigest":asset["contentDigest"],"streamIndex":stream.index,
                                "timeBase":str(frame.time_base),"commonOrigin":str(origin),"pts":str(frame.pts),
                                "units":str(frame.duration),"start":str(start),"end":str(end),"ordinal":ordinal,
                                "rgbSha256":hashlib.sha256(image.tobytes()).hexdigest()})
                selected.remove(ordinal)
        if selected:
            raise ValueError("Requested source frames unavailable")
    if not images:
        raise ValueError("No authorized picture evidence")
    return records,images


def search(grant_path,project,output):
    grant=json.loads(grant_path.read_bytes())
    if project!=grant["project"] or not grant["enabled"] or not grant_is_current(grant) \
            or not isinstance(grant["queries"],list) \
            or not 1<=len(grant["queries"])<=6 or len(set(grant["queries"]))!=len(grant["queries"]):
        raise PermissionError("No active local project analysis grant")
    os.environ["HF_HUB_OFFLINE"]="1"
    os.environ["TRANSFORMERS_OFFLINE"]="1"
    import torch
    torch.set_num_threads(3)
    records,images=frames(grant)
    profiles={}
    for role in ["image","text"]:
        profile=grant["models"][role]
        profiles[role]={"revision":profile["revision"],"weights":dict(sorted(profile["weights"].items()))}
        for member,digest in profile["weights"].items():
            if weight_sha256(Path(profile["directory"])/member)!=digest:
                raise ValueError("Local embedding weights differ from grant")
    # The grant applies to sampled frames only. Scores convey cosine similarity on this set.
    if json.loads(grant_path.read_bytes())!=grant:
        raise PermissionError("Analysis grant changed")
    picture=encode_images(grant["models"]["image"],images,batch_size=4)
    result={"project":project,"method":"multilingual-clip-cosine.v1",
            "models":{k:v["revision"] for k,v in grant["models"].items()},"modelWeights":profiles,
            "sampling":"explicit native frame ordinals; no inference between sampled frame extents",
            "observations":records,
            "imageEmbeddings":picture.astype(np.float32).tolist(),
            "preprocessing":"pyav native decode; RGB; Transformers CLIPImageProcessor; CLIPModel projected image features; L2 normalization"}
    if json.loads(grant_path.read_bytes())!=grant or not grant_is_current(grant):
        raise PermissionError("Grant revoked before result release")
    with output.open("x") as f:
        json.dump(result,f,indent=2)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--grant",type=Path,required=True)
    parser.add_argument("--project",required=True)
    parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args()
    search(args.grant,args.project,args.output)
