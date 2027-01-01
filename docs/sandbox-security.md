# Sandbox Runtime Module — Security Configuration

## Overview

The sandbox runtime module provides code execution capabilities for user-submitted scripts.
**Production environments must NOT enable in-process eval.**

## Private worker contract

The API role runs one fixed interpreter check at startup when `app.sandbox.enabled`
is true. Default, dev and production profiles keep this disabled. The check requires
`app.sandbox.execution-mode=external`, `python` in `app.sandbox.allowed-languages`
and `app.sandbox.worker.base-url` set to the isolated guest loopback
`http://127.0.0.1:8091` or the private TLS origin `https://sandbox-worker:8091`.
No public submission endpoint, script capability, result store or billing authority
is registered by this check. Worker and workflow roles must never receive this API key.

Provision the same high-entropy API-only key separately in the two trusted
processes. Set `app.sandbox.worker.api-key-file` in the API and
`sandbox.worker.api-key-file` in the isolated sandbox. Use an absolute,
non-symlink regular file, readable only by its owner, with 43–128 base64url
characters. Never mount it into a job. Keep credentials, headers, code,
private paths and session values out of logs and evidence. No credential
or a failed interpreter probe keeps `GET /v1/sandbox/healthz` down.

Every POST under `/v1/sandbox` requires a single API bearer credential,
`X-Sandbox-Role` equal to `API`, and a bounded body with Content-Length.
Request metadata grants no authority.

1. POST `/session` with an empty body. Split the reply at the slash into
   `X-Sandbox-Generation` and `X-Sandbox-Request` for subsequent calls.
   An unused ticket expires after 15 seconds. A restart changes the generation.
2. POST `/execute` once with JSON fields `language`, `code` and `timeoutMs`.
   The worker enforces its own limits. The response identifies the stable
   worker separately from its session. The reported Python version comes from
   a fixed confined probe. The current Jammy image uses distribution Python 3.
   A successful version comparison grants no production policy approval.
3. POST `/cancel` with the same binding. HTTP 202 acknowledges the request.
   Only the original execution response with HTTP 409 and `CANCELLED`
   confirms cancellation of an active process after cleanup. It carries no output.
   A bare 409 rejects stale or consumed work. Treat a disconnect or error as
   unconfirmed. Never infer settlement from transport status.

In the supervised two-slot configuration set `sandbox.worker.mounted-job-outputs`
only with two independent private 2 MiB tmpfs mounts for job outputs.
The 1 MiB capture limit applies separately. Keep job isolation, deny egress,
and verify child exit and empty mounts before reuse.

## Isolated VM comparison

Ordinary Compose keeps the external check disabled. A private supervisor can stage
[the verification entry](../infra/egress/sandbox-check.py) and the matching role JAR
read-only at /input/sandbox-check.py and /app/app.jar. Use distinct mount and PID
namespaces, a shared private loopback network for this pair only, zero capabilities,
no privilege gain, syscall filtering, and a bounded cgroup for each service.
Provision separate owner-only copies of one ephemeral credential as /input/key
(mode 0400) in the API and sandbox views. No other role receives the credential.

Run python3 -IB /input/sandbox-check.py sandbox-worker as 10003 with two private
0700 directories /tmp/worker-slots/{0,1}, each with its own empty 2 MiB tmpfs
mounted at .sandbox-output. Once healthy, run python3 -IB /input/sandbox-check.py api
as 10001 in the API view with its own database and authentication settings. The
sandbox receives no API storage or proxy settings. Keep one worker per isolated
pair, bound to loopback. Only the generation identifies the current process.
Stop on missing inputs or a failed probe. Keep the existing OCI path until a
separate equivalence decision. This check grants no user scripting capability.

## Why Production Must Not Use In-Process Eval

1. **Blocklist bypass**: `DefaultSandboxSecurityPolicy` uses string matching, which can be bypassed with encoding, obfuscation, or dynamic class loading.
2. **Same-JVM execution**: `ScriptEngine.eval()` runs in the same JVM as the main application. A successful exploit has full access to the application, database credentials, and network.
3. **No resource isolation**: Timeout only limits execution time, not CPU, memory, file system, or network access.
4. **Audit risk**: Dynamic code execution is flagged in security audits.

## Audit Logging

All execution attempts are logged to `SANDBOX_AUDIT` logger:

```
event=sandbox_execute result=DENIED reason=module_disabled language=javascript
event=sandbox_execute result=ATTEMPT mode=EXTERNAL language=python codeHash=a1b2c3d4e5f6a7b8 codeLength=42 timeoutMs=5000
event=sandbox_execute result=SUCCESS mode=EXTERNAL language=python codeHash=a1b2c3d4e5f6a7b8
event=sandbox_execute result=FAILED mode=EXTERNAL language=python codeHash=a1b2c3d4e5f6a7b8 error=...
event=sandbox_execute result=TIMEOUT mode=EXTERNAL language=python codeHash=a1b2c3d4e5f6a7b8 timeoutMs=5000
```

**Never logs actual code.** Only logs `codeHash` (SHA-256 truncated to 16 hex chars) and `codeLength`.

## Category Constraints

The `audit_records.category` column has:
- **NOT NULL** constraint — every record must have a category
- **CHECK** constraint — only valid `AuditCategory` enum values are allowed
- **UNKNOWN** category — used for historical records that cannot be reliably classified

## Security Test Checklist

- [ ] `sandbox.enabled=false` rejects all execute requests
- [ ] `sandbox.execution-mode=disabled` rejects all execution
- [ ] `sandbox.execution-mode=in-process` + `allow-in-process-eval=false` rejects eval
- [ ] `sandbox.execution-mode=external` calls worker port
- [ ] External mode does NOT call ScriptEngine.eval()
- [ ] Worker unavailable returns clear error
- [ ] Worker timeout returns TIMEOUT status
- [ ] Worker error returns ERROR status
- [ ] Audit log contains codeHash but not actual code
- [ ] Audit log does not contain Authorization/token/secret headers
- [ ] Category CHECK constraint matches AuditCategory enum
- [ ] Category NOT NULL constraint prevents null inserts

## Network isolation

Require a private API-only route to sandbox 8091. Test /v1/sandbox/healthz, unauthorized access denial and nested execution with enforced limits. Deny outbound traffic including DNS and proxy access. Hold admission if any control fails. See [egress checks](egress-smoke-rollout.md).
