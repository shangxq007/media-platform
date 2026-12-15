"""Verify the FAOF-2 single-platform Docker manifest and its configuration."""
import hashlib
import json
import os
import subprocess


def verify(image, config, manifest, local):
    pin = image.split("@", 1)[1]
    actual = "sha256:" + hashlib.sha256(manifest).hexdigest()
    if actual != pin:
        raise ValueError("Coq manifest digest mismatch")
    document = json.loads(manifest)
    if (document["schemaVersion"] != 2 or
            document["mediaType"] != "application/vnd.docker.distribution.manifest.v2+json" or
            document["config"]["digest"] != config):
        raise ValueError("Coq configuration does not match the pinned manifest")
    if (local["Os"], local["Architecture"]) != ("linux", "amd64"):
        raise ValueError("Coq platform mismatch")
    if image not in {ref if ref.startswith("docker.io/") else "docker.io/" + ref
                     for ref in local["RepoDigests"]}:
        raise ValueError("Local Coq repository digest mismatch")
    # Docker's classic store exposes the config ID. Its containerd store can
    # expose the manifest ID. Both are verified above, independently of Id.
    if local["Id"] not in (config, actual):
        raise ValueError("Local Coq image ID mismatch")


def main():
    image, config = os.environ["COQ_IMAGE"], os.environ["COQ_CONFIG"]
    raw = subprocess.check_output(["docker", "buildx", "imagetools", "inspect", "--raw", image])
    # Some CLI versions terminate raw output with a newline. Only remove it
    # when the remaining bytes hash to the independent registry pin.
    if raw.endswith(b"\n") and "sha256:" + hashlib.sha256(raw[:-1]).hexdigest() == image.split("@")[1]:
        raw = raw[:-1]
    local, = json.loads(subprocess.check_output(["docker", "image", "inspect", image]))
    print(f"engine=docker platform={local['Os']}/{local['Architecture']} pinned={image} "
          f"manifest=sha256:{hashlib.sha256(raw).hexdigest()} "
          f"config={json.loads(raw)['config']['digest']} ID={local['Id']}", flush=True)
    verify(image, config, raw, local)
    try:
        verify(image, config, raw, dict(local, Id="sha256:" + "0" * 64))
    except ValueError as error:
        if str(error) != "Local Coq image ID mismatch":
            raise
        print("Wrong Coq image ID rejected")
    else:
        raise AssertionError("Wrong Coq image ID accepted")


if __name__ == "__main__":
    main()
