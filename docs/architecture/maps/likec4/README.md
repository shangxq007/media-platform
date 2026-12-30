# LikeC4 Architecture Maps

**DSL:** LikeC4 (the original guide recorded v1.58.0)
**Source:** media-platform.likec4

---

## Source Files

| File | Purpose |
|------|---------|
| `media-platform.likec4` | Single-file LikeC4 source (model + views) |

## Defined Views

| View | Title | Description |
|------|-------|-------------|
| `systemContext` | System Context | External actors and systems |
| `deploymentBoundaries` | Deployment / Trust Boundaries | Application, isolated workers and scheduling |
| `workflowExecutionTarget` | Workflow Execution | Current foundation and remaining targets |
| `runtimeAuthority` | Runtime Authority | Registration, effect execution and usage |
| `policyAndData` | Policy / Data Authorities | Access, quota, storage, delivery and durable records |

## Local checks

From the repository root, run the [map guard](../scripts/architecture-map-drift-guard.py)
with Python 3 and PyYAML. Check the source against the
[project guide](../../current/current-module-status.md).

```bash
python3 -IB docs/architecture/maps/scripts/architecture-map-drift-guard.py
```

For DSL validation run `likec4 validate .` from this directory with an approved local
installation. Record the exact tool version and source revision when regenerating.
Keep output in a separate working directory until the views have been checked.

The tracked JSON and static site contain older snapshots with different views.
The static site includes links to external editors. Keep private diagrams local.
Use the source above for current intent.

## Authority Level

LikeC4 is the **human-curated architecture-intent model**. It is normative for
approved intent views, while source code and accepted ADR/canonical-contract
documents remain authoritative for implementation and semantic decisions. The
generated Spring Modulith C4 view is the separate as-built structural view.

Shared identifiers for logical and physical views are maintained in
`../architecture-identifiers.yaml`.

Authority precedence is defined in
`../../governance/source-of-truth/architecture-authority-model.md`.
