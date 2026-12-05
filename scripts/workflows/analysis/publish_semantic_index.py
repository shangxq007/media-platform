"""Install a verified offline analysis for the authenticated catalog scope of its original bytes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import tempfile
from fractions import Fraction


def install(result, grant, catalog, directory):
    if not grant["enabled"] or grant["project"] != result["project"] or catalog["analysisProject"] != grant["project"]:
        raise ValueError("Analysis scope differs from catalog grant")
    if result["method"] != "multilingual-clip-cosine.v1" or result["models"] != {k: v["revision"] for k,v in grant["models"].items()}:
        raise ValueError("Unknown analysis version")
    sources = {(s["artifactId"],s["contentDigest"],s["streamIndex"]):s for s in grant["sources"]}
    if len(result["observations"]) > grant["maxFrames"] or [r["query"] for r in result["rankings"]] != grant["queries"]:
        raise ValueError("Unapproved analysis coverage or prompt")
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
    rankings = [dict(query=r["query"],frames=[dict(observations[x["observation"]],cosine=x["cosine"]) for x in r["ranked"]]) for r in result["rankings"]]
    scope = {k:catalog[k] for k in ("tenant","project")}
    payload = json.dumps(dict(**scope,method=result["method"],rankings=rankings),allow_nan=False).encode()
    name = hashlib.sha256((scope["tenant"]+"\n"+scope["project"]).encode()).hexdigest()+".json"
    with tempfile.NamedTemporaryFile(dir=directory,delete=False) as tmp:
        tmp.write(payload)
    os.replace(tmp.name,directory/name)


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ["result","grant","catalog","directory"]:
        parser.add_argument("--"+name,type=Path,required=True)
    args=parser.parse_args()
    install(*(json.loads(p.read_bytes()) for p in (args.result,args.grant,args.catalog)),args.directory)
