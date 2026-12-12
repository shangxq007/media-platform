"""Offline regression checks for the authenticated generation dispatch boundary."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import uuid
from datetime import datetime, timezone, timedelta

import local_generation as generation


class ControlledProvider:
    calls = []
    response = None
    fail = False

    def __init__(self, port):
        pass

    def json(self, route, payload):
        self.calls.append((route, payload["prompt_id"]))
        if self.fail:
            raise TimeoutError("injected lost provider response")
        return self.response or {"prompt_id": payload["prompt_id"]}


class DispatchIdentityTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.model_paths = {}
        for role in ("diffusion", "encoder", "vae"):
            path = self.root / (role + ".safetensors")
            path.write_bytes(("fixture-" + role).encode())
            self.model_paths[role] = path
        weights = {role: hashlib.sha256(path.read_bytes()).hexdigest()
                   for role, path in self.model_paths.items()}
        source = Path(generation.__file__)
        adapter = source.with_name("picture_adapter.py")
        worker = source.parent.parent / "shot_picture_worker.py"
        workflow_digest = generation.sha(generation.encode({
            "localGenerationSha256": hashlib.sha256(source.read_bytes()).hexdigest(),
            "pictureAdapterSha256": hashlib.sha256(adapter.read_bytes()).hexdigest(),
            "pictureWorkerSha256": hashlib.sha256(worker.read_bytes()).hexdigest(),
        }))
        self.domain = "a" * 64
        self.budget = "b" * 64
        self.profile = {
            "capabilityVersion": "creative.generation/v1",
            "workflowDigest": workflow_digest,
            "weightDigests": weights,
            "weightPaths": {role: str(path) for role, path in self.model_paths.items()},
            "modelIds": {"diffusion": "wan-ai/wan2.1-t2v-1.3b", "encoder": "google/umt5-xxl", "vae": "wan-ai/wan2.1-vae"},
            "modelFiles": {role: path.name for role, path in self.model_paths.items()},
            "dispatchDomainDigest": self.domain,
            "budgetDigest": self.budget,
            "controls": ["APPROXIMATE_FRAMING"],
            "maximumAttempts": 1,
            "attemptLimit": 1,
            "maxOutputBytes": 4096,
            "estimatedExternalCostCents": 0,
        }
        identity = [self.profile["capabilityVersion"], workflow_digest, dict(sorted(weights.items())),
                    dict(sorted(self.profile["modelIds"].items())),
                    dict(sorted(self.profile["modelFiles"].items())), self.domain, self.budget,
                    ["APPROXIMATE_FRAMING"], 1, 4096, 0]
        self.profile_digest = generation.sha(generation.encode(identity))
        self.intent = {
            "project": "fixture-project", "modality": "VIDEO", "cameraManifestDigest": "c" * 64,
            "prompt": "fixture harbor approach", "negative": "", "referenceDigest": None,
            "width": 320, "height": 192, "frames": 17, "control": "APPROXIMATE_FRAMING",
            "inputRights": "owner-created fixture", "executionProfileDigest": self.profile_digest,
            "authorizationExpiresAt":"2099-01-01T00:00:00Z",
        }
        self.grant = {
            "tenant": "fixture-tenant", "project": self.intent["project"], "enabled": True,
            "expiresAt":"2099-01-01T00:00:00Z",
            "port": 8188, "dispatchDomainDigest": self.domain,
            "intentDigests": [generation.sha(generation.encode(self.intent))],
            "profiles": {"VIDEO": self.profile},
        }
        self.config = self.root / "grant.json"
        self.config.write_text(json.dumps(self.grant))
        self.result_id = str(uuid.uuid4())
        self.provider_job = str(uuid.uuid4())
        self.request_digest = "d" * 64
        self.permit = {
            "resultId": self.result_id, "requestDigest": self.request_digest,
            "profileDigest": self.profile_digest, "dispatchDomainDigest": self.domain,
            "providerJobId": self.provider_job, "state": "CONTACTING",
            "submitAllowed": True, "cancellationWon": False,
        }
        ControlledProvider.calls = []
        ControlledProvider.response = None
        ControlledProvider.fail = False
        generation.Loopback = ControlledProvider

    def tearDown(self):
        self.temp.cleanup()

    def submit(self, store, permit=None):
        return generation.submit(
            self.intent, self.result_id, 42, self.config, store,
            dispatch_permit=permit if permit is not None else self.permit,
            provider_job=self.provider_job, expected_request_digest=self.request_digest,
            expected_profile_digest=self.profile_digest, expected_domain_digest=self.domain,
        )

    def test_missing_or_mismatched_platform_reservation_never_contacts_provider(self):
        denied = dict(self.permit, submitAllowed=False)
        with self.assertRaises(PermissionError):
            self.submit(self.root / "denied.sqlite", denied)
        mismatched = dict(self.permit, requestDigest="e" * 64)
        with self.assertRaises(PermissionError):
            self.submit(self.root / "mismatch.sqlite", mismatched)
        self.assertEqual([], ControlledProvider.calls)

    def test_lost_acceptance_reply_recovers_same_ledger_without_resubmission(self):
        ControlledProvider.fail = True
        store = self.root / "attempts.sqlite"
        with self.assertRaisesRegex(TimeoutError, "injected lost provider response"):
            self.submit(store)
        ControlledProvider.fail = False
        recovered = self.submit(store)
        self.assertEqual("UNCERTAIN", recovered["state"])
        self.assertTrue(recovered["recovered"])
        self.assertEqual([("/prompt", self.provider_job)], ControlledProvider.calls)

    def test_provider_cannot_change_reserved_job_identity(self):
        ControlledProvider.response = {"prompt_id": str(uuid.uuid4())}
        store = self.root / "changed-id.sqlite"
        with self.assertRaisesRegex(ValueError, "changed the reserved job identity"):
            self.submit(store)
        self.assertEqual(1, len(ControlledProvider.calls))
        ControlledProvider.response = None
        recovered = self.submit(store)
        self.assertEqual("UNCERTAIN", recovered["state"])
        self.assertEqual(1, len(ControlledProvider.calls))

    def test_expired_grant_is_rejected_before_provider_contact(self):
        expired=dict(self.grant,expiresAt="2000-01-01T00:00:00Z")
        self.config.write_text(json.dumps(expired))
        with self.assertRaisesRegex(PermissionError,"scope unavailable"):
            generation.verify(self.intent,expired)
        self.assertEqual([],ControlledProvider.calls)

    def test_cancellation_after_reservation_but_before_provider_call_is_terminal(self):
        store=self.root/"cancel-before-contact.sqlite"
        with self.assertRaises(generation.ProviderCancelledBeforeContact):
            generation.submit(self.intent,self.result_id,42,self.config,store,
                dispatch_permit=self.permit,provider_job=self.provider_job,
                expected_request_digest=self.request_digest,expected_profile_digest=self.profile_digest,
                expected_domain_digest=self.domain,before_provider_contact=lambda:False)
        self.assertEqual([],ControlledProvider.calls)
        with generation.ledger(store) as db:
            state,=db.execute("select state from attempt where project=? and result=?",
                              (self.intent["project"],self.result_id)).fetchone()
        self.assertEqual("PROVIDER_CANCELLED",state)


if __name__ == "__main__":
    unittest.main()
