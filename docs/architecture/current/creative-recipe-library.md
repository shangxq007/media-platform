# Versioned creative recipes

A project can capture settings from one to eight explicitly named picture placements on a saved revision. Each immutable version contains ordered registered operation IDs, versions, portable parameters, slot types and authored durations. The source revision and author remain with the owning project. Each destination supplies its own placements and pinned media. The timeline persists the resulting ordinary properties and curves. The library has no role in playback or rendering after adoption.

## Authenticated HTTP contract

All routes below are relative to `/api/tenants/{tenantId}/projects/{projectId}`. The ambient authenticated tenant must match the route. Project read permits discovery and preview. Project write permits library management on the owner, and adoption on the destination. A grant gives the destination access to that recipe’s explicit active versions. Grant creation also requires read access to the named destination. Revocation requires owner write. A project grant conveys no access to source media.

| Method and resource | Request and result |
|---|---|
| GET `creative-recipes` | Lists every owned version (including archived versions) and each active, explicitly shared version. Empty projects return an empty array. |
| GET `creative-recipes/capabilities` | Registered picture editing definitions, versions, parameter domains, units, slot and clock. |
| POST `timeline-operations/batch/v2/discover` | Accepts the exact existing Batch v2 request. Runs the same authenticated ordered Preview as `/preview`. A step failure can carry a zero-based index, operation, placement and recovery. Formal delivery feasibility is checked separately by the revision-pinned render service. |
| POST `creative-recipes` | Supply name, source revision ID and content hash, expectedVersion 0, and ordered slots with name (`slot`), clipId and edits. Returns the newly created immutable version. |
| POST `creative-recipes/{id}/versions` | Same capture with the current expectedVersion. Concurrent publication or archive gives a conflict. Names and settings belong to individual versions. |
| PUT or DELETE `creative-recipes/{id}/grants/{destination}` | Grant or revoke project use. Both are idempotent. |
| POST `creative-recipes/{id}/archive?expectedVersion=N` | Archive all versions after verifying the current version. New previews and first confirmations are rejected. Existing adopted timeline content and completed command receipts remain readable. The same destination editor may retry the exact confirmation after archival while their project permission and (for cross-project use) grant remain valid. Revocation denies subsequent recipe-route recovery. The destination revision history remains governed by destination project access. |
| POST `creative-recipes/{id}/versions/{version}/preview` | Supply batchId, refId (`main`), baseRevisionId, baseContentHash, recipe contentDigest and ordered bindings. Each binds slot, clipId, artifactId, contentDigest and streamId. Returns the immutable version, resolved placement times, ordered operations, candidate snapshot and digest. |
| POST `creative-recipes/{id}/versions/{version}/apply` | Send the same body and a quoted Preview digest in `If-Match`. The server re-resolves the exact version, grants and local bindings in the same transaction as canonical batch commit. An effective first write returns 201. An exact authorized retry or no-op returns 200. |

Publish uses compare-and-set on the lineage. Apply, publication, grant changes and archive serialize on that same lineage. A newer published version coexists with a reviewed earlier version. A stale editing head, changed plan, missing dependency or revoked permission invalidates a first submission. Retry with the same actor, route, version, bindings, batch ID and quoted Preview digest after response loss. Archival and first Apply serialize on the lineage. After archival, confirmation only reads an existing completed command and verifies its full immutable fingerprint. A replay returns its original revision even when HEAD has advanced; the editor reads the current head independently. The revision detail exposes the recipe identity, version, content and binding digests alongside the ordered primitive receipt. A fresh editor can recover Undo from the accepted revision and verified current head.

## Geometry, binding and clock

Slots bind distinct verified upright, square-pixel video placements or supported still images. Media never travels with the definition. Place the destination media on the timeline before binding. The reviewed source settings are independent of project IDs, source clip IDs, provider identity and filesystem location.

Per placement the admissible order is pivoted transform, static picture layer, then picture channels, with each primitive used at most once. Each operation reads the evolving candidate. Static transform replaces the full spatial transform. A captured layer applies its blend and any authored source mask. An omitted mask preserves the existing mask. Channels replace matching property values and interpolation at their exact local keys. Other properties and placements survive. A binding that would drop an existing key or place a key outside the half-open destination duration fails. The offset is zero on the destination-local clock. There is no implicit time scaling or frame quantization.

Transform positions use composition micros, crop and pivot use source-relative micros, and angles use microdegrees. Masks and feather use source space before placement transforms. Editing and formal output have separate validation paths. Use the catalog and a joint preview for actual applicability.

The saved version is declarative. The editor and an independent client use the same project service and batch path. Historical editorial-template import and examples remain accessible through explicit selection. A newly opened creative library has no preselected theme.
