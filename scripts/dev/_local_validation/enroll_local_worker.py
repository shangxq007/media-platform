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
# FFmpeg 1.3.0 CPU preset. Keep the explicit binding even when all six capability names match.
# Never learn an allowlist from the worker that is requesting admission.
profile = Path(__file__).with_name("reviewed-test-cpu-5.json")
policy = json.dumps(json.loads(profile.read_text())).replace("'", "''")
statement = f"""begin;
insert into identity.tenant(id,name,created_at) values ('tenant-fr-e2e','Owned first render',now());
insert into identity.workspace(id,tenant_id,name,created_at,updated_at)
values ('workspace-fr-e2e','tenant-fr-e2e','First render',now(),now());
insert into worker_fabric.wf_native_host values ('local',1);
insert into worker_fabric.wf_native_enrollment
(node_id,login_name,host_id,tenant_id,workspace_id,label,preset_version,policy_version,desired)
values ('local-ffmpeg','{login}','local','tenant-fr-e2e','workspace-fr-e2e','First render','reviewed-test-cpu-5',1,'{policy}');
commit;"""
command = json.loads((root / "07-runtime/podman-base.json").read_text())
environment = json.loads((root / "03-build/podman/environment.json").read_text())
subprocess.run(command + ["exec", "-i", "--user", "postgres", context["container_id"], "psql", "-XAt",
                         "-v", "ON_ERROR_STOP=1", "-U", "mp_owner", "-d", context["database"]],
               input=statement, text=True, env=environment, check=True)
