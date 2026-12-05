"""Submit bounded, pinned requests to an operator-managed loopback ComfyUI instance.

The Worker owns the grant, transport settings, database and content-addressed input
directory. Each installation uses one ledger for all of its project grants.
"""
import argparse
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sqlite3
import urllib.error
import urllib.request
import uuid


def encode(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()


def sha(value):
    return hashlib.sha256(value).hexdigest()


class Loopback:
    def __init__(self, port):
        if not isinstance(port, int) or not 1 <= port <= 65535:
            raise ValueError("Invalid local port")
        self.root = f"http://127.0.0.1:{port}"
        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args):
                raise ValueError("Unexpected provider redirect")
        self.http = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def json(self, route, body=None):
        req = urllib.request.Request(self.root + route, data=encode(body) if body is not None else None,
                                     headers={"Content-Type":"application/json"})
        with self.http.open(req, timeout=15) as response:
            return json.loads(response.read(8 * 1024 * 1024 + 1))


def graph(intent, profile, seed, reference, prefix):
    nodes = {}
    def node(kind, **inputs):
        key = str(len(nodes)+1)
        nodes[key] = {"class_type":kind, "inputs":inputs}
        return [key, 0]
    still = intent["modality"] == "IMAGE"
    if still:
        model = node("CheckpointLoaderSimple", ckpt_name=profile["checkpoint"])
        clip, vae = [model[0], 1], [model[0], 2]
        image = node("LoadImage", image=reference)
        latent = node("VAEEncode", pixels=image, vae=vae)
    else:
        model = node("UNETLoader", unet_name=profile["diffusion"], weight_dtype="default")
        model = node("ModelSamplingSD3", model=model, shift=8.0)
        clip = node("CLIPLoader", clip_name=profile["encoder"], type="wan", device="default")
        vae = node("VAELoader", vae_name=profile["vae"])
        latent = node("EmptyHunyuanLatentVideo", width=intent["width"], height=intent["height"],
                      length=intent["frames"], batch_size=1)
    positive = node("CLIPTextEncode", clip=clip, text=intent["prompt"])
    negative = node("CLIPTextEncode", clip=clip, text=intent["negative"])
    sampled = node("KSampler",model=model,seed=seed,steps=16 if still else 12,cfg=6.,sampler_name="euler",
                   scheduler="normal" if still else "simple",positive=positive,negative=negative,
                   latent_image=latent,denoise=.72 if still else 1.)
    node("SaveImage",images=node("VAEDecode",samples=sampled,vae=vae),filename_prefix=prefix)
    return nodes


def verify(intent, grant):
    allowed = {"project","modality","cameraManifestDigest","prompt","negative","referenceDigest","width","height",
               "frames","control","inputRights"}
    if set(intent) != allowed or intent["project"] != grant["project"] or not grant.get("enabled"):
        raise PermissionError("Generation scope unavailable")
    modality = intent["modality"]
    if modality not in {"IMAGE","VIDEO"} or modality not in grant["profiles"]:
        raise PermissionError("Requested modality unavailable")
    if sha(encode(intent)) not in grant["intentDigests"]:
        raise PermissionError("Effective input has no grant")
    if intent["control"] != "APPROXIMATE_FRAMING" or not re.fullmatch("[0-9a-f]{64}",intent["cameraManifestDigest"]):
        raise ValueError("This adapter accepts approximate framing only")
    if not all(isinstance(intent[k],str) and len(intent[k])<=1800 for k in ["prompt","negative"]) or not intent["prompt"].strip():
        raise ValueError("Bounded prompt required")
    if not (isinstance(intent["width"],int) and 128<=intent["width"]<=640 and intent["width"]%16==0 and
            isinstance(intent["height"],int) and 128<=intent["height"]<=480 and intent["height"]%16==0):
        raise ValueError("Unsupported raster")
    if modality=="IMAGE":
        if intent["frames"]!=1 or not re.fullmatch("[0-9a-f]{64}",intent["referenceDigest"] or ""):
            raise ValueError("Image conditioning requires a pinned frame")
    elif intent["referenceDigest"] is not None or intent["frames"] not in (9,17,25,33,49):
        raise ValueError("Text-to-video cannot consume a reference image; select a supported frame count")
    return grant["profiles"][modality]


@contextmanager
def ledger(path):
    db = sqlite3.connect(path, timeout=20)
    try:
        db.execute("PRAGMA synchronous=FULL")
        db.execute("""CREATE TABLE IF NOT EXISTS attempt (
            project TEXT NOT NULL, result TEXT NOT NULL, mode TEXT NOT NULL, fingerprint TEXT NOT NULL,
            provider_job TEXT NOT NULL, request BLOB NOT NULL, state TEXT NOT NULL, PRIMARY KEY(project,result))""")
        yield db
    finally:
        db.close()


def verify_raster(path, size):
    output = subprocess.check_output(["ffprobe","-v","error","-select_streams","v:0","-show_entries",
                                      "stream=codec_name,width,height","-of","json",str(path)],timeout=20)
    stream, = json.loads(output)["streams"]
    if stream["codec_name"] not in {"png","mjpeg"} or (stream["width"],stream["height"]) != size:
        raise ValueError("Image codec or raster differs from this grant")
    return stream["codec_name"]


def mark_outcome(path, project, result, provider_job, state):
    if state not in {"PROVIDER_SUCCEEDED","PROVIDER_FAILED"}:
        raise ValueError("Unrecognized provider outcome")
    with ledger(path) as db:
        changed = db.execute("UPDATE attempt SET state=? WHERE project=? AND result=? AND provider_job=?",
                             (state,project,result,provider_job)).rowcount
        if changed != 1:
            raise ValueError("Provider receipt does not match this result")
        db.commit()


def submit(intent, result, seed, config, store):
    result = str(uuid.UUID(result))
    if not isinstance(seed,int) or not 0<=seed<2**63:
        raise ValueError("Invalid seed")
    grant = json.loads(config.read_bytes())
    profile = verify(intent,grant)
    ref = None
    if intent["referenceDigest"]:
        ref = intent["referenceDigest"]+grant.get("referenceSuffix", ".png")
        if grant.get("referenceSuffix", ".png") not in {".png", ".jpg"}:
            raise ValueError("Unsupported reference format")
        image = Path(grant["inputDirectory"])/ref
        with image.open("rb") as f:
            if hashlib.file_digest(f,"sha256").hexdigest()!=intent["referenceDigest"]:
                raise ValueError("Reference digest mismatch")
        verify_raster(image,(intent["width"],intent["height"]))
    fingerprint = sha(encode([intent,profile,seed]))
    job = str(uuid.uuid4())
    workflow = graph(intent,profile,seed,ref,"candidate-"+result)
    with ledger(store) as db:
        db.execute("BEGIN IMMEDIATE")
        prior = db.execute("SELECT fingerprint,provider_job,state FROM attempt WHERE project=? AND result=?",
                           (intent["project"],result)).fetchone()
        if prior:
            if prior[0]!=fingerprint:
                raise ValueError("Result identity already pins different input")
            return {"providerJob":prior[1],"state":prior[2],"recovered":True}
        used, = db.execute("SELECT COUNT(*) FROM attempt WHERE project=? AND mode=?",
                           (intent["project"],intent["modality"])).fetchone()
        total, = db.execute("SELECT COUNT(*) FROM attempt WHERE mode=?", (intent["modality"],)).fetchone()
        ceiling = grant.get("hostAttemptLimits",{}).get(intent["modality"],profile["attemptLimit"])
        if used>=profile["attemptLimit"] or total>=ceiling:
            raise PermissionError("Attempt budget exhausted")
        if json.loads(config.read_bytes()) != grant:
            raise PermissionError("Grant changed before dispatch")
        db.execute("INSERT INTO attempt VALUES(?,?,?,?,?,?,?)",
                   (intent["project"],result,intent["modality"],fingerprint,job,encode(workflow),"UNCERTAIN"))
        db.commit()
        # The uncertain row precedes provider contact. Recovery is read-only even after a lost response.
        response = Loopback(grant["port"]).json("/prompt",{"prompt":workflow,"prompt_id":job,"client_id":result})
        acknowledged = str(uuid.UUID(response["prompt_id"]))
        db.execute("UPDATE attempt SET provider_job=?,state='ACCEPTED' WHERE project=? AND result=?",
                   (acknowledged,intent["project"],result))
        db.commit()
        return {"providerJob":acknowledged,"state":"ACCEPTED","recovered":False}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("intent",type=Path)
    parser.add_argument("--result",required=True)
    parser.add_argument("--seed",type=int,required=True)
    parser.add_argument("--grant",type=Path,required=True)
    parser.add_argument("--ledger",type=Path,required=True)
    args=parser.parse_args()
    print(json.dumps(submit(json.loads(args.intent.read_bytes()),args.result,args.seed,args.grant,args.ledger)))
