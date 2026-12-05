"""Local CLIP passage retrieval for a bounded, explicitly granted set of originals.

The private Worker grant fixes project, source bytes, stream, common playback origin,
authorised queries and local model locations. This adapter has no Timeline writer.
"""
import argparse
from fractions import Fraction
import hashlib
import json
import os
from pathlib import Path

import av
import numpy as np


def frames(grant):
    records, images = [], []
    if not 1 <= grant["maxFrames"] <= 100:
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
    if project!=grant["project"] or not grant["enabled"] or not 1<=len(grant["queries"])<=12:
        raise PermissionError("No active local project analysis grant")
    os.environ["HF_HUB_OFFLINE"]="1"
    os.environ["TRANSFORMERS_OFFLINE"]="1"
    from sentence_transformers import SentenceTransformer
    import torch
    torch.set_num_threads(3)
    records,images=frames(grant)
    models=[]
    for role in ["image","text"]:
        profile=grant["models"][role]
        for member,digest in profile["weights"].items():
            with (Path(profile["directory"])/member).open("rb") as stream:
                if hashlib.file_digest(stream,"sha256").hexdigest()!=digest:
                    raise ValueError("Local embedding weights differ from grant")
        models.append(SentenceTransformer(profile["directory"],device="cpu",local_files_only=True,trust_remote_code=False))
    # The grant applies to sampled frames only. Scores convey cosine similarity on this set.
    if json.loads(grant_path.read_bytes())!=grant:
        raise PermissionError("Analysis grant changed")
    picture=models[0].encode(images,batch_size=4,normalize_embeddings=True,show_progress_bar=False)
    text=models[1].encode(grant["queries"],normalize_embeddings=True,show_progress_bar=False)
    if picture.shape[1]!=text.shape[1]:
        raise ValueError("Incompatible local embedding spaces")
    ranks=[]
    for query,scores in zip(grant["queries"],text@picture.T):
        ranks.append({"query":query,"ranked":[{"observation":int(i),"cosine":float(scores[i])}
                     for i in np.argsort(-scores,kind="stable")]})
    result={"project":project,"method":"multilingual-clip-cosine.v1","models":{k:v["revision"] for k,v in grant["models"].items()},
            "sampling":"explicit native frame ordinals; no inference between sampled frame extents",
            "observations":records,"rankings":ranks}
    if json.loads(grant_path.read_bytes())!=grant:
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
