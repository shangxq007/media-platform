# Generate offline cut suggestions

This is an offline generator for the editor's **Review cut suggestions** panel. It does not initiate any network calls, request access, preview an operation, or change the project.

Use these two JSON responses from ordinary authorized reads of the same project and immutable revision. Keep the response files intact.

| File | GET path |
| --- | --- |
| `revision.json` | `/api/timeline-git/products/{project}/revisions/{revision}` |
| `snapshot.json` | `/api/render/projects/{project}/timeline/revisions/{revision}/snapshot` |

Copy `shot-labels.example.json`. Set its project ID, base revision ID, and base content hash to the response's `productId`, `revisionId`, and `timelineContentHash`. Label video clips by track and clip ID using `INTERVIEW`, `GARDEN_WIDE`, `CHAPTER_OPENING`, or `OTHER`. The generator reads exact subtitle bounds and adjacent video cuts from the snapshot rather than from the label file. It verifies the snapshot revision ID and checks the SHA-256 of the original canonical bytes against the pin. The authenticated API still owns all authorization and acceptance.

Run from `frontend` after installing its dependencies. Use new files for both outputs.

```bash
npm run --silent build:cut-suggestions -- --outfile=/tmp/generate-cut-suggestions.mjs
node /tmp/generate-cut-suggestions.mjs revision.json snapshot.json shot-labels.json suggestions.json report.json
```

Both output names must be unused. If a handled creation or write fails, the CLI removes only files it reserved for that run and does not change existing files. Move a conflicting output aside before retrying.

In the editor, open **Review cut suggestions**. Use the shot label draft to select a video clip by track and clip ID and assign a label. Clearing removes the observation, while OTHER is an explicit label. Select **Generate cut suggestions** to use the draft. **Download shot labels** saves the draft, and **Import shot labels** loads a file pinned to the same project, revision, and content hash. You can also choose a pinned file and generate directly. The editor verifies the exact saved snapshot bytes against the authoritative revision digest before generating. If verification fails, use **Reload saved snapshot**. The editor will not offer suggestion downloads or a suggestion Preview until the saved snapshot verifies. Download the complete packet and decision report to compare with the offline output or revisit them later.

For CLI output, paste `suggestions.json` in **Review cut suggestions** on the same project and revision. Locate and preview each suggestion before accepting or skipping it. If HEAD moves, export the new revision and check the labels before regenerating.

A shot vocabulary only names labels. It does not select a transition policy. With no selected policy, the CLI and the editor emit an empty suggestion packet and the report records `"policy": null`. Existing transitions remain untouched.

To select a policy in the editor, open **Editorial vocabulary and transition rules**, paste a versioned policy object into **Transition policy JSON**, and click **Use transition policy**. **Clear transition policy** retires the previous suggestions and their Preview. On the CLI, pass the same object as an optional sixth argument after `report.json`. The enclosing template is not a policy file. Extract its `transitionPolicy` object or use a standalone policy such as [direct-cut-emphasis.v1.json](../../docs/examples/editorial-policies/direct-cut-emphasis.v1.json).

When explicitly selected, the versioned sample policy in `garden-cuts.v1.json` keeps an existing transition. At a hard cut, it suggests a half-second dissolve for an interview into a garden wide shot, and a smooth downward push of 25/24 s into a chapter opening. Unlabeled or unmatched cuts stay hard. A cue that starts before and ends after a candidate cut keeps that cut hard so a transition doesn't compete with the ongoing subtitle. A cue ending exactly at the cut does not block it. A candidate whose incoming clip is shorter than the proposed duration also stays hard. The generation report lists every eligible cut in exact time order, with track and clip IDs breaking ties. The normal Preview operation validates source handles and the complete edit.
