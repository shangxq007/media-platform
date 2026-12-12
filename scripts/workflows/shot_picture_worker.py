"""Run the versioned picture-production activity with a locally configured producer.

The executable receives two paths, a JSON shot request and an output MP4. It must
reproduce the same bytes for a retried request. Credentials stay in the adapter.
"""
import argparse
import asyncio
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
from urllib.parse import quote, urlsplit

from temporalio import activity
from temporalio.client import Client
from temporalio.exceptions import ApplicationError
from temporalio.worker import Worker


class PictureProduction:
    def __init__(self, api, token_file, executable, enhancer=None, camera_preview=None, surface_renderer=None, generation_grant=None):
        self.api = api.rstrip("/")
        self.token_file = token_file
        self.executable = executable
        self.generation_grant = generation_grant
        self.enhancer = enhancer
        self.camera_preview = camera_preview
        self.surface_renderer = surface_renderer

    @activity.defn(name="ProduceShotPictureV1")
    def produce(self, run_id: str, tenant: str, project: str, input_json: str) -> str:
        shot = json.loads(input_json)
        with tempfile.TemporaryDirectory(prefix="shot-picture-") as directory:
            work = Path(directory)
            request = work / "request.json"
            enhancement = shot.get("enhancement")
            output = work / ("enhanced-2x.mp4" if enhancement else "picture.mp4")
            request.write_text(input_json)
            token = self.token_file.read_text().strip()
            if not token or any(c.isspace() for c in token):
                raise ValueError("Invalid worker credential")
            header = ("Authorization: Bearer " + token + "\n").encode()
            project_api = self.api + "/api/tenants/" + quote(tenant, safe="") + "/projects/" + quote(project, safe="")
            local_env = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"}
            metadata = []
            camera = shot.get("cameraPreview")
            generation = shot.get("generation")
            mime = "video/mp4"
            publication = None
            if generation:
                if not self.generation_grant:
                    raise ApplicationError("No local generation grant", non_retryable=True)
                from generation.picture_adapter import materialize
                activity.heartbeat({"resultId":str(generation["admission"]["resultId"]),"state":"VALIDATING"})
                output, mime, publication = materialize(generation, tenant, project, project_api, header,
                    self.generation_grant, work, activity.is_cancelled, activity.heartbeat)
                if publication.get("alreadyPublished"):
                    return json.dumps({"artifactId":publication["artifactId"],
                                       "contentDigest":publication["contentDigest"],
                                       "mediaStreamId":publication["mediaStreamId"],
                                       "deliveryBytes":publication["deliveryBytes"]},separators=(",",":"))
            elif camera:
                renderer = self.surface_renderer if camera.get("surface") else self.camera_preview
                if not renderer:
                    raise ApplicationError("Camera preview is unavailable on this picture worker", non_retryable=True)
                produced = subprocess.run([renderer, request, output], cwd=work, timeout=300,
                                          env=local_env, stdin=subprocess.DEVNULL, capture_output=True, text=True, check=True)
                receipt, = [json.loads(line.removeprefix("CAMERA_PRODUCTION ")) for line in produced.stdout.splitlines()
                            if line.startswith("CAMERA_PRODUCTION ")]
                if receipt["manifestDigest"] != shot["shotVersion"] or receipt["outputDigest"] != hashlib.sha256(output.read_bytes()).hexdigest():
                    raise ValueError("Camera preview receipt differs from the pinned production")
                if camera.get("surface") and receipt.get("scenePin") != camera["surface"]["pin"]:
                    raise ValueError("Scene version differs from admission")
                (work / "rendition.json").write_text(json.dumps({"cameraSource":camera["source"],"pass":shot["pass"]}))
                metadata = ["--form","shotRendition=@rendition.json;type=application/json"]
            elif enhancement:
                if not self.enhancer:
                    raise ApplicationError("2× super-resolution is not configured on the picture worker", non_retryable=True)
                original = work / "original.mp4"
                previous = shot["previous"]
                try:
                    subprocess.run(["curl", "--silent", "--show-error", "--fail", "--max-time", "15",
                                    "--max-filesize", str(64 * 1024 * 1024), "--header", "@-",
                                    "--output", original, project_api + "/source-artifacts/" +
                                    quote(previous["artifactId"], safe="") + "/content"],
                                   cwd=work, input=header, capture_output=True, check=True)
                    if hashlib.sha256(original.read_bytes()).hexdigest() != previous["contentDigest"]:
                        raise ValueError("Source bytes do not match the admitted pin")
                    production = subprocess.run([self.enhancer, request, original, output], cwd=work,
                                                timeout=100, env=local_env, stdin=subprocess.DEVNULL,
                                                capture_output=True, text=True, check=True)
                    receipt, = [json.loads(line.removeprefix("ENHANCEMENT_RECEIPT "))
                                for line in production.stdout.splitlines() if line.startswith("ENHANCEMENT_RECEIPT ")]
                    if (receipt["sourceDigest"] != previous["contentDigest"]
                            or receipt["sourceInterval"] != enhancement or receipt["scale"] != 2
                            or receipt["outputDigest"] != hashlib.sha256(output.read_bytes()).hexdigest()):
                        raise ValueError("Enhancement receipt does not match the admitted production")
                except (OSError, ValueError, KeyError, subprocess.SubprocessError):
                    raise ApplicationError("2× super-resolution could not verify the source or produce the interval") from None
            else:
                subprocess.run([self.executable, str(request), str(output)], cwd=work, timeout=100,
                               env=local_env, stdin=subprocess.DEVNULL, check=True)
                (work / "rendition.json").write_text(json.dumps({"intent": shot["intent"], "pass": shot["pass"]}))
                metadata = ["--form", "shotRendition=@rendition.json;type=application/json"]
            if not output.is_file() or not 0 < output.stat().st_size <= 64 * 1024 * 1024:
                raise ValueError("Producer did not deliver a bounded MP4")
            # Supply the bearer through a private pipe. Neither argv nor activity history contains it.
            response = subprocess.run(["curl", "--silent", "--show-error", "--fail", "--max-time", "60",
                                       "--header", "@-", "--header", "Idempotency-Key: shot-production-" + run_id,
                                       "--form", f"file=@{output.name};type={mime}", *metadata, project_api + "/source-media"],
                                      cwd=work, input=header, capture_output=True, check=True)
            accepted = json.loads(response.stdout)
            streams = [s for s in accepted["streams"] if s["kind"] == "VIDEO"]
            if (len(streams) != 1 or accepted["contentDigest"] != hashlib.sha256(output.read_bytes()).hexdigest()
                    or generation and accepted["contentDigest"] != publication["deliveryDigest"]
                    or (not enhancement and not generation and (accepted["shotRendition"]["shotVersion"] != shot["shotVersion"]
                                             or accepted["shotRendition"]["pass"] != shot["pass"]))
                    or (enhancement and (len(accepted["streams"]) != 1 or accepted["duration"] != receipt["duration"]))):
                raise ValueError("Registered output does not match produced picture")
            if generation:
                grant=json.loads(self.generation_grant.read_bytes())
                key_path=Path(grant["workerKeyFile"])
                key=key_path.read_bytes()
                if key_path.is_symlink() or not re.fullmatch(rb"[0-9a-f]{64}",key):
                    raise ValueError("Local generation Worker credential is unavailable")
                worker_header=header+b"X-Generation-Worker-Key: "+key+b"\n"
                route=("/shot-generation/results/"+quote(publication["resultId"],safe="")+"/worker/published")
                body={"profileDigest":publication["profileDigest"],
                      "dispatchDomainDigest":publication["dispatchDomainDigest"],
                      "deliveryDigest":accepted["contentDigest"],"deliveryBytes":publication["deliveryBytes"],
                      "artifactId":accepted["artifactId"],"mediaStreamId":streams[0]["streamId"]}
                completed=subprocess.run(["curl","--silent","--show-error","--fail","--max-time","30",
                    "--request","POST","--header","@-","--header","Content-Type: application/json",
                    "--data-binary",json.dumps(body),project_api+route],cwd=work,input=worker_header,
                    capture_output=True,check=True)
                if json.loads(completed.stdout)["state"]!="PUBLISHED":
                    raise ValueError("Generation delivery receipt did not complete")
            if camera:
                print("CAMERA_DELIVERY " + json.dumps({**receipt, "runId":run_id, "artifactId":accepted["artifactId"]}), flush=True)
            if enhancement:
                # Worker-only receipt. Implementation details are not placed in the project API or workflow output.
                print("ENHANCEMENT_PRODUCTION " + json.dumps({
                    **receipt, "runId": run_id, "artifactId": accepted["artifactId"],
                    "mediaStreamId": streams[0]["streamId"]}, separators=(",", ":")), flush=True)
            return json.dumps({"artifactId": accepted["artifactId"], "contentDigest": accepted["contentDigest"],
                               "mediaStreamId": streams[0]["streamId"]}, separators=(",", ":"))


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--temporal", required=True)
    parser.add_argument("--namespace", required=True)
    parser.add_argument("--api", required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--producer", type=Path, required=True)
    parser.add_argument("--super-resolution", type=Path)
    parser.add_argument("--camera-preview", type=Path, default=Path(__file__).with_name("camera_preview.py"))
    parser.add_argument("--surface-renderer", type=Path, help="Explicit local admission for the surface renderer")
    parser.add_argument("--generation-grant", type=Path, help="Serve the local generation queue with this scoped grant")
    args = parser.parse_args()
    endpoint = urlsplit(args.api)
    if endpoint.scheme != "https" and not (endpoint.scheme == "http" and endpoint.hostname in {"localhost","127.0.0.1","::1"}):
        parser.error("Use HTTPS for a remote project API")
    adapter = PictureProduction(args.api, args.token_file, args.producer.resolve(strict=True),
                                args.super_resolution.resolve(strict=True) if args.super_resolution else None,
                                args.camera_preview.resolve(strict=True) if args.camera_preview else None,
                                args.surface_renderer.resolve(strict=True) if args.surface_renderer else None,
                                args.generation_grant.resolve(strict=True) if args.generation_grant else None)
    client = await Client.connect(args.temporal, namespace=args.namespace)
    if args.generation_grant:
        grant=json.loads(args.generation_grant.read_bytes())
        domain=grant.get("dispatchDomainDigest","")
        if not re.fullmatch(r"[0-9a-f]{64}",domain) or any(
                profile.get("dispatchDomainDigest")!=domain for profile in grant.get("profiles",{}).values()):
            parser.error("Generation grant has no exact shared execution-domain identity")
        queue="shot-local-generation-v1-"+domain
    else:
        queue="shot-picture-production-v1"
    concurrency = 1 if args.generation_grant else 2
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        await Worker(client, task_queue=queue, activities=[adapter.produce],
                     activity_executor=pool, max_concurrent_activities=concurrency).run()


if __name__ == "__main__":
    asyncio.run(main())
