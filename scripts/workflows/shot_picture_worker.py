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
import subprocess
import tempfile
from urllib.parse import quote, urlsplit

from temporalio import activity
from temporalio.client import Client
from temporalio.worker import Worker


class PictureProduction:
    def __init__(self, api, token_file, executable):
        self.api = api.rstrip("/")
        self.token_file = token_file
        self.executable = executable

    @activity.defn(name="ProduceShotPictureV1")
    def produce(self, run_id: str, tenant: str, project: str, input_json: str) -> str:
        shot = json.loads(input_json)
        with tempfile.TemporaryDirectory(prefix="shot-picture-") as directory:
            work = Path(directory)
            request = work / "request.json"
            output = work / "picture.mp4"
            request.write_text(input_json)
            subprocess.run([self.executable, str(request), str(output)], cwd=work, timeout=100,
                           env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"}, stdin=subprocess.DEVNULL,
                           check=True)
            if not output.is_file() or not 0 < output.stat().st_size <= 64 * 1024 * 1024:
                raise ValueError("Producer did not deliver a bounded MP4")
            metadata = work / "rendition.json"
            metadata.write_text(json.dumps({"intent": shot["intent"], "pass": shot["pass"]}))
            # Supply the bearer through a private pipe. Neither argv nor activity history contains it.
            token = self.token_file.read_text().strip()
            if not token or any(c.isspace() for c in token):
                raise ValueError("Invalid worker credential")
            url = self.api + "/api/tenants/" + quote(tenant, safe="") + "/projects/" + quote(project, safe="") + "/source-media"
            response = subprocess.run(["curl", "--silent", "--show-error", "--fail", "--max-time", "60",
                                       "--header", "@-", "--header", "Idempotency-Key: shot-production-" + run_id,
                                       "--form", "file=@picture.mp4;type=video/mp4",
                                       "--form", "shotRendition=@rendition.json;type=application/json", url],
                                      cwd=work, input=("Authorization: Bearer " + token + "\n").encode(),
                                      capture_output=True, check=True)
            accepted = json.loads(response.stdout)
            streams = [s for s in accepted["streams"] if s["kind"] == "VIDEO"]
            if (accepted["shotRendition"]["shotVersion"] != shot["shotVersion"]
                    or accepted["shotRendition"]["pass"] != shot["pass"] or len(streams) != 1
                    or accepted["contentDigest"] != hashlib.sha256(output.read_bytes()).hexdigest()):
                raise ValueError("Registered output does not match produced picture")
            return json.dumps({"artifactId": accepted["artifactId"], "contentDigest": accepted["contentDigest"],
                               "mediaStreamId": streams[0]["streamId"]}, separators=(",", ":"))


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--temporal", required=True)
    parser.add_argument("--namespace", required=True)
    parser.add_argument("--api", required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--producer", type=Path, required=True)
    args = parser.parse_args()
    endpoint = urlsplit(args.api)
    if endpoint.scheme != "https" and not (endpoint.scheme == "http" and endpoint.hostname in {"localhost","127.0.0.1","::1"}):
        parser.error("Use HTTPS for a remote project API")
    adapter = PictureProduction(args.api, args.token_file, args.producer.resolve(strict=True))
    client = await Client.connect(args.temporal, namespace=args.namespace)
    with ThreadPoolExecutor(max_workers=2) as pool:
        await Worker(client, task_queue="shot-picture-production-v1", activities=[adapter.produce],
                     activity_executor=pool, max_concurrent_activities=2).run()


if __name__ == "__main__":
    asyncio.run(main())
