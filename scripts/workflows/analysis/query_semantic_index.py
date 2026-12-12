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


def _cache_entry(path,key,value=None,only_if_absent=False):
    path=Path(path)
    if path.is_symlink():
        raise PermissionError("Private semantic query cache is unavailable")
    path.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
    fd=os.open(path,os.O_RDWR|os.O_CREAT|getattr(os,"O_NOFOLLOW",0),0o600)
    try:
        metadata=os.fstat(fd)
        if not stat.S_ISREG(metadata.st_mode) or stat.S_IMODE(metadata.st_mode)!=0o600:
            raise PermissionError("Private semantic query cache is unavailable")
        fcntl.flock(fd,fcntl.LOCK_EX)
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


def confidence_policy(scores):
    scores=np.asarray(scores,dtype=np.float32)
    if scores.ndim!=1 or not len(scores) or not np.isfinite(scores).all():
        raise ValueError("A finite frame score vector is required")
    scores=np.clip(scores,-1.0,1.0)
    center=float(np.median(scores))
    mad=float(np.median(np.abs(scores-center)))
    scale=1.4826*mad
    z_scores=np.where(scores>center,8.0,0.0) if scale<1e-7 else np.clip((scores-center)/scale,-8.0,8.0)
    best=float(np.max(z_scores))
    if best>=2.0:availability="MATCHES"
    elif best>=1.0:availability="LOW_CONFIDENCE"
    else:availability="NO_MATCH"
    order=np.argsort(-scores,kind="stable")[:min(10,len(scores))] if availability!="NO_MATCH" else []
    return availability,z_scores,order,scores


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
    old=_cache_entry(cache_path,digest)
    if old is not None:
        if old.get("indexDigest")!=index_digest or old.get("modelRevision")!=profile["revision"]:
            return {"availability":"ANALYSIS_FAILED","method":"multilingual-clip-cosine.v1","matches":[]}
        if old.get("state")=="COMPLETE":
            if not authorization_current() or not grant_current():return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
            result=dict(old["result"]);result["cached"]=True;return result
        return {"availability":"ANALYSIS_UNCERTAIN" if old.get("state")=="RUNNING" else "ANALYSIS_FAILED",
                "method":"multilingual-clip-cosine.v1","indexDigest":index_digest,"matches":[]}
    if request.get("cachedOnly") is True:
        return {"availability":"ANALYSIS_UNCERTAIN","method":"multilingual-clip-cosine.v1",
                "indexDigest":index_digest,"matches":[]}
    if not authorization_current() or not grant_current():
        return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
    claim=_cache_entry(cache_path,digest,{"state":"RUNNING","indexDigest":index_digest,
                          "modelRevision":profile["revision"]},only_if_absent=True)
    if claim is not None:
        if claim.get("indexDigest")!=index_digest or claim.get("modelRevision")!=profile["revision"]:
            return {"availability":"ANALYSIS_FAILED","method":"multilingual-clip-cosine.v1","matches":[]}
        if claim.get("state")=="COMPLETE":
            if not authorization_current() or not grant_current():return {"availability":"UNAUTHORIZED_QUERY","method":None,"matches":[]}
            result=dict(claim["result"]);result["cached"]=True;return result
        return {"availability":"ANALYSIS_UNCERTAIN" if claim.get("state")=="RUNNING" else "ANALYSIS_FAILED",
                "method":"multilingual-clip-cosine.v1","indexDigest":index_digest,"matches":[]}

    try:
        if not index_bytes:
            result={"availability":"UNANALYSED","method":"multilingual-clip-cosine.v1",
                    "indexVersion":None,"decisionPolicy":None,"queryDigest":digest,"indexDigest":index_digest,
                    "textModelRevision":profile["revision"],"matches":[],"cached":False}
            _cache_entry(cache_path,digest,{"state":"COMPLETE","indexDigest":index_digest,
                          "modelRevision":profile["revision"],"result":result})
            return result
        index=json.loads(index_bytes)
        vectors=index.get("imageEmbeddings")
        observations=index.get("observations")
        if isinstance(vectors,list) and isinstance(observations,list) and not vectors and not observations:
            result={"availability":"EMPTY","method":"multilingual-clip-cosine.v1",
                    "indexVersion":index.get("indexVersion"),"decisionPolicy":index.get("decisionPolicy"),
                    "queryDigest":digest,"indexDigest":index_digest,"textModelRevision":profile["revision"],"cached":False,"matches":[]}
            _cache_entry(cache_path,digest,{"state":"COMPLETE","indexDigest":index_digest,
                          "modelRevision":profile["revision"],"result":result})
            return result
        if not isinstance(vectors,list) or not isinstance(observations,list) or not vectors or len(vectors)!=len(observations):
            result={"availability":"UNANALYSED","method":"multilingual-clip-cosine.v1","indexVersion":None,
                    "decisionPolicy":None,"queryDigest":digest,"indexDigest":index_digest,
                    "textModelRevision":profile["revision"],"matches":[],"cached":False}
            _cache_entry(cache_path,digest,{"state":"COMPLETE","indexDigest":index_digest,
                          "modelRevision":profile["revision"],"result":result})
            return result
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
        availability,z_scores,order,scores=confidence_policy(matrix@np.asarray(encoded,dtype=np.float32))
        matches=[]
        for index_ in order:
            frame=dict(observations[int(index_)])
            frame["cosine"]=float(scores[index_]);frame["confidenceZ"]=float(z_scores[index_])
            matches.append(frame)
        if _read_private_json(grant_path)!=grant or not authorization_current() or not grant_current():
            raise PermissionError("Semantic query grant changed before release")
        result={"availability":availability,"method":"multilingual-clip-cosine.v1",
                "indexVersion":index["indexVersion"],"decisionPolicy":"robust-z.v1",
                "queryDigest":digest,"indexDigest":index_digest,"textModelRevision":profile["revision"],
                "matches":matches,"cached":False}
        _cache_entry(cache_path,digest,{"state":"COMPLETE","indexDigest":index_digest,
                      "modelRevision":profile["revision"],"result":result})
        return result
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
