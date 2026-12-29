# End-to-end render verification

Use the [supported verification entry](dev/verify.md) with the approved isolated services and private inputs.
Check the selected scope before execution. Database-only checks and mock providers cannot establish delivery.

For a real render use an authenticated ordinary member, an authorized project and a saved revision.
Submit once with the original idempotency key. Extract the job identity from that same response.
On a lost or malformed response, reconcile the original key and revision before any retry.
Treat HTTP errors, missing identities, cancellation, timeout and failed jobs as unsuccessful.

Require a terminal success, one accepted Artifact for the pinned revision, authenticated private retrieval,
full decode, expected picture and audio, and a single settlement. Preserve the original failure and retry evidence.
The former mock smoke and agent shell clients have been retired.
