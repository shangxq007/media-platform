"""Register the materialized output of one locally granted model attempt."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
from urllib.parse import quote

from .local_generation import Loopback, mark_outcome, submit, verify_raster


def project_call(api, header, method, route, work, **options):
    argv=["curl","--silent","--show-error","--fail","--max-time","30","--max-filesize","67108864",
          "--request",method,"--header","@-"]
    if "body" in options:
        argv.extend(["--header","Content-Type: application/json","--data-binary",json.dumps(options["body"])])
    if "output" in options:
        argv.extend(["--output",str(options["output"])])
    argv.append(api+route)
    return subprocess.run(argv,cwd=work,input=header,check=True,capture_output=True).stdout


def materialize(generation, tenant, project, api, header, config, directory, cancelled):
    admission=generation["admission"]
    intent=admission["request"]
    def check_grant():
        current=json.loads(config.read_bytes())
        if current.get("tenant")!=tenant or current["project"]!=project or generation["requestDigest"] not in current.get("platformRequestDigests",[]):
            raise PermissionError("No local grant for this admitted request")
        decision=json.loads(project_call(api,header,"POST","/shot-generation/preview",directory,body=intent))
        if not decision["eligible"] or decision["requestDigest"]!=generation["requestDigest"] or decision["effective"]!=generation["effective"]:
            raise PermissionError("Current project grant differs from admission")
        return current
    grant=check_grant()
    effective=generation["effective"]
    if effective.get("referenceDigest"):
        ref=intent["reference"]
        path=directory/"reference.jpg"
        project_call(api,header,"GET","/source-artifacts/"+quote(ref["artifactId"],safe="")+"/content",directory,output=path)
        with path.open("rb") as stream:
            if hashlib.file_digest(stream,"sha256").hexdigest()!=effective["referenceDigest"]:
                raise ValueError("Reference source changed")
        # Copy complete bytes before exposing the content-addressed name to the local provider.
        parent=Path(grant["inputDirectory"])
        with tempfile.NamedTemporaryFile(dir=parent,delete=False) as stream:
            tmp=Path(stream.name)
            with path.open("rb") as src:
                shutil.copyfileobj(src,stream)
        try:
            suffix=grant.get("referenceSuffix",".png")
            if suffix not in {".jpg",".png"}:
                raise ValueError("Invalid input suffix")
            os.replace(tmp,parent/(effective["referenceDigest"]+suffix))
        finally:
            tmp.unlink(missing_ok=True)
    attempt=submit(effective,admission["resultId"],admission["seed"],config,Path(grant["ledger"]))
    endpoint=Loopback(grant["port"])
    job=attempt["providerJob"]
    deadline=time.monotonic()+1800
    while time.monotonic()<deadline:
        if cancelled():
            # A shared provider interrupt can cancel another creator's job. Hold the attempt instead.
            raise InterruptedError("Generation cancelled; existing provider job remains reconcilable")
        result=endpoint.json("/history/"+job).get(job)
        if result:
            break
        time.sleep(2)
    else:
        raise TimeoutError("Model response uncertain. Reconcile the recorded provider job.")
    check_grant()
    success=result["status"]["status_str"]=="success"
    mark_outcome(Path(grant["ledger"]),project,admission["resultId"],job,"PROVIDER_SUCCEEDED" if success else "PROVIDER_FAILED")
    if not success:
        raise ValueError("Provider reported generation failure")
    images=[i for node in result["outputs"].values() for i in node.get("images",[])]
    if len(images)!=effective["frames"]:
        raise ValueError("Generated frame count differs from the approved input")
    for i,entry in enumerate(images):
        filename=entry["filename"]
        if (entry.get("type")!="output" or entry.get("subfolder") or not re.fullmatch(
                r"candidate-"+re.escape(admission["resultId"])+r"_[0-9]+_\.png",filename)):
            raise ValueError("Output does not belong to this result")
        original=Path(grant["outputDirectory"])/filename
        if original.is_symlink() or not 0<original.stat().st_size<=8*1024**2:
            raise ValueError("Unavailable bounded output")
        if verify_raster(original,(effective["width"],effective["height"])) != "png":
            raise ValueError("Generated output must be an original PNG")
        if effective["modality"]=="IMAGE":
            subprocess.run(["ffmpeg","-v","error","-nostdin","-i",str(original),"-frames:v","1",
                            "-q:v","2",str(directory/"generated.jpg")],check=True,timeout=30)
        else:
            shutil.copyfile(original,directory/f"frame-{i:04}.png")
    if effective["modality"]=="IMAGE":
        return directory/"generated.jpg","image/jpeg"
    output=directory/"generated.mp4"
    subprocess.run(["ffmpeg","-v","error","-nostdin","-framerate","8","-i",str(directory/"frame-%04d.png"),
                    "-c:v","libopenh264","-threads","1","-pix_fmt","yuv420p","-an",str(output)],check=True,timeout=90)
    return output,"video/mp4"
