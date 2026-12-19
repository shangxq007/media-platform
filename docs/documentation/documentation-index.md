# Documentation index

Classification checkpoint: 2026-09-22. The [path-level classification inventory](../architecture/governance/document-classification-inventory.tsv) assigns exactly one document class to each in-scope artifact. Classification controls navigation; old `ACTIVE` or `canonical` labels retained inside evidence do not promote it to current guidance.

## Current normative guidance

For contemporary creation planning, capability evidence and handoff, open the [project-state index](../architecture/governance/project-state/README.md).

- [Architecture entrypoint](../architecture/current/architecture-entrypoint.md): logical and deployment views, identifiers, flow and authority links.
- [Authority rules](../architecture/governance/source-of-truth/architecture-authority-model.md): implementation, approved semantics, intent and derived views.
- [Canonical semantic contracts](../architecture/governance/canonical-contracts/canonical-contract-registry.json).
- [ADR registry](../architecture/governance/adr-registry.tsv): accepted decisions, proposals and supersession.
- [Flyway policy](../database/flyway-migration-baseline.md): the only current migration policy.
- [HTTP/OpenAPI authority](../api/openapi-authority.md): REST artifact, generation and compatibility evidence.

## Current operations

Operational documents explain procedures; their exact class and source scope are in the inventory. A runbook does not establish semantic authority or prove that an environment is deployed.

- [Local runbook](../runbook-local.md).
- [Production safety](../production-safety.md).
- [Architecture verification](../architecture/maps/README.md).

## Derived artifacts

- [LikeC4 source and generation](../architecture/maps/likec4/README.md).
- [Spring Modulith generated C4](../architecture/maps/generated/README.md).
- [Validation report](../architecture/governance/validation-report-2026-09-22.md).

## Historical, superseded and archived material

[Replacement mapping](../architecture/governance/superseded-archive-mapping.tsv) records each retired guide and evidence location. [Reviews](../review/), [releases](../releases/), [archive](../archive/) and dated closeout reports are historical evidence. They are not present-day operating policy or release readiness. Original consolidated Flyway documents and the former index are preserved in [the archive manifest](../architecture/governance/preservation-manifest-2026-09-22.json).

## Creation and production

See the [creator walkthrough](../../README.md), [Chinese route](../README-ZH.md) and [build baseline](../development/canonical-baseline.md). ProductionSets stores selections in the existing version library. ProductionWorkspace uses the generated revision client. Re-export the runtime document and run `python3 scripts/api/generate-revision-types.py` after boundary changes. A new output type needs a domain pin, scoped resolution, preview and edit links, an explicit human decision, and an authorized exporter. Bind style and prompt choices to their source versions.

## Target plan disposition

These labels describe the scope below. Historical proposals do not confer permissions.

| Plan | Disposition | Current reference and remaining work |
|---|---|---|
| [asset-ecosystem-blueprint](../architecture/blueprint/asset-ecosystem-blueprint.md) | active target | [creative-source-production](../architecture/current/creative-source-production.md) Media owns representations. Additional carriers must define pin and edit semantics. |
| [asset-ingestion-blueprint](../architecture/blueprint/asset-ingestion-blueprint.md) | realized | [creative-source-production](../architecture/current/creative-source-production.md) Source upload, analysis and scoped retries exist. See source media contracts. |
| [capability-opening-blueprint](../architecture/blueprint/capability-opening-blueprint.md) | active target | [execution-architecture-principles](../architecture/current/execution-architecture-principles.md) Capability contracts remain public. New providers require registration. |
| [domain-event-outbox-blueprint](../architecture/blueprint/domain-event-outbox-blueprint.md) | active target | [current-product-execution-paths](../architecture/current/current-product-execution-paths.md) Outbox events belong to transactions. Cross-owner replay still needs individual receipts. |
| [external-channel-extension-model](../architecture/blueprint/external-channel-extension-model.md) | deferred | [architecture-entrypoint](../architecture/current/architecture-entrypoint.md) Channel publication requires independent consent and policy. |
| [module-blueprint-ai-provider](../architecture/blueprint/module-blueprint-ai-provider.md) | deferred | [ai-capability-evidence](../architecture/current/ai-capability-evidence.md) Provider availability requires real evidence. No inference in this increment. |
| [module-blueprint-artifact-storage](../architecture/blueprint/module-blueprint-artifact-storage.md) | realized | [storage-docs-reality-check](../architecture/current/storage-docs-reality-check.md) Artifact grants and downloads stay with storage and delivery owners. |
| [module-blueprint-automation-plugin](../architecture/blueprint/module-blueprint-automation-plugin.md) | deferred | [ai-operations-and-agents](../architecture/current/ai-operations-and-agents.md) No new plugin runtime. Operations remain capability mediated. |
| [module-blueprint-observability](../architecture/blueprint/module-blueprint-observability.md) | active target | [architecture-entrypoint](../architecture/current/architecture-entrypoint.md) Scoped telemetry exists. Operational coverage remains incomplete. |
| [module-blueprint-render](../architecture/blueprint/module-blueprint-render.md) | realized | [render-output-commit-current-state](../architecture/current/render-output-commit-current-state.md) Render jobs consume frozen revisions and fence artifact publication. |
| [module-blueprint-security-identity](../architecture/blueprint/module-blueprint-security-identity.md) | active target | [architecture-entrypoint](../architecture/current/architecture-entrypoint.md) Authenticated project scope is enforced. New access policy requires review. |
| [open-source-capability-extension-blueprint](../architecture/blueprint/open-source-capability-extension-blueprint.md) | deferred | [execution-architecture-principles](../architecture/current/execution-architecture-principles.md) New extension lifecycle and external integrations need separate gates. |
| [otio-render-platform-blueprint](../architecture/blueprint/otio-render-platform-blueprint.md) | active target | [storyboard-interchange](../architecture/current/storyboard-interchange.md) Interchange remains distinct from compiled rendering. Preserve future formats. |
| [platform-composition-blueprint](../architecture/blueprint/platform-composition-blueprint.md) | active target | [canonical-composition-semantics](../architecture/current/canonical-composition-semantics.md) Composition owns creative inputs. Additional styles require pinned versions. |
| [platform-coordination-blueprint](../architecture/blueprint/platform-coordination-blueprint.md) | active target | [current-product-execution-paths](../architecture/current/current-product-execution-paths.md) BriefWorkflow coordinates human decisions. Temporal runs durable tasks. |
| [reference-architecture-map](../architecture/blueprint/reference-architecture-map.md) | merged | [architecture-entrypoint](../architecture/current/architecture-entrypoint.md) Use the current architecture index for system navigation. |
| [system-blueprint](../architecture/blueprint/system-blueprint.md) | historical | [architecture-entrypoint](../architecture/current/architecture-entrypoint.md) Use current build settings and project state for counts and release evidence. |
| [timeline-git-blueprint](../architecture/blueprint/timeline-git-blueprint.md) | realized | [current-timeline-git-status](../architecture/current/current-timeline-git-status.md) Timeline revision queries own history and IDs. Articles and boards retain integer versions. |
| [timeline-git-productization-blueprint](../architecture/blueprint/timeline-git-productization-blueprint.md) | active target | [current-timeline-git-status](../architecture/current/current-timeline-git-status.md) RevisionDesk and the editor support comparison and recovery. Cross-carrier UX remains bounded. |
