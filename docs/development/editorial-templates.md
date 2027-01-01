# Editorial templates

The editor opens a neutral template panel on a verified saved revision. It
works without a template installed. The sample definitions under
`modules/editing/operation-module/src/main/resources/editorial-templates` are data. A user can
load other definitions with the same schema without rebuilding the application.

The authenticated read-only endpoint is
`POST /api/render/projects/{projectId}/timeline/revisions/{revisionId}/editorial-template-plan`.
Its request has the exact `baseContentHash`, a versioned `template` and optional
`choices` keyed by role. A choice has a track and clip ID. Omit `bindings` to
use the saved labels, optionally requiring a particular `savedLabelVersion`.
Supply explicit `bindings` with role, track and clip IDs to work without them.
The vocabulary definition is part of the template and the label document. A
saved label document must resolve against the same vocabulary and revision.

The source-reel recipe selects candidates using verified source coverage.
A slot can keep its full range or fit the target after reserving minimum and
full durations for the later slots. The media requirement and authored sound
route are independent. A saved clip can require embedded audio coverage even
if the template does not route that audio. A shortfall is shown with its
exact duration and has no executable proposal.

The existing-cut recipe resolves role bindings to adjacent saved clips and
does not assemble a new source reel. Versioned transition rules choose
proposals. Existing transitions are retained, active crossing subtitles
retain a hard cut, and Preview still checks whether the transition can be
performed with the actual source handles. Proposals can be selected separately.

The returned ordered Operations are the same Batch v2 transport used by
Preview and Confirm. Use the exact revision, content hash, and saved label
version in the Plan basis. Preview does not apply changes. Use its digest
with the same batch when confirming. The existing Operation and Timeline
services own authorization, validation, idempotency and commits.

The CLI and workflows can use the same Plan endpoint with ordinary project
authentication. From `frontend` run
`npm run plan:editorial-template -- API_ORIGIN PROJECT REVISION REQUEST.json`
with the scoped bearer token supplied through `MEDIA_PLATFORM_EDITORIAL_TOKEN`.
The CLI only returns the Plan and does not call Apply. Existing offline cut
suggestion review can consume a versioned transition policy file as its
optional sixth argument.

Saved label writes use `platform.shot-labels.v2` with an explicit vocabulary.
V4 allows the new envelope in the existing editorial table without changing
canonical snapshots, historical label rows or their versions. A historical
V3 array is interpreted using its original versioned vocabulary data.

### Confirming reviewed proposals

The editor uses the same Batch v2 basis for the Locate and shared-batch
paths. Selected operations may carry `proposalBasis` entries indexed in
the exact batch order. An independently authored operation such as a split
has no entry. Each generated rule cites the normalized versioned policy.
A planned template cites the server Plan's template ID, version and digest
and, when present, the policy. A reviewed saved label set cites the version
on the pinned base revision. Draft and imported observations cite the
SHA-256 of the normalized shot-label document used to generate the
suggestion. A standalone imported suggestion packet is marked as such and
references the imported JSON bytes without claiming saved label evidence.

The command checks the relationship between each saved basis and
`expectedShotLabelVersion`, then includes the basis in the Preview digest.
Changing a basis or dropping it after Preview requires a new Preview.
Confirm submits the exact reviewed payload. Exact receipt replay does not
re-evaluate a later saved-label version. A manual edit has ordinary HEAD
preconditions and does not claim a saved label guard.

For an applied proposal, follow the receipt's `newRevisionId` to the
authenticated revision detail and match `operationProvenance.batchId`
and `batchDigest` with the receipt. Its indexed steps show which operations
used evidence. This is the committed revision audit summary, not a second
Timeline representation. Policy or observation digests are caller-declared
evidence identifiers bound to the reviewed command, not independent
authorization or provider attestation. The saved-label fence is enforced by
the canonical writer. Earlier request/digest and historical receipt formats
remain readable. A semantic no-op does not create revision provenance.

### Detected-split frame references

Standalone and shared-batch detected splits use the same
`cut-frame-pair.v1` reference, built from the frame pair visible after any
nudge. The corresponding split operation has a zero-based `stepIndex` and
`source: DETECTED_SPLIT`, `labelOrigin: NOT_APPLICABLE`. A manual split
does not claim this basis.

`observationDigest` is the lowercase SHA-256 of the following field values
from `framePair`, encoded in UTF-8 with one LF after each value, including
the last. Object property order is immaterial.

```text
format
artifactId
contentDigest
streamId
sourceStart
sourceEnd
playbackOrigin
timeBase
boundaryPts
beforePts
afterPts
```

Native PTS are signed decimal integer strings and times are reduced
`numerator/denominator` strings with a positive denominator, no leading
zeros or plus sign, and `0/1` for a zero rational. To recover a
source-relative presentation time, multiply its native PTS by `timeBase`
and subtract `playbackOrigin`. Before and after follow Timeline playback
order, so the boundary is the after PTS in forward playback and the before
PTS in reverse. The source trim is a half-open interval. Operation IDs,
revision IDs, batch IDs, and PNG bytes are not part of this reference.

The server verifies the structured reference against its digest and checks
that the addressed operation splits the pinned video stream and trim. On
first Preview it also compares the recorded source-relative boundary with
the exact trim boundary produced by planning the split on that step's
current clip. The split planner accounts for placement, trim, playback
rate and direction. A mismatch rejects the whole batch at that operation
index without issuing a Preview digest. A manually authored split still
uses the ordinary split preconditions.

The observation digest and operation index are bound by the Batch v2
Preview digest and remain readable in the revision's operation provenance. The coordinates
do not attest that PNGs were viewed or independently re-decode the media.
Images remain media evidence, not command provenance or canonical
Timeline content.

### Source coverage for fitted shots

`KEEP_FULL` requires coverage across the saved source interval.
`FIT_TARGET` checks the minimum retained prefix when evaluating candidates
and checks the exact allocated source interval before offering operations.
A gap confined to an unused suffix does not disqualify the shot. If the
allocated interval still crosses a required-stream gap, the plan retains
the proposed windows for diagnosis and returns no operations. The planner
does not shorten the chosen target to dodge the gap or disable a requested
audio route. Independent edit validation and render binding still enforce
their own actual source windows.

If an automatic fitted choice fails at its allocated interval, that choice
is excluded and the next ranked choice is tried. Each attempt reallocates
the complete set of windows and checks every resulting fitted interval.
Explicit choices are never substituted. Where multiple fitted alternatives
remain eligible, `REQUIRE_CHOICE` still withholds operations pending a
choice.
