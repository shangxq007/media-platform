# Project shot deliveries

Use the project editor’s **Shot placement** selector to choose a registered picture and request a production pass. Reopen the project and choose the delivery to inspect its picture, placement, requested revision and source pins. Preview and Confirm use the project’s existing Batch v2 endpoint.

An authenticated HTTP client lists the same deliveries with `GET /api/tenants/{tenantId}/projects/{projectId}/shot-deliveries`. POST to that collection with an `Idempotency-Key` and a JSON body containing `baseRevisionId`, `baseContentHash`, `placementId` and `pass`. The collection returns the supported pass names and the project deliveries. The service resolves the shot intent and previous pin from that immutable revision. Read the collection again to retrieve the completed run’s proposed pin.

For a completed delivery, build one `timeline.clip.shot-rendition.replace` step. Use `request.placementId` as its clip target. Supply `request.shotVersion`, the three `from*` fields from `request.previous`, the three destination fields from `proposed`, and the returned `runId` as `deliveryRunId`. Submit a new batch ID for Preview. A stale base requires review against the new HEAD. Each caller must use the digest returned for its own reviewed batch. Revision history retains the run ID and both pins. The picture delivery is the producing run’s `picture` step.

## Worker entry points

Workflow admission persists a single production plan and its outbox intent. The process worker runs the existing workflow interpreter on the shot-delivery queue. Launch it with the application Boot jar, Temporal endpoint and namespace, and the worker datasource credentials. The JVM entry is `java -Dloader.main=com.example.platform.runtime.shot.ShotWorkflowWorker -cp <platform-app.jar> org.springframework.boot.loader.launch.PropertiesLauncher`.

The picture activity adapter requires Python, the Temporal SDK and curl. Start it with `python scripts/workflows/shot_picture_worker.py --temporal <address> --namespace <namespace> --api <project-api-origin> --token-file <project-credential-file> --producer <executable>`. The local executable receives an admitted shot request JSON path and an output MP4 path. It must produce repeatable bytes for the same input. The adapter validates the accepted digest, stream and shot identity after uploading to the regular source-media endpoint. Its per-run upload key survives activity retries. The review package includes a reproducible producer and its input scene.
