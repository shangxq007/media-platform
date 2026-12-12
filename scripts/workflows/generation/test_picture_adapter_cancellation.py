"""Deterministic provider fault injection for scoped cancellation and late completion."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import uuid
from unittest.mock import patch

from generation import local_generation, picture_adapter


def encode(value):
    return json.dumps(value,sort_keys=True,separators=(",",":"),allow_nan=False).encode()


class ControlledProvider:
    job=None
    scenario=None
    history_reads=0
    calls=[]
    deletes=[]

    def __init__(self,port):
        self.port=port

    def json(self,route,body=None):
        self.calls.append((route,body))
        if route=="/prompt":
            return {"prompt_id":body["prompt_id"]}
        if route=="/queue":
            if body and "delete" in body:
                self.deletes.extend(body["delete"])
                if self.scenario=="pending":
                    return {"removed":[self.job],"started":False}
                if self.scenario=="lost":
                    raise ConnectionResetError("acknowledgement lost")
                if self.scenario=="unrelated":
                    return {"removed":["other"],"started":False}
                return {}
            return {"queue_running":[[0,self.job]] if self.scenario=="running" else [],
                    "queue_pending":[] if self.scenario=="running" else [[0,self.job],[1,"other"]]}
        if route=="/history/"+self.job:
            self.history_reads+=1
            if self.scenario=="absent":
                if self.history_reads>2:
                    raise TimeoutError("still uncertain")
                return {}
            if self.history_reads==1 and self.scenario!="completed":
                return {self.job:{"status":{"status_str":"running"}}}
            if self.scenario!="pending":
                return {self.job:{"status":{"status_str":"success"},"outputs":{}}}
            return {}
        raise AssertionError("Unexpected provider request "+route)


class CancellationOutcomeTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)
        self.project="fixture-project"
        self.tenant="fixture-tenant"
        self.result=str(uuid.uuid4())
        self.job=str(uuid.uuid4())
        self.domain="a"*64
        self.budget="b"*64
        model_paths={}
        for role in ("diffusion","encoder","vae"):
            model=self.root/(role+".safetensors")
            model.write_bytes(("bounded fake "+role+" weight").encode())
            model_paths[role]=model
        weights={role:hashlib.sha256(path.read_bytes()).hexdigest() for role,path in model_paths.items()}
        self.profile={"capabilityVersion":"creative.generation/v1","workflowDigest":"0"*64,
            "weightDigests":weights,"modelIds":{"diffusion":"fixture/wan:t2v","encoder":"fixture/umt5:text",
                "vae":"fixture/wan:vae"},
            "modelFiles":{role:path.name for role,path in model_paths.items()},
            "weightPaths":{role:str(path) for role,path in model_paths.items()},
            "dispatchDomainDigest":self.domain,"budgetDigest":self.budget,"controls":["APPROXIMATE_FRAMING"],
            "maximumAttempts":1,"attemptLimit":1,"maxOutputBytes":4096,"estimatedExternalCostCents":0}
        scripts={"localGenerationSha256":hashlib.sha256(Path(local_generation.__file__).read_bytes()).hexdigest(),
            "pictureAdapterSha256":hashlib.sha256(Path(picture_adapter.__file__).read_bytes()).hexdigest(),
            "pictureWorkerSha256":hashlib.sha256((Path(picture_adapter.__file__).parent.parent/"shot_picture_worker.py").read_bytes()).hexdigest()}
        self.profile["workflowDigest"]=local_generation.sha(encode(scripts))
        identity=[self.profile["capabilityVersion"],self.profile["workflowDigest"],
            dict(sorted(self.profile["weightDigests"].items())),dict(sorted(self.profile["modelIds"].items())),
            dict(sorted(self.profile["modelFiles"].items())),self.domain,self.budget,["APPROXIMATE_FRAMING"],1,4096,0]
        self.profile_digest=local_generation.sha(encode(identity))
        self.intent={"project":self.project,"modality":"VIDEO","cameraManifestDigest":"c"*64,
            "prompt":"approved test fixture","negative":"","referenceDigest":None,"width":128,"height":128,
            "frames":17,"control":"APPROXIMATE_FRAMING","inputRights":"owner-created fixture",
            "executionProfileDigest":self.profile_digest,"authorizationExpiresAt":"2099-01-01T00:00:00Z"}
        self.request_digest=local_generation.sha(encode(self.intent))
        self.generation={"admission":{"resultId":self.result,"seed":7,"request":self.intent},"requestDigest":self.request_digest,
            "profileDigest":self.profile_digest,"dispatchDomainDigest":self.domain,"effective":self.intent,
            "workflowDigest":self.profile["workflowDigest"],"modelIds":self.profile["modelIds"],
            "modelFiles":self.profile["modelFiles"],"weightDigests":self.profile["weightDigests"],
            "budgetDigest":self.budget,"maximumAttempts":1,"maxOutputBytes":4096,"estimatedExternalCostCents":0}
        self.key=self.root/"worker.key";self.key.write_text("1"*64);self.key.chmod(0o600)
        self.ledger=self.root/"attempts.sqlite"
        self.input=self.root/"input";self.output=self.root/"output"
        self.input.mkdir();self.output.mkdir()
        self.grant={"tenant":self.tenant,"project":self.project,"enabled":True,"expiresAt":"2099-01-01T00:00:00Z",
            "platformRequestDigests":[self.request_digest],"intentDigests":[local_generation.sha(encode(self.intent))],
            "dispatchDomainDigest":self.domain,"profiles":{"VIDEO":self.profile},"port":8188,
            "workerKeyFile":str(self.key),"inputDirectory":str(self.input),"outputDirectory":str(self.output),
            "referenceSuffix":".jpg","ledger":str(self.ledger)}
        self.grant_path=self.root/"grant.json";self.grant_path.write_text(json.dumps(self.grant))
        self.actions=[];self.cancelled_flag=False;self.heartbeats=[]
        ControlledProvider.job=self.job;ControlledProvider.history_reads=0
        ControlledProvider.calls=[];ControlledProvider.deletes=[]

    def tearDown(self):
        self.temp.cleanup()

    def run_case(self,scenario):
        self.cancelled_flag=False
        def project_call(api,header,method,route,directory,**options):
            if method=="GET":
                return json.dumps({"state":"ACCEPTED","cancellationRequested":self.cancelled_flag}).encode()
            if route.endswith("/preview"):
                return json.dumps({"eligible":True,"requestDigest":self.request_digest,
                    "profileDigest":self.profile_digest,"effective":self.intent}).encode()
            action=route.rsplit("/worker/",1)[1]
            self.actions.append((action,options.get("body")))
            bound={"resultId":self.result,"requestDigest":self.request_digest,"profileDigest":self.profile_digest,
                "dispatchDomainDigest":self.domain,"providerJobId":self.job}
            if action=="dispatch":
                return json.dumps({**bound,"state":"DISPATCHING","submitAllowed":True,"cancellationWon":False,
                    "providerContactMayHaveStarted":False}).encode()
            if action=="contact":
                return json.dumps({**bound,"state":"CONTACTING","submitAllowed":True,"cancellationWon":False,
                    "providerContactMayHaveStarted":True}).encode()
            if action=="cancel":
                self.cancelled_flag=True
            return json.dumps({"state":"CANCELLED" if action=="outcome" else "ACCEPTED"}).encode()

        def cancelled():
            if any(action=="accepted" for action,_ in self.actions):
                self.cancelled_flag=True
            return self.cancelled_flag

        ControlledProvider.scenario=scenario
        with patch.object(picture_adapter,"project_call",side_effect=project_call), \
                patch.object(local_generation,"Loopback",ControlledProvider), \
                patch.object(picture_adapter,"Loopback",ControlledProvider), \
                patch.object(picture_adapter.time,"sleep",return_value=None):
            with self.assertRaises(TimeoutError if scenario=="absent" else InterruptedError):
                picture_adapter.materialize(self.generation,self.tenant,self.project,"http://127.0.0.1:18080",
                    b"Authorization: Bearer fixture\n",self.grant_path,self.root,cancelled,
                    lambda detail:self.heartbeats.append(detail))

    def test_queued_cancellation_deletes_only_the_reserved_provider_job(self):
        self.run_case("pending")
        self.assertEqual([self.job],ControlledProvider.deletes)
        self.assertEqual(1,sum(route=="/prompt" for route,_ in ControlledProvider.calls))
        self.assertNotIn("publish-reservation",[action for action,_ in self.actions])
        self.assertFalse(any("interrupt" in route for route,_ in ControlledProvider.calls))

    def outcomes(self):
        return [body["state"] for action,body in self.actions if action=="outcome"]

    def test_deletion_acknowledgement_is_not_a_stop_receipt(self):
        self.run_case("race")
        self.assertEqual(["SUCCEEDED"], self.outcomes())
        self.assertEqual([self.job],ControlledProvider.deletes)
        self.assertEqual(2,sum(path.startswith("/history") for path,_ in ControlledProvider.calls))

    def test_lost_delete_response_reconciles_without_resubmitting(self):
        self.run_case("lost")
        self.assertEqual(["SUCCEEDED"], self.outcomes())
        self.assertEqual([self.job],ControlledProvider.deletes)
        self.assertEqual(1,sum(path=="/prompt" for path,_ in ControlledProvider.calls))

    def test_missing_history_does_not_release_capacity(self):
        self.run_case("absent")
        self.assertEqual([],self.outcomes())
        self.assertNotIn("publish-reservation",dict(self.actions))

    def test_unrelated_receipt_cannot_settle_cancellation(self):
        self.run_case("unrelated")
        self.assertEqual(["SUCCEEDED"], self.outcomes())

    def test_completed_before_delete_is_physically_successful_but_suppressed(self):
        self.run_case("completed")
        self.assertEqual(["SUCCEEDED"],self.outcomes())
        self.assertNotIn("publish-reservation",dict(self.actions))

    def test_running_job_finishes_late_but_cancellation_suppresses_publication(self):
        self.run_case("running")
        self.assertEqual([],ControlledProvider.deletes)
        self.assertEqual(1,sum(route=="/prompt" for route,_ in ControlledProvider.calls))
        self.assertGreaterEqual(sum(route.startswith("/history/") for route,_ in ControlledProvider.calls),2)
        self.assertNotIn("publish-reservation",[action for action,_ in self.actions])
        self.assertFalse(any("interrupt" in route for route,_ in ControlledProvider.calls))
        self.assertIn("WAITING_FOR_PROVIDER_RESULT",[beat["state"] for beat in self.heartbeats])


if __name__=="__main__":
    unittest.main()
