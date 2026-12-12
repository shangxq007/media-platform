"""Submit bounded, pinned requests to an operator-managed loopback ComfyUI instance.

The Worker owns the grant, transport settings, database and content-addressed input
directory. Each installation uses one ledger for all of its project grants.
"""
import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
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


class PreSendRefusal(PermissionError):
    """Raised only from a bounded validation step before the transport boundary."""

    def __init__(self, reason, message):
        super().__init__(message)
        self.reason = reason


@contextmanager
def validate_before_send():
    # Never wrap provider I/O or ledger recovery in this boundary. Their errors
    # (including ValueError, HTTPError and timeouts) cannot establish non-start.
    try:
        yield
    except PreSendRefusal:
        raise
    except (PermissionError, FileNotFoundError, json.JSONDecodeError) as error:
        raise PreSendRefusal("AUTHORIZATION", "Final authorization unavailable") from error
    except subprocess.CalledProcessError as error:
        if error.cmd[0] != "ffprobe":
            raise
        raise PreSendRefusal("INPUT", "Invalid reference raster") from error
    except (ValueError, KeyError, TypeError) as error:
        raise PreSendRefusal("INPUT", "Final generation input rejected") from error


class ProviderCancelledBeforeContact(InterruptedError):
    """Cancellation won after durable identity reservation but before the provider call."""


def grant_is_current(grant, at=None):
    expiry=grant.get("expiresAt")
    if not isinstance(expiry,str):return False
    try:
        parsed=datetime.fromisoformat(expiry.replace("Z","+00:00"))
    except ValueError:
        return False
    if parsed.tzinfo is None:return False
    return parsed.astimezone(timezone.utc)>(at or datetime.now(timezone.utc))


def graph(intent, profile, seed, reference, prefix):
    nodes = {}
    def node(kind, **inputs):
        key = str(len(nodes)+1)
        nodes[key] = {"class_type":kind, "inputs":inputs}
        return [key, 0]
    still = intent["modality"] == "IMAGE"
    if still:
        model = node("CheckpointLoaderSimple", ckpt_name=profile["modelFiles"]["checkpoint"])
        clip, vae = [model[0], 1], [model[0], 2]
        image = node("LoadImage", image=reference)
        latent = node("VAEEncode", pixels=image, vae=vae)
    else:
        model = node("UNETLoader", unet_name=profile["modelFiles"]["diffusion"], weight_dtype="default")
        model = node("ModelSamplingSD3", model=model, shift=8.0)
        clip = node("CLIPLoader", clip_name=profile["modelFiles"]["encoder"], type="wan", device="default")
        vae = node("VAELoader", vae_name=profile["modelFiles"]["vae"])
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
               "frames","control","inputRights","executionProfileDigest","authorizationExpiresAt"}
    if set(intent) != allowed or intent["project"] != grant["project"] or not grant.get("enabled") or not grant_is_current(grant):
        raise PermissionError("Generation scope unavailable")
    if intent.get("authorizationExpiresAt")!=grant.get("expiresAt"):
        raise PermissionError("Reviewed generation grant identity changed or expired")
    modality = intent["modality"]
    if modality not in {"IMAGE","VIDEO"} or modality not in grant["profiles"]:
        raise PermissionError("Requested modality unavailable")
    if not isinstance(intent["executionProfileDigest"],str) or not re.fullmatch(r"[0-9a-f]{64}",intent["executionProfileDigest"]):
        raise PermissionError("Reviewed execution profile digest is required")
    verify_execution_profile(grant,modality,intent["executionProfileDigest"],grant.get("dispatchDomainDigest"))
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


def verify_execution_profile(grant, modality, expected_digest, expected_domain):
    profile = grant["profiles"][modality]
    weights = profile.get("weightDigests")
    paths = profile.get("weightPaths")
    model_ids = profile.get("modelIds")
    model_files = profile.get("modelFiles")
    roles = {"IMAGE":{"checkpoint"},"VIDEO":{"diffusion","encoder","vae"}}[modality]
    if (not isinstance(weights, dict) or set(weights) != roles or not isinstance(paths, dict) or set(weights) != set(paths)
            or not isinstance(model_ids,dict) or set(model_ids)!=roles
            or not isinstance(model_files,dict) or set(model_files)!=roles):
        raise PermissionError("Authorized model identities, files and immutable weights are not configured")
    for role, expected in weights.items():
        path = Path(paths[role])
        if (path.is_symlink() or not path.is_file() or path.name != model_files[role]
                or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}",model_ids[role])):
            raise PermissionError("An authorized model weight is unavailable")
        with path.open("rb") as stream:
            actual = hashlib.file_digest(stream, "sha256").hexdigest()
        if actual != expected:
            raise PermissionError("An authorized model weight changed")
    source = Path(__file__)
    adapter = source.with_name("picture_adapter.py")
    worker = source.parent.parent / "shot_picture_worker.py"
    workflow_digest = sha(encode({
        "localGenerationSha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "pictureAdapterSha256": hashlib.sha256(adapter.read_bytes()).hexdigest(),
        "pictureWorkerSha256": hashlib.sha256(worker.read_bytes()).hexdigest(),
    }))
    if workflow_digest != profile.get("workflowDigest"):
        raise PermissionError("The authorized execution profile changed")
    identity = [profile["capabilityVersion"], profile["workflowDigest"], dict(sorted(weights.items())),
                dict(sorted(model_ids.items())),dict(sorted(model_files.items())),
                profile["dispatchDomainDigest"], profile["budgetDigest"], sorted(set(profile["controls"])),
                int(profile["maximumAttempts"]), int(profile["maxOutputBytes"]),
                int(profile["estimatedExternalCostCents"])]
    maximum_attempts=int(profile.get("maximumAttempts",0))
    if maximum_attempts<1 or int(profile.get("attemptLimit",-1)) != maximum_attempts:
        raise PermissionError("Worker retry budget differs from the reviewed resource policy")
    if int(profile["maxOutputBytes"])<1 or int(profile["maxOutputBytes"])>1073741824//maximum_attempts:
        raise PermissionError("Aggregate generation output reservation exceeds the one GiB task ceiling")
    actual_digest = sha(encode(identity))
    if (actual_digest != expected_digest or profile.get("dispatchDomainDigest") != expected_domain
            or grant.get("dispatchDomainDigest") != expected_domain):
        raise PermissionError("The reviewed model, execution domain or resource policy changed")
    return profile


@contextmanager
def ledger(path):
    # Refusal receipts are private to this installation.
    try:
        os.close(os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600))
    except FileExistsError:
        pass
    db = sqlite3.connect(path, timeout=20)
    try:
        db.execute("PRAGMA synchronous=FULL")
        db.execute("""CREATE TABLE IF NOT EXISTS attempt (
            project TEXT NOT NULL, result TEXT NOT NULL, mode TEXT NOT NULL, fingerprint TEXT NOT NULL,
            provider_job TEXT NOT NULL, request BLOB NOT NULL, state TEXT NOT NULL, PRIMARY KEY(project,result))""")
        db.execute("""CREATE TABLE IF NOT EXISTS refusal (
            project TEXT NOT NULL, result TEXT NOT NULL, provider_job TEXT NOT NULL, proof TEXT NOT NULL,
            reason TEXT NOT NULL, PRIMARY KEY(project,result,provider_job))""")
        yield db
    finally:
        db.close()


def record_refusal(store, project, result, job, proof, reason):
    """A refusal is evidence, not a host attempt. Do not refund an already charged row."""
    with ledger(store) as db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("INSERT INTO refusal VALUES (?,?,?,?,?)", (project, result, job, proof, reason))
        db.execute("""UPDATE attempt SET state='REFUSED_BEFORE_SEND'
                       WHERE project=? AND result=? AND provider_job=? AND state='UNCERTAIN'""",
                   (project, result, job))
        db.commit()


def recorded_refusal(store, project, result, job):
    if not store.is_file():
        return None
    with ledger(store) as db:
        return db.execute("SELECT proof,reason FROM refusal WHERE project=? AND result=? AND provider_job=?",
                          (project, result, job)).fetchone()


def verify_raster(path, size):
    output = subprocess.check_output(["ffprobe","-v","error","-select_streams","v:0","-show_entries",
                                      "stream=codec_name,width,height","-of","json",str(path)],timeout=20)
    stream, = json.loads(output)["streams"]
    if stream["codec_name"] not in {"png","mjpeg"} or (stream["width"],stream["height"]) != size:
        raise ValueError("Image codec or raster differs from this grant")
    return stream["codec_name"]


def mark_outcome(path, project, result, provider_job, state):
    if state not in {"PROVIDER_SUCCEEDED","PROVIDER_FAILED","PROVIDER_CANCELLED"}:
        raise ValueError("Unrecognized provider outcome")
    with ledger(path) as db:
        changed = db.execute("UPDATE attempt SET state=? WHERE project=? AND result=? AND provider_job=?",
                             (state,project,result,provider_job)).rowcount
        if changed != 1:
            raise ValueError("Provider receipt does not match this result")
        db.commit()


def mark_outcome_if_present(path, project, result, provider_job, state):
    with ledger(path) as db:
        prior=db.execute("SELECT provider_job FROM attempt WHERE project=? AND result=?",(project,result)).fetchone()
        if prior is None:
            return
        if prior[0]!=provider_job:
            raise ValueError("Local provider identity differs from the shared cancellation result")
    mark_outcome(path,project,result,provider_job,state)


def submit(intent, result, seed, config, store, dispatch_permit, provider_job=None,
           expected_request_digest=None, expected_profile_digest=None, expected_domain_digest=None,
           before_provider_contact=None, reserved_grant=None):
    result = str(uuid.UUID(result))
    if not isinstance(seed,int) or not 0<=seed<2**63:
        raise PreSendRefusal("INPUT", "Invalid seed")
    if (not isinstance(dispatch_permit,dict) or dispatch_permit.get("submitAllowed") is not True
            or dispatch_permit.get("cancellationWon") is not False
            or dispatch_permit.get("state")!="CONTACTING"
            or dispatch_permit.get("resultId")!=result
            or dispatch_permit.get("requestDigest")!=expected_request_digest
            or dispatch_permit.get("profileDigest")!=expected_profile_digest
            or dispatch_permit.get("dispatchDomainDigest")!=expected_domain_digest
            or dispatch_permit.get("providerJobId")!=provider_job):
        raise PermissionError("Provider submission requires the matching one-time platform dispatch reservation")
    with validate_before_send():
        grant = json.loads(config.read_bytes())
        if reserved_grant is not None and grant != reserved_grant:
            raise PermissionError("Grant changed while waiting for contact")
        profile = verify(intent,grant)
        if expected_profile_digest is None or expected_domain_digest is None or provider_job is None:
            raise PermissionError("Provider submission requires the exact reviewed execution identity")
        verify_execution_profile(grant,intent["modality"],expected_profile_digest,expected_domain_digest)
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
        job = str(uuid.UUID(provider_job)) if provider_job else str(uuid.uuid4())
        workflow = graph(intent,profile,seed,ref,"candidate-"+result)
        transport = Loopback(grant["port"])
    with ledger(store) as db:
        db.execute("BEGIN IMMEDIATE")
        prior = db.execute("SELECT fingerprint,provider_job,state FROM attempt WHERE project=? AND result=?",
                           (intent["project"],result)).fetchone()
        if prior:
            if prior[0]!=fingerprint:
                raise ValueError("Result identity already pins different input")
            if prior[1]!=job:
                raise ValueError("Local ledger conflicts with the shared result reservation")
            return {"providerJob":prior[1],"state":prior[2],"recovered":True}
        used, = db.execute("SELECT COUNT(*) FROM attempt WHERE project=? AND mode=?",
                           (intent["project"],intent["modality"])).fetchone()
        total, = db.execute("SELECT COUNT(*) FROM attempt WHERE mode=?", (intent["modality"],)).fetchone()
        ceiling = grant.get("hostAttemptLimits",{}).get(intent["modality"],profile["attemptLimit"])
        if type(ceiling) is not int or used>=profile["attemptLimit"] or total>=ceiling:
            raise PreSendRefusal("BUDGET", "Attempt budget exhausted")
        with validate_before_send():
            if json.loads(config.read_bytes()) != grant or not grant_is_current(grant):
                raise PermissionError("Grant changed before dispatch")
        db.execute("INSERT INTO attempt VALUES(?,?,?,?,?,?,?)",
                   (intent["project"],result,intent["modality"],fingerprint,job,encode(workflow),"UNCERTAIN"))
        db.commit()
        # The uncertain row precedes provider contact. Recovery is read-only even after a lost response.
        if before_provider_contact is not None and not before_provider_contact():
            db.execute("UPDATE attempt SET state='PROVIDER_CANCELLED' WHERE project=? AND result=? AND provider_job=?",
                       (intent["project"],result,job))
            db.commit()
            raise ProviderCancelledBeforeContact("Generation was cancelled before provider contact")
        with validate_before_send():
            # The callback may block during the last project preview. Pin local
            # transport, host limits, expiry and immutable inputs again after it.
            if ref:
                with image.open("rb") as stream:
                    if hashlib.file_digest(stream, "sha256").hexdigest() != intent["referenceDigest"]:
                        raise ValueError("Reference changed during authorization")
            if json.loads(config.read_bytes()) != grant or not grant_is_current(grant):
                raise PermissionError("Grant changed at send boundary")
        response = transport.json("/prompt",{"prompt":workflow,"prompt_id":job,"client_id":result})
        acknowledged = str(uuid.UUID(response["prompt_id"]))
        if acknowledged != job:
            raise ValueError("Provider changed the reserved job identity; no second request was sent")
        db.execute("UPDATE attempt SET state='ACCEPTED' WHERE project=? AND result=? AND provider_job=?",
                   (intent["project"],result,job))
        db.commit()
        return {"providerJob":acknowledged,"state":"ACCEPTED","recovered":False}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("intent",type=Path)
    parser.error("Provider submission is available only after an authenticated platform dispatch reservation")
