# Fixed runtime execution host

This host executes existing `RuntimeExecutionBundle` commands. It does not accept a Timeline,
choose a provider, assign jobs, register workers, or accept a callback that changes task state.
The former independent worker/job registries and unconsumed Render dispatcher are retired.

Start the renderer with a fresh process identity, the enrolled node and physical host, a dedicated
credential and a trusted HTTPS certificate on port 8090. The standalone renderer does not poll
Temporal. The dedicated media WORKER creates its own native queue and calls
`HttpWorkerRuntimeCommandExecutor.pair` with the enrolled identity and approved plugin binding
before it registers. See [installation and replacement](../deployment/DEPLOY.md).

A TLS request to `POST /api/remote-worker/pair` authenticates the client and verifies the installed
binding. The renderer accepts one client nonce for its lifetime and returns its own process
identity. Before refreshing registration the Worker calls `POST /api/remote-worker/pair/check`.
This check can only verify the original pair. A failed check blocks new local admission for
this binding until the same pair is verified again. Replace both processes after a restart.

The transport sends `RemoteWorkerInvocation` encoded with `WorkerInvocationCodec` to
`POST /api/remote-worker/executions`. Execution and cancellation require `X-Worker-Api-Key`,
`X-Worker-Runtime-Id`, `X-Worker-Host`, `X-Worker-Pair` and the renderer's `X-Worker-Incarnation`.
Keep credentials and pairing values out of logs. Verify the response identity and
`X-Execution-Context`. The existing orchestrator owns Artifact commit and completion fencing.

Input handles must already be materialized on the target under its configured root by the existing
materialization/deployment setup. This API does not implement file transfer or accept storage URLs.
It verifies input scope, length and content digest; it does not manufacture Artifact identity.
Per-execution scratch is separate from these inputs and retired when the output is closed.

`POST /api/remote-worker/executions/cancel` accepts the exact existing `RuntimeExecutionContext`.
It only signals that context's local sandbox cancellation handle. Acknowledgement is not canonical
task cancellation. Attempt/generation ownership, replay decisions and late completion fencing stay
on the platform; the worker retains no completed-job authority. Transport uncertainty remains an
unknown execution outcome, never an inferred success or confirmed process cancellation.

Deployment must supply runtime id, incarnation id, lifecycle kind, physical host id for a local
runtime, plugin directory, materialization root, API key, and one
`app.remote-worker.executables.<pluginId>` path per installed plugin. The same PF4J host validates
contributions. Advertisement is installed-support candidate evidence only; central eligibility and
assignment checks remain mandatory. There are no new provider or scheduling policies in this change.
