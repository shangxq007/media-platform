"""Encode one explicitly authorized, previously unseen prompt against pinned frame vectors."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
from datetime import datetime, timezone

import numpy as np
from local_clip_encoder import encode_text


def _read_private_json(path, limit=8_000_000):
    path=Path(path)
    try:
        fd=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    except OSError as failure:
        raise PermissionError("Authorized local index is unavailable") from failure
    try:
        metadata=os.fstat(fd)
        if not stat.S_ISREG(metadata.st_mode) or stat.S_IMODE(metadata.st_mode)!=0o600 or metadata.st_size>limit:
            raise PermissionError("Authorized local index is unavailable")
        with os.fdopen(fd,"rb") as stream:
            fd=-1
            raw=stream.read(limit+1)
        if len(raw)>limit:raise PermissionError("Authorized local index is unavailable")
        return json.loads(raw)
    finally:
        if fd>=0:os.close(fd)


def _read_private_bytes(path, limit=8_000_000):
    path=Path(path)
    try:
        fd=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    except OSError as failure:
        raise PermissionError("Authorized frame index is unavailable") from failure
    try:
        metadata=os.fstat(fd)
        if not stat.S_ISREG(metadata.st_mode) or stat.S_IMODE(metadata.st_mode)!=0o600 or metadata.st_size>limit:
            raise PermissionError("Authorized frame index is unavailable")
        with os.fdopen(fd,"rb") as stream:
            fd=-1
            raw=stream.read(limit+1)
        if len(raw)>limit:
            raise PermissionError("Authorized frame index is unavailable")
        return raw
    finally:
        if fd>=0:os.close(fd)


def _cache_entry(path,key,value=None,only_if_absent=False,*,identity=None):
    path=Path(path)
    if path.is_symlink():
        raise PermissionError("Private semantic query cache is unavailable")
    reading=value is None
    if not reading:
        path.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
    flags=os.O_RDONLY if reading else os.O_RDWR|os.O_CREAT
    try:
        fd=os.open(path,flags | os.O_NOFOLLOW | os.O_NONBLOCK,0o600)
    except FileNotFoundError:
        if reading and identity is None:
            return None
        raise
    try:
        metadata=os.fstat(fd)
        if not stat.S_ISREG(metadata.st_mode) or stat.S_IMODE(metadata.st_mode)!=0o600:
            raise PermissionError("Private semantic query cache is unavailable")
        if metadata.st_nlink!=1 or metadata.st_uid!=os.geteuid() or (identity is not None and
                identity!=f"{metadata.st_dev}:{metadata.st_ino}"):
            raise PermissionError("Cache identity changed")
        fcntl.flock(fd,fcntl.LOCK_SH | fcntl.LOCK_NB if reading else fcntl.LOCK_EX)
        os.lseek(fd,0,os.SEEK_SET)
        raw=os.read(fd,4_000_001)
        if len(raw)>4_000_000:
            raise ValueError("Private semantic query cache exceeds its bound")
        cache=json.loads(raw) if raw else {}
        old=cache.get(key)
        if value is not None:
            if only_if_absent and old is not None:
                return old
            cache[key]=value
            encoded=json.dumps(cache,separators=(",",":"),allow_nan=False).encode()
            if len(encoded)>4_000_000:
                raise ValueError("Private semantic query cache exceeds its bound")
            os.lseek(fd,0,os.SEEK_SET);os.ftruncate(fd,0)
            view=memoryview(encoded)
            while view:
                view=view[os.write(fd,view):]
            os.fsync(fd)
        return old
    finally:
        fcntl.flock(fd,fcntl.LOCK_UN)
        os.close(fd)


DECISION_POLICY = "distinct-mmr.v2"


def confidence_policy(scores):
    """Relative evidence only. No labelled calibration population is available."""
    scores = np.asarray(scores, dtype=np.float32)
    if scores.ndim != 1 or not len(scores) or not np.isfinite(scores).all():
        raise ValueError("A finite frame score vector is required")
    scores = np.clip(scores, -1.0, 1.0)
    center = np.median(scores)
    scale = 1.4826 * np.median(np.abs(scores - center))
    # Unit-vector cosine arithmetic has limited precision. A collapsed MAD
    # supplies no standardized evidence, even for a single large outlier.
    resolution = np.sqrt(np.finfo(np.float32).eps)
    z = np.zeros_like(scores) if scale <= resolution else np.clip((scores - center) / scale, -8, 8)
    if np.ptp(scores) <= resolution:
        return "NO_MATCH", z, [], scores
    order = np.argsort(-scores, kind="stable")[:10]
    return "RELATIVE_PEAKS" if max(z) >= 2 else "LOW_CONFIDENCE", z, order, scores


def ranked_evidence(observations, matrix, scores):
    """One vote per distinct picture, then maximal marginal relevance.

    Keep the cosine leader. Further selections balance text relevance and
    visual novelty equally in the same unit-vector space. Do not expand a
    single observed frame into an inferred event interval.
    """
    unique = {}
    for i, frame in enumerate(observations):
        unique.setdefault(frame["rgbSha256"], i)
    indices = list(unique.values())
    availability, z, order, cosine = confidence_policy(np.asarray(scores)[indices])
    if not len(order):
        return availability, []
    remaining = list(range(len(indices)))
    similarity = matrix[indices] @ matrix[indices].T
    chosen = []
    matches = []
    while remaining and len(chosen) < 10:
        def relevance(i):
            redundancy = max(similarity[i, chosen]) if chosen else 0
            return float(cosine[i]) - float(redundancy)
        best = max(remaining, key=relevance)
        remaining.remove(best)
        chosen.append(best)
        matches.append(dict(observations[indices[best]], cosine=float(cosine[best]), confidenceZ=float(z[best])))
    return ("RELATIVE_PEAKS" if any(m["confidenceZ"] >= 2 for m in matches) else "LOW_CONFIDENCE"), matches


def decision_key(digest, index_digest, revision, policy):
    return hashlib.sha256("\n".join((digest, index_digest, revision, policy)).encode()).hexdigest()


def query(grant_path,request,live_grant_path=None,expected_grant_sha256=None):
    grant=_read_private_json(grant_path)
    def authorization_current():
        expiry=grant.get("expiresAt")
        if not isinstance(expiry,str):return False
        try:parsed=datetime.fromisoformat(expiry.replace("Z","+00:00"))
        except ValueError:return False
        return parsed.tzinfo is not None and parsed.astimezone(timezone.utc)>datetime.now(timezone.utc)
    def grant_current():
        if live_grant_path is None and expected_grant_sha256 is None:return True
        if live_grant_path is None or not isinstance(expected_grant_sha256,str) \
                or not re.fullmatch(r"[0-9a-f]{64}",expected_grant_sha256):return False
        try:return hashlib.sha256(_read_private_bytes(live_grant_path)).hexdigest()==expected_grant_sha256
        except (OSError,ValueError,PermissionError):return False
    if not authorization_current() or not grant_current():
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
    if not grant.get("enabled") or request.get("tenant")!=grant.get("tenant") or request.get("project")!=grant.get("project"):
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
    text=request.get("query")
    if not isinstance(text,str) or not text.strip() or len(text)>300:
        raise ValueError("Enter a prompt of 1 to 300 characters")
    text=text.strip()
    queries=grant.get("queries")
    if not isinstance(queries,list) or not 1<=len(queries)<=6 or any(not isinstance(value,str) for value in queries) \
            or len(set(queries))!=len(queries) or text not in queries:
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
    digest=hashlib.sha256(text.encode("utf-8")).hexdigest()
    previous_values=grant.get("previousQueries",[])
    if not isinstance(previous_values,list) or any(not isinstance(value,str) for value in previous_values):
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
    previous={hashlib.sha256(value.strip().encode("utf-8")).hexdigest() for value in previous_values}
    if digest in previous:
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"indexDigest":None,"matches":[]}

    profile=grant["models"]["text"]
    cache_path=grant.get("queryCacheFile")
    if not cache_path:
        raise PermissionError("Private semantic query cache is not configured")
    index_path=Path(grant["indexFile"])
    index_bytes=_read_private_bytes(index_path)
    index_digest=hashlib.sha256(index_bytes).hexdigest()
    scope_digest=hashlib.sha256((grant["tenant"]+"\n"+grant["project"]).encode()).hexdigest()
    if index_path.name!=f"{scope_digest}.{index_digest}.json":
        raise PermissionError("Authorized index is not pinned to its immutable content digest")
    # The prompt reservation survives policy changes. A policy-specific
    # decision must never turn an old or uncertain attempt into a new call.
    key = decision_key(digest, index_digest, profile["revision"], DECISION_POLICY)

    def recover(entry):
        failure = {"availability":"ANALYSIS_FAILED","method":"multilingual-clip-cosine.v1","matches":[]}
        uncertain = dict(failure, availability="ANALYSIS_UNCERTAIN", indexDigest=index_digest)
        if entry.get("indexDigest") != index_digest or entry.get("modelRevision") != profile["revision"]:
            return failure
        if entry.get("state") != "COMPLETE":
            return uncertain if entry.get("state") == "RUNNING" else failure
        if not authorization_current() or not grant_current():
            return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
        result = dict(entry["result"])
        if (result.get("queryDigest") != digest or result.get("indexDigest") != index_digest
                or result.get("textModelRevision") != profile["revision"]):
            return failure
        if result.get("decisionPolicy") == "robust-z.v1" and "decisionKey" not in entry:
            # Only historical mark verification may use the original scores.
            if request.get("cachedOnly") is not True:
                return uncertain
        elif entry.get("decisionKey") != key or result.get("decisionPolicy") != DECISION_POLICY:
            return uncertain
        return dict(result, cached=True)

    old = _cache_entry(cache_path, digest, identity=grant.get("cacheIdentity"))
    if old is not None:
        return recover(old)
    if request.get("cachedOnly") is True:
        return {"availability":"ANALYSIS_UNCERTAIN","method":"multilingual-clip-cosine.v1",
                "indexDigest":index_digest,"matches":[]}
    if not authorization_current() or not grant_current():
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
    claim=_cache_entry(cache_path,digest,{"state":"RUNNING","indexDigest":index_digest,
                          "modelRevision":profile["revision"]},only_if_absent=True)
    if claim is not None:
        return recover(claim)

    def complete(result, scores=None):
        result["decisionPolicy"] = DECISION_POLICY
        entry = {"state":"COMPLETE", "indexDigest":index_digest, "modelRevision":profile["revision"],
                 "decisionKey":key, "result":result}
        if scores is not None:
            entry["frameScores"] = scores.tolist()
        _cache_entry(cache_path, digest, entry)
        return result

    try:
        if not index_bytes:
            result={"availability":"UNANALYSED","method":"multilingual-clip-cosine.v1",
                    "indexVersion":None,"decisionPolicy":None,"queryDigest":digest,"indexDigest":index_digest,
                    "textModelRevision":profile["revision"],"matches":[],"cached":False}
            return complete(result)
        index=json.loads(index_bytes)
        vectors=index.get("imageEmbeddings")
        observations=index.get("observations")
        if isinstance(vectors,list) and isinstance(observations,list) and not vectors and not observations:
            result={"availability":"EMPTY","method":"multilingual-clip-cosine.v1",
                    "indexVersion":index.get("indexVersion"),"decisionPolicy":index.get("decisionPolicy"),
                    "queryDigest":digest,"indexDigest":index_digest,"textModelRevision":profile["revision"],"cached":False,"matches":[]}
            return complete(result)
        if not isinstance(vectors,list) or not isinstance(observations,list) or not vectors or len(vectors)!=len(observations):
            result={"availability":"UNANALYSED","method":"multilingual-clip-cosine.v1","indexVersion":None,
                    "decisionPolicy":None,"queryDigest":digest,"indexDigest":index_digest,
                    "textModelRevision":profile["revision"],"matches":[],"cached":False}
            return complete(result)
        if index.get("tenant")!=grant["tenant"] or index.get("project")!=grant["project"]:
            raise PermissionError("Frame index project scope differs from its grant")
        if index.get("indexVersion")!="multilingual-clip.frames.v2" or index.get("decisionPolicy")!="robust-z.v1":
            raise ValueError("Unsupported index or confidence policy")
        if index.get("models")!={key:value["revision"] for key,value in grant["models"].items()}:
            raise PermissionError("Frame and text model revisions differ")
        if not 1 <= grant["maxFrames"] <= 24 or len(observations)>grant["maxFrames"] or len(observations)>24:
            raise PermissionError("Frame index exceeds the approved analysis budget")
        if not 1 <= len(grant["queries"]) <= 6:
            raise PermissionError("Authorized prompt grant exceeds the approved analysis budget")
        expected_profiles={key:{"revision":value["revision"],"weights":dict(sorted(value["weights"].items()))}
                           for key,value in grant["models"].items()}
        if index.get("modelWeights")!=expected_profiles:
            raise PermissionError("Frame index weights differ from authorized model profiles")
        matrix=np.asarray(vectors,dtype=np.float32)
        if matrix.ndim!=2 or matrix.shape[0]!=len(observations) or not np.isfinite(matrix).all():
            raise ValueError("Invalid pinned frame vectors")
        norms=np.linalg.norm(matrix,axis=1)
        if not np.all(np.abs(norms-1.0)<=0.002):
            raise ValueError("Pinned frame vectors are not normalized")

        os.environ["HF_HUB_OFFLINE"]="1"
        os.environ["TRANSFORMERS_OFFLINE"]="1"
        encoded=encode_text(profile,text)
        if encoded.shape!=(matrix.shape[1],) or not np.isfinite(encoded).all():
            raise ValueError("Text and image embedding spaces are incompatible")
        scores = matrix @ np.asarray(encoded, dtype=np.float32)
        availability, matches = ranked_evidence(observations, matrix, scores)
        if _read_private_json(grant_path)!=grant or not authorization_current() or not grant_current():
            raise PermissionError("Semantic query grant changed before release")
        result={"availability":availability,"method":"multilingual-clip-cosine.v1",
                "indexVersion":index["indexVersion"],"decisionPolicy":DECISION_POLICY,
                "queryDigest":digest,"indexDigest":index_digest,"textModelRevision":profile["revision"],
                "matches":matches,"cached":False}
        return complete(result, scores)
    except Exception:
        _cache_entry(cache_path,digest,{"state":"FAILED","indexDigest":index_digest,"modelRevision":profile["revision"]})
        raise


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--grant",type=Path,required=True)
    parser.add_argument("--live-grant",type=Path)
    parser.add_argument("--grant-sha256")
    parser.add_argument("--request-file",type=Path)
    args=parser.parse_args()
    try:
        request=(_read_private_json(args.request_file,4096) if args.request_file else json.loads(sys.stdin.buffer.read(4096)))
        print(json.dumps(query(args.grant,request,args.live_grant,args.grant_sha256),separators=(",",":"),allow_nan=False))
    except Exception as failure:
        print(json.dumps({"availability":"ANALYSIS_FAILED","error":type(failure).__name__}))
        raise
