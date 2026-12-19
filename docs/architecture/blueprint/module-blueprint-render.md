---
status: blueprint
last_verified: 2026-06-22
scope: all
truth_level: target
owner: platform
---

# Module Blueprint: Render Pipeline

Render jobs consume frozen revisions and fence artifact publication. See the [current contract](../current/render-output-commit-current-state.md).

The formal submission pins the timeline revision and extent. Completion requires a fenced output. Recover a submission using its original key and check its delivery separately.

The detailed design is retained in Git history. Follow the linked owner for current operations.
