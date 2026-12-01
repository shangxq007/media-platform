# Cut decision evidence

Choose **Inspect decision** next to a generated cut. The detail shows the
track, clip pair, exact cut time, two labels actually used, and the rule
outcome. The evidence applies to the verified saved timeline revision that
the generator read. Saved label inputs include the version used. Local
changes and imported shot labels are identified separately, and a clear is
an unlabeled shot rather than a fallback to the previous saved value.

The decision report is still the output of the same editor and CLI policy.
The UI joins any crossing cue in that report back to the same canonical
snapshot to show the cue text and exact interval. A cue ending at the cut is
not a crossing. A separate cut, including another cut at the same time, has
its own decision and evidence.

The outgoing and incoming representative frames use the same pinned,
read-only shot-frame path as the label editor. Their displayed timestamps are
source presentation timestamps, not cut times. A legacy frame remains
browse-only. An unavailable or mismatched frame does not hide the reasons,
labels, or subtitle evidence. Inspecting does not invoke a model or write
labels or timeline edits.

Selecting another decision or changing the suggestion dropdown retires the
previous frame reads and located proposal. Both controls resolve generated
proposals using the suggestion ID in the current report. Clearing the
dropdown or loading a standalone packet clears the old evidence.
**Locate cut** uses the existing preview and acceptance flow for
the selected suggestion. Choosing a hard-cut decision offers no proposal.
Preview and Cancel do not write. Only effective acceptance applies the
existing canonical operation, with the existing retry and Undo behavior.
