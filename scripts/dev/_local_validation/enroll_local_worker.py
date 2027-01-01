"""Install the reviewed CPU profile only in the owned first-render test database."""
import json
import os
import subprocess
import sys
from pathlib import Path

root = Path(os.environ["MEDIA_PLATFORM_VALIDATION_OUTPUT"])
context = json.loads((root / "07-runtime/local-context.json").read_text())
if context["database"] != "mp_f8_canon_a2":
    raise ValueError("Unexpected first-render database")
mode = sys.argv[1]
if mode not in {"WORKER", "COMBINED"}:
    raise ValueError("Unknown validation role")
login = "mp_worker" if mode == "WORKER" else "mp_combined"
# Exact sealed bindings of the standard CPU validation distribution. A different
# installed build requires the test owner to qualify and update its preset.
# FFmpeg 1.4.0 with the timed-text profile. The previous preset stays with the old reader.
# Never learn an allowlist from the worker that is requesting admission.
contracts = {
    "5b89363599f35b86b63f3eb4828e2be4fd9fa71a9100c4abb27bd9a9b0b671a7":
        ["media.cover-image", "media.thumbnail", "media.transcode", "render.composite", "render.output", "subtitle.rasterize", "video.decode"],
    "ad0bde33e99893a90a46224eac73dc4ff0e1d6977c234d74f85991b1c671cc9a":
        ["audio.decode", "media.transcode", "render.composite", "render.multitrack-composite", "render.output", "video.decode"],
}
policy = {"enabled": sorted(cap + "@" + pin for pin, caps in contracts.items() for cap in caps),
          "devices": [], "slots": 1, "drain": False}
statement = f"""begin;
insert into identity.tenant(id,name,created_at) values ('tenant-fr-e2e','Owned first render',now());
insert into identity.workspace(id,tenant_id,name,created_at,updated_at)
values ('workspace-fr-e2e','tenant-fr-e2e','First render',now(),now());
insert into worker_fabric.wf_native_host values ('local',1);
insert into worker_fabric.wf_native_enrollment
(node_id,login_name,host_id,tenant_id,workspace_id,label,preset_version,policy_version,desired)
values ('local-ffmpeg','{login}','local','tenant-fr-e2e','workspace-fr-e2e','First render','reviewed-test-cpu-6',1,'{json.dumps(policy)}');
commit;"""
command = json.loads((root / "07-runtime/podman-base.json").read_text())
environment = json.loads((root / "03-build/podman/environment.json").read_text())
subprocess.run(command + ["exec", "-i", "--user", "postgres", context["container_id"], "psql", "-XAt",
                         "-v", "ON_ERROR_STOP=1", "-U", "mp_owner", "-d", context["database"]],
               input=statement, text=True, env=environment, check=True)
