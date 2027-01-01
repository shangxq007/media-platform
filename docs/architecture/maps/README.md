# Architecture Maps

Use the [twelve business groups](../current/current-module-status.md) to trace a user action.
The [direct dependency table](../03-module-architecture.md) follows Gradle identities.
Resolve physical directories through [settings](../../../settings.gradle.kts) when opening source files.
Notification and delivery share one build project. Font processing and rendering share another.
Keep the package boundaries visible in the Spring Modulith views.

**Status:** ACTIVE
**Authority:** ARCH-MAP.0 / ADR-027

---

## Dual-Track Model

| Track | Tool | Role | Editing |
|-------|------|------|---------|
| AS-BUILT STRUCTURE | Spring Modulith generated C4 | What Spring modules exist, named interfaces, module dependencies, actual built structure | **GENERATED — DO NOT EDIT** |
| ARCHITECTURE INTENT | LikeC4 | Semantic / deployment / trust views, runtime authorities, durable orchestration, target boundaries | HUMAN CURATED |

Neither replaces: ADRs, architecture contracts, or source code.

### Spring Modulith Generated C4 (AS-BUILT)

- Source: `ApplicationModules.of(PlatformApplication.class)` — same authority `ModularityTest` verifies
- Output: `docs/architecture/maps/generated/modulith/` (PlantUML C4 component view + per-module diagrams)
- Regeneration: `./gradlew :platform-app:test --tests ModulithDocumentationGenerationTest`
- Deterministic: no DB, no Docker, no network, no app startup side effects
- **GENERATED — DO NOT EDIT.** Hand edits are overwritten on regeneration.
- It is an AS-BUILT STRUCTURAL VIEW — NOT a business-architecture authority.

### LikeC4 (ARCHITECTURE INTENT)

- Source: `docs/architecture/maps/likec4/media-platform.likec4`
- LikeC4 expresses what Spring cannot: actors, external systems, deployment units,
  trust boundaries, runtime authorities, durable orchestration, effect execution,
  control-plane relationships, major data authorities, target semantic boundaries.
- CURRENT vs TARGET vs DEFERRED is distinguished in element descriptions.
- LikeC4 is **NOT a manual copy of the Spring module graph** and does not mirror
  bean-level structure (services/repositories/validators/DTOs) unless the element
  is itself an architecture authority or boundary.

## Change Procedure

### Structural code change (module / NamedInterface / dependency)

```text
code
→ Modulith verification (ModularityTest)
→ regenerate generated C4
→ drift check
```

### Semantic architecture change (ADR / contract)

```text
ADR/contract
→ LikeC4 update
→ drift check
```

## PR Requirement

Any change touching: module, NamedInterface, deployment unit, runtime authority,
trust boundary, or major data authority MUST trigger an architecture-map relevance
check (regenerate as-built C4 + review LikeC4).

Ordinary changes (method, DTO field, repository implementation, minor service) do
NOT require LikeC4 updates.

## Drift Guard

The [map guard](scripts/architecture-map-drift-guard.py) compares the literal Gradle
includes with the [twelve business groups](../current/current-module-status.md).
Each default source project has one primary home. The guard rejects retired
provider projects in settings and the deployment map. The project count has no pass threshold.

It checks the three deployment declarations and their view, selected retired
names, the direct Artifact dependency on Storage, authority markers and the
Workflow path through Temporal to PluginRuntime. It also checks retired decisions
and the two existing validation projects in the project state.

The checks use the current repository syntax. Resolve the actual Gradle graph
separately. [LikeC4 syntax validation](likec4/README.md#local-checks) and
Spring Modulith regeneration are separate operations.

## Authority Level

LikeC4 is the **human-curated architecture-intent model**. It is authoritative
for the approved intent views it owns, while source code/executable contracts
remain authoritative for implemented behaviour and ADRs/canonical contracts
remain authoritative for semantic decisions. Spring Modulith output is the
separate generated as-built module view.

See [Architecture Authority Model](../governance/source-of-truth/architecture-authority-model.md)
for the conflict precedence and non-authoritative derived tools.

LikeC4 diagrams must not invent components not present in docs/code.
