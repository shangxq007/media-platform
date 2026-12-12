"""Install a verified offline analysis for the authenticated catalog scope of its original bytes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import tempfile
from fractions import Fraction
import math
import stat
from datetime import datetime, timezone


def install(result, grant, catalog, directory):
    expiry=grant.get("expiresAt")
    try:
        current=isinstance(expiry,str) and datetime.fromisoformat(expiry.replace("Z","+00:00")).astimezone(timezone.utc)>datetime.now(timezone.utc)
    except ValueError:
        current=False
    if not current or not grant["enabled"] or grant["project"] != result["project"] or catalog["analysisProject"] != grant["project"]:
        raise ValueError("Analysis scope differs from catalog grant")
    expected_models={k:v["revision"] for k,v in grant["models"].items()}
    expected_profiles={k:{"revision":v["revision"],"weights":dict(sorted(v["weights"].items()))}
                       for k,v in grant["models"].items()}
    if result["method"] != "multilingual-clip-cosine.v1" or result["models"] != expected_models \
            or result.get("modelWeights") != expected_profiles:
        raise ValueError("Unknown analysis version")
    sources = {(s["artifactId"],s["contentDigest"],s["streamIndex"]):s for s in grant["sources"]}
    if not 1 <= grant["maxFrames"] <= 24 or not 1 <= len(grant["queries"]) <= 6 \
            or len(result["observations"]) > grant["maxFrames"] or len(result["observations"]) > 24:
        raise ValueError("Unapproved analysis coverage or prompt")
    if len(set(grant["queries"])) != len(grant["queries"]):
        raise ValueError("Semantic prompts must be unique")
    vectors=result.get("imageEmbeddings")
    if not isinstance(vectors,list) or len(vectors)!=len(result["observations"]) or not vectors:
        raise ValueError("Every sampled frame must have a reusable image embedding")
    dimensions={len(vector) for vector in vectors if isinstance(vector,list)}
    if len(dimensions)!=1 or not dimensions or any(not isinstance(vector,list) or not vector
            or any(not math.isfinite(float(value)) for value in vector) for vector in vectors):
        raise ValueError("Invalid normalized image embedding matrix")
    if any(abs(math.sqrt(sum(float(value)*float(value) for value in vector))-1.0)>0.002 for vector in vectors):
        raise ValueError("Image embeddings must be normalized")
    observations = []
    for f in result["observations"]:
        key = (f["artifactId"],f["contentDigest"],f["streamIndex"])
        asset = sources[key]
        binding = next(b for b in catalog["bindings"] if (b["analysisArtifact"],b["source"]["contentDigest"],b["streamIndex"]) == key)
        if f["ordinal"] not in asset["sampleOrdinals"] or f["commonOrigin"] != asset["commonOrigin"]:
            raise ValueError("Frame outside scoped original")
        start = Fraction(f["pts"])*Fraction(f["timeBase"])-Fraction(f["commonOrigin"])
        end = start+Fraction(f["units"])*Fraction(f["timeBase"])
        if start != Fraction(f["start"]) or end != Fraction(f["end"]) or end <= start:
            raise ValueError("Incorrect native interval")
        observations.append(dict(source=binding["source"],start=f"{start.numerator}/{start.denominator}",end=f"{end.numerator}/{end.denominator}",
                                 nativePts=f["pts"],timeBase=f["timeBase"],commonOrigin=f["commonOrigin"],ordinal=f["ordinal"],rgbSha256=f["rgbSha256"]))
    scope = {k:catalog[k] for k in ("tenant","project")}
    payload = json.dumps(dict(**scope,method=result["method"],indexVersion="multilingual-clip.frames.v2",
        models=result["models"],modelWeights=result["modelWeights"],preprocessing=result["preprocessing"],
        observations=observations,imageEmbeddings=vectors,decisionPolicy="robust-z.v1"),allow_nan=False).encode()
    if len(payload)>8_000_000:
        raise ValueError("Bounded semantic index exceeds the approved storage limit")
    directory=Path(directory)
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError("A private index directory is required")
    scope_digest=hashlib.sha256((scope["tenant"]+"\n"+scope["project"]).encode()).hexdigest()
    index_digest=hashlib.sha256(payload).hexdigest()
    target=directory/f"{scope_digest}.{index_digest}.json"
    with tempfile.NamedTemporaryFile(dir=directory,delete=False) as tmp:
        temp=Path(tmp.name)
        tmp.write(payload)
        tmp.flush()
        os.fsync(tmp.fileno())
    try:
        try:
            os.link(temp,target,follow_symlinks=False)
        except FileExistsError:
            if target.is_symlink() or not target.is_file() or stat.S_IMODE(target.stat().st_mode)!=0o600 \
                    or target.read_bytes()!=payload:
                raise ValueError("Immutable semantic index digest collision")
        directory_fd=os.open(directory,os.O_RDONLY|getattr(os,"O_DIRECTORY",0))
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    finally:
        temp.unlink()
    return target,index_digest


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ["result","grant","catalog","directory"]:
        parser.add_argument("--"+name,type=Path,required=True)
    args=parser.parse_args()
    target,digest=install(*(json.loads(p.read_bytes()) for p in (args.result,args.grant,args.catalog)),args.directory)
    print(json.dumps({"indexDigest":digest,"indexFile":str(target)},separators=(",",":")))
