"""Materialize one authorized generation with shared admission and publication fencing."""
import hashlib
from http.client import HTTPException
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import time
from urllib.parse import quote

from .local_generation import (Loopback,ProviderCancelledBeforeContact,grant_is_current,mark_outcome,
                               mark_outcome_if_present,submit,verify_execution_profile,verify_raster,
                               PreSendRefusal,record_refusal,recorded_refusal,validate_before_send)


def project_call(api, header, method, route, work, **options):
    argv=["curl","--silent","--show-error","--fail","--max-time","30","--max-filesize","67108864",
          "--request",method,"--header","@-"]
    if "body" in options:
        argv.extend(["--header","Content-Type: application/json","--data-binary",json.dumps(options["body"])])
    if "output" in options:
        argv.extend(["--output",str(options["output"])])
    argv.append(api+route)
    return subprocess.run(argv,cwd=work,input=header,check=True,capture_output=True).stdout


def _worker_headers(header, grant):
    key_path=Path(grant.get("workerKeyFile", ""))
    if key_path.is_symlink() or not key_path.is_file():
        raise PermissionError("Local generation Worker credential is unavailable")
    key=key_path.read_bytes()
    if not re.fullmatch(rb"[0-9a-f]{64}",key):
        raise PermissionError("Local generation Worker credential is invalid")
    return header+b"X-Generation-Worker-Key: "+key+b"\n"


def _queued(queue, job):
    for item in queue.get("queue_running", [])+queue.get("queue_pending", []):
        if isinstance(item,list) and len(item)>1 and item[1]==job:
            return item in queue.get("queue_running", [])
    return False


def _terminal(history):
    """A history stub, progress event or queue disappearance is not a stop receipt."""
    status = history.get("status") if isinstance(history, dict) else None
    if not isinstance(status, dict):
        return None
    state = status.get("status_str")
    if state == "error" or (state == "success" and status.get("completed", True) is True):
        return history
    return None


def _provider_receipt(endpoint, job):
    history=endpoint.json("/history/"+job).get(job)
    if history:
        return _terminal(history), True
    queue=endpoint.json("/queue")
    if any(isinstance(item,list) and len(item)>1 and item[1]==job
           for item in queue.get("queue_running",[])+queue.get("queue_pending",[])):
        return None, True
    return None, False


def materialize(generation, tenant, project, api, header, config, directory, cancelled, heartbeat=None):
    admission=generation["admission"]
    intent=admission["request"]
    result_id=str(admission["resultId"])
    request_digest=generation["requestDigest"]
    profile_digest=generation["profileDigest"]
    domain_digest=generation["dispatchDomainDigest"]

    def beat(state):
        if heartbeat is not None:
            heartbeat({"resultId":result_id,"providerJobId":admission.get("providerJobId"),"state":state})

    beat("STARTED")
    grant=json.loads(config.read_bytes())
    worker_header=_worker_headers(header,grant)
    result_route="/shot-generation/results/"+quote(result_id,safe="")

    def worker_call(route,body=None,extra_header=b""):
        options={"body":body} if body is not None else {}
        return json.loads(project_call(api,worker_header+extra_header,"POST",result_route+"/worker/"+route,directory,**options))

    def public_status():
        return json.loads(project_call(api,header,"GET",result_route,directory))

    def published_delivery():
        claim={"requestDigest":request_digest,"profileDigest":profile_digest,
               "dispatchDomainDigest":domain_digest,"modality":intent["modality"]}
        registered=worker_call("published-delivery",claim)
        if (not isinstance(registered.get("artifactId"),str) or not registered["artifactId"]
                or not isinstance(registered.get("mediaStreamId"),str) or not registered["mediaStreamId"]
                or registered.get("contentDigest")!=public_status().get("deliveryDigest")
                or not re.fullmatch(r"[0-9a-f]{64}",registered["contentDigest"])
                or not isinstance(registered.get("deliveryBytes"),int) or registered["deliveryBytes"]<1):
            raise ValueError("Registered generation delivery does not match its durable identity")
        return {"alreadyPublished":True,"artifactId":registered["artifactId"],
                "contentDigest":registered["contentDigest"],"mediaStreamId":registered["mediaStreamId"],
                "deliveryBytes":registered["deliveryBytes"]}

    initial=public_status()
    if initial.get("state")=="PUBLISHED":
        return None,None,published_delivery()

    claim={"requestDigest":request_digest,"profileDigest":profile_digest,
           "dispatchDomainDigest":domain_digest,"modality":intent["modality"]}
    decision=worker_call("dispatch",claim)
    if decision.get("state")=="PUBLISHED":
        return None,None,published_delivery()
    job=str(decision["providerJobId"])

    def settle_refusal(proof, reason):
        # Keep possession material out of command arguments, public status and heartbeats.
        body={"requestDigest":request_digest,"profileDigest":profile_digest,
              "dispatchDomainDigest":domain_digest,"providerJobId":job,"reason":reason}
        response=worker_call("non-start",body,b"X-Contact-Proof: "+proof.encode("ascii")+b"\n")
        if response["state"]=="CANCELLED":
            raise InterruptedError("Generation cancelled before provider contact")
        if response["state"]!="FAILED":
            raise RuntimeError("Provider refusal has no matching disposition")
        beat("REFUSED_BEFORE_SEND")
        raise PermissionError("Generation refused before provider contact: "+reason)

    store=Path(grant["ledger"])
    if decision.get("providerContactMayHaveStarted") or decision["state"] in {"FAILED","CANCELLED"}:
        receipt=recorded_refusal(store,project,result_id,job)
        if receipt:
            settle_refusal(*receipt)
    if decision["state"]=="FAILED":
        raise PermissionError("Generation already failed")
    cancel_at_start=bool(decision.get("cancellationWon"))
    if decision.get("state") == "CANCELLED":
        raise InterruptedError("Generation cancellation already settled")
    if cancel_at_start:
        if not decision.get("providerContactMayHaveStarted"):
            worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                                    "providerJobId":job,"state":"CANCELLED"})
            mark_outcome_if_present(Path(grant["ledger"]),project,result_id,job,"PROVIDER_CANCELLED")
            raise InterruptedError("Generation was cancelled before provider contact")

    if (grant.get("tenant") != tenant or grant.get("project") != project
            or grant.get("dispatchDomainDigest") != domain_digest):
        raise PermissionError("Worker reconciliation scope changed")
    profile=grant["profiles"][intent["modality"]] if cancel_at_start else verify_execution_profile(
        grant,intent["modality"],profile_digest,domain_digest)
    if not cancel_at_start and request_digest not in grant.get("platformRequestDigests",[]):
        raise PermissionError("No Worker grant for this reviewed request")

    def verify_generation_pin(candidate_profile):
        for field in ("workflowDigest","modelIds","modelFiles","weightDigests","budgetDigest",
                      "maximumAttempts","maxOutputBytes","estimatedExternalCostCents"):
            if generation.get(field)!=candidate_profile.get(field):
                raise PermissionError("Durable admission differs from the authorized model or resource profile")

    if not cancel_at_start:
        verify_generation_pin(profile)

    def check_grant():
        beat("VERIFYING_AUTHORIZATION")
        current=json.loads(config.read_bytes())
        if not grant_is_current(current):
            raise PermissionError("Local generation authorization expired")
        current_profile=verify_execution_profile(current,intent["modality"],profile_digest,domain_digest)
        verify_generation_pin(current_profile)
        if (current.get("tenant")!=tenant or current["project"]!=project or not current.get("enabled")
                or request_digest not in current.get("platformRequestDigests",[])
                or current_profile["dispatchDomainDigest"]!=domain_digest):
            raise PermissionError("Local generation authorization changed")
        try:
            decision=json.loads(project_call(api,header,"POST","/shot-generation/preview",directory,body=intent))
        except subprocess.CalledProcessError as error:
            if error.returncode != 22:  # Transport failure is not an authorization decision.
                raise
            raise PermissionError("Project preview rejected") from error
        if (not decision["eligible"] or decision["requestDigest"]!=request_digest
                or decision.get("profileDigest")!=profile_digest
                or decision["effective"]!=generation["effective"]):
            raise PermissionError("Reviewed project inputs, model profile or resource policy changed")
        beat("AUTHORIZATION_VERIFIED")
        return current

    effective=generation["effective"]
    if not cancel_at_start:
        grant=check_grant()
    if not cancel_at_start and effective.get("referenceDigest"):
        ref=intent["reference"]
        path=directory/"reference.jpg"
        project_call(api,header,"GET","/source-artifacts/"+quote(ref["artifactId"],safe="")+"/content",directory,output=path)
        with path.open("rb") as stream:
            if hashlib.file_digest(stream,"sha256").hexdigest()!=effective["referenceDigest"]:
                raise ValueError("Reference source changed")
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

    endpoint=Loopback(grant["port"])
    result=None

    def reconcile():
        beat("RECONCILING_PROVIDER")
        history,known=_provider_receipt(endpoint,job)
        if not known and cancel_at_start:
            # A previous Worker may have lost the delete response. Keep the lease
            # and poll for terminal evidence without re-entering submission.
            return None
        if not known:
            worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                                   "providerJobId":job,"state":"OUTCOME_UNKNOWN"})
            # Keep the recovery activity alive for a late terminal receipt. An
            # empty queue never gives this Worker permission to submit again.
            beat("PROVIDER_CONTACT_UNRESOLVED")
            return None
        worker_call("accepted",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                                "providerJobId":job})
        return history

    def cancel_before_contact():
        worker_call("cancel",{})
        # Only the single contact winner can prove that its POST never began.
        # A concurrent Worker might already have reserved the domain.
        if worker_call("dispatch",claim).get("providerContactMayHaveStarted"):
            raise InterruptedError("Cancellation recorded; the contact owner must reconcile")
        worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                                "providerJobId":job,"state":"CANCELLED"})
        mark_outcome_if_present(Path(grant["ledger"]),project,result_id,job,"PROVIDER_CANCELLED")
        raise InterruptedError("Generation was cancelled or its grant expired before provider contact")

    cancellation_pending=cancel_at_start
    if cancel_at_start:
        result=reconcile()
    elif decision.get("submitAllowed") or decision.get("state")=="DISPATCHING":
        if cancelled():
            cancel_before_contact()
        proof=secrets.token_hex(32)
        commitment=hashlib.sha256(proof.encode("ascii")).hexdigest().encode("ascii")
        owner_header=b"X-Contact-Owner-Digest: "+commitment+b"\n"
        contact=worker_call("contact",claim,owner_header)
        wait_deadline=time.monotonic()+1800
        while contact.get("state")=="RESOURCE_BUSY" and time.monotonic()<wait_deadline:
            beat("WAITING_FOR_EXECUTION_DOMAIN")
            status=public_status()
            if status.get("cancellationRequested") or cancelled():
                cancel_before_contact()
            time.sleep(5)
            contact=worker_call("contact",claim,owner_header)
        if contact.get("state")=="RESOURCE_BUSY":
            raise TimeoutError("Execution domain remained busy; no provider call was made")
        if not contact.get("submitAllowed"):
            if contact.get("cancellationWon"):
                if not contact.get("providerContactMayHaveStarted"):
                    cancel_before_contact()
                result=reconcile()
                cancellation_pending=True
            else:
                result=reconcile()
        else:
            def contact_allowed():
                status=public_status()
                if status.get("cancellationRequested") or cancelled():return False
                with validate_before_send():
                    check_grant()
                return not cancelled() and not public_status().get("cancellationRequested")
            try:
                beat("PROVIDER_SUBMISSION_RESERVED")
                attempt=submit(effective,result_id,admission["seed"],config,Path(grant["ledger"]),
                               dispatch_permit=contact,provider_job=job,expected_request_digest=request_digest,
                               expected_profile_digest=profile_digest,expected_domain_digest=domain_digest,
                               before_provider_contact=contact_allowed,reserved_grant=grant)
            except (PreSendRefusal,ProviderCancelledBeforeContact) as refusal:
                reason=refusal.reason if isinstance(refusal,PreSendRefusal) else "CANCELLED"
                record_refusal(store,project,result_id,job,proof,reason)
                settle_refusal(proof,reason)
            if attempt.get("state")=="ACCEPTED":
                beat("PROVIDER_ACCEPTED")
                worker_call("accepted",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                                        "providerJobId":job})
            else:
                result=reconcile()
    else:
        result=reconcile()

    removal_attempted=False
    deadline=time.monotonic()+1800
    while result is None and time.monotonic()<deadline:
        beat("WAITING_FOR_PROVIDER_RESULT")
        status=public_status()
        if status.get("state")=="FAILED":
            raise PermissionError("Another Worker settled generation failure")
        if status.get("state")=="CANCELLED":
            raise InterruptedError("Another Worker settled cancellation")
        if cancellation_pending or status.get("cancellationRequested") or cancelled():
            if not cancellation_pending or not removal_attempted:
                if not cancellation_pending:
                    worker_call("cancel",{})
                cancellation_pending=True
                removal_attempted=True
                receipt=None
                try:
                    queue=endpoint.json("/queue")
                    pending=any(isinstance(item,list) and len(item)>1 and item[1]==job
                                for item in queue.get("queue_pending",[]))
                    if pending and not _queued(queue,job):
                        receipt=endpoint.json("/queue",{"delete":[job]})
                except (OSError, ValueError, HTTPException):
                    beat("QUEUE_REMOVAL_UNCONFIRMED")
                # Optional atomic non-start receipt. Stock queue endpoints
                # return an empty acknowledgement even when nothing changed.
                if receipt == {"removed":[job],"started":False} and receipt["started"] is False:
                    worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                                           "providerJobId":job,"state":"CANCELLED"})
                    mark_outcome_if_present(Path(grant["ledger"]),project,result_id,job,"PROVIDER_CANCELLED")
                    raise InterruptedError("Provider confirmed removal before start")
            beat("AWAITING_PHYSICAL_TERMINATION")
        history=endpoint.json("/history/"+job).get(job)
        result=_terminal(history)
        if result is None:
            time.sleep(2)
    if result is None:
        worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                               "providerJobId":job,"state":"OUTCOME_UNKNOWN"})
        raise TimeoutError("Model response is uncertain. The durable provider identity was retained.")

    success=result["status"]["status_str"]=="success"
    if cancellation_pending or public_status().get("cancellationRequested"):
        state="PROVIDER_SUCCEEDED" if success else "PROVIDER_FAILED"
        mark_outcome_if_present(Path(grant["ledger"]),project,result_id,job,state)
        worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                               "providerJobId":job,"state":"SUCCEEDED" if success else "FAILED"})
        raise InterruptedError("Generation completed after cancellation; publication is suppressed")
    if not success:
        worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                               "providerJobId":job,"state":"FAILED"})
        mark_outcome_if_present(Path(grant["ledger"]),project,result_id,job,"PROVIDER_FAILED")
        raise ValueError("Provider reported generation failure")
    worker_call("outcome",{"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                           "providerJobId":job,"state":"SUCCEEDED"})
    beat("PROVIDER_SUCCEEDED")
    mark_outcome_if_present(Path(grant["ledger"]),project,result_id,job,"PROVIDER_SUCCEEDED")
    grant=check_grant()
    images=[i for node in result["outputs"].values() for i in node.get("images",[])]
    if len(images)!=effective["frames"]:
        raise ValueError("Generated frame count differs from the approved input")
    generated_bytes=0
    for i,entry in enumerate(images):
        filename=entry["filename"]
        if (entry.get("type")!="output" or entry.get("subfolder") or not re.fullmatch(
                r"candidate-"+re.escape(result_id)+r"_[0-9]+_\.png",filename)):
            raise ValueError("Output does not belong to this result")
        original=Path(grant["outputDirectory"])/filename
        if original.is_symlink() or not 0<original.stat().st_size<=profile["maxOutputBytes"]:
            raise ValueError("Unavailable or over-limit output")
        generated_bytes+=original.stat().st_size
        if generated_bytes>profile["maxOutputBytes"]:
            raise ValueError("Generated frame bytes exceed the reviewed aggregate output budget")
        if verify_raster(original,(effective["width"],effective["height"])) != "png":
            raise ValueError("Generated output must be an original PNG")
        if effective["modality"]=="IMAGE":
            subprocess.run(["ffmpeg","-v","error","-nostdin","-i",str(original),"-frames:v","1",
                            "-q:v","2",str(directory/"generated.jpg")],check=True,timeout=30)
        else:
            shutil.copyfile(original,directory/f"frame-{i:04}.png")
    if effective["modality"]=="IMAGE":
        output=directory/"generated.jpg"
        mime="image/jpeg"
    else:
        output=directory/"generated.mp4"
        subprocess.run(["ffmpeg","-v","error","-nostdin","-framerate","8","-i",str(directory/"frame-%04d.png"),
                        "-c:v","libopenh264","-threads","1","-pix_fmt","yuv420p","-an",str(output)],check=True,timeout=90)
        mime="video/mp4"
    if not output.is_file() or not 0<output.stat().st_size<=profile["maxOutputBytes"]:
        raise ValueError("Materialized output exceeds the reviewed resource policy")
    delivery_bytes=output.stat().st_size
    if generated_bytes+delivery_bytes>profile["maxOutputBytes"]:
        raise ValueError("Generated frames and registered delivery exceed the reviewed aggregate output budget")
    delivery_digest=hashlib.sha256(output.read_bytes()).hexdigest()
    publish={"profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
             "deliveryDigest":delivery_digest,"deliveryBytes":delivery_bytes}
    reservation=worker_call("publish-reservation",publish)
    if not reservation.get("allowed"):
        raise InterruptedError("Cancellation or grant revocation won before publication")
    return output,mime,{"resultId":result_id,"providerJobId":job,"requestDigest":request_digest,
                        "profileDigest":profile_digest,"dispatchDomainDigest":domain_digest,
                        "deliveryDigest":delivery_digest,"deliveryBytes":delivery_bytes,
                        "workerHeader":worker_header}
