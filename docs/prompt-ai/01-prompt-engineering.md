# Prompt Engineering Platform

> **Flyway governance note:** The V11 persistence reference below is a target or historical design claim. The current executable inventory is V1–V9; see [the canonical Flyway policy](../database/flyway-migration-baseline.md).

> **Module:** `prompt-module`
> **Last Updated:** 2026-05-18

## Overview

The prompt engineering platform manages prompt templates with lifecycle management, versioning, variable substitution, rendering, and safety governance.

## Editing an existing template

Read `GET /api/prompts/templates/{templateId}` and keep its `X-Template-Revision` response header with the form. The corresponding MCP REST detail returns the same revision under its existing identity requirements. When displaying content, request the specific immutable version named by `currentPromptVersion`. Keep the original form and local draft separate.

Send the confirmed header on PUT and on POST to `versions`, `rollback`, `archive` or `deprecate`. A successful edit invalidates the submitted revision. Read detail again before another edit. Creation and new file imports have no prior revision. The token conveys no permissions. PUT retains the existing tag list for omitted or null tags and clears it for an empty list. Omitted description and category become null.

Missing or malformed headers return 400 for authorized callers. A stale edit returns 409 with problem title `PROMPT-409-002`. Preserve the draft, read the current representation, compare it with the original and proposed change, and obtain explicit confirmation before resubmitting. A further edit can cause another conflict. Other conflicts such as name collisions require their own resolution. Stop on denial or missing resources. After an uncertain response check committed detail and history before making any new decision. Legacy clients must upgrade before editing. Never fill a missing precondition or retry a write automatically.

## Architecture

```mermaid
graph TB
    subgraph API["API Layer"]
        PC["PromptController"]
    end

    subgraph App["Application Layer"]
        PS["PromptService"]
        PRS["PromptRenderingService"]
        PSS["PromptSafetyService"]
    end

    subgraph Domain["Domain Layer"]
        PT["PromptTemplate"]
        PE["PromptExecution"]
    end

    PC --> PS
    PS --> PRS
    PS --> PSS
    PRS --> PT
    PSS --> PT
    PS --> PE
```

## Template Model

```java
public record PromptTemplate(
    String id,
    String tenantId,
    String name,
    String description,
    String content,
    List<String> variables,
    int version,
    String status,
    String createdBy,
    Instant createdAt,
    Instant updatedAt
) {}
```

## Variable Substitution

Templates use `{{variable}}` syntax:

```
Create a {{duration}} second video about {{topic}} in {{style}} style.
```

## Template Lifecycle

```mermaid
stateDiagram-v2
    [*] --> DRAFT: create
    DRAFT --> ACTIVE: publish
    ACTIVE --> ARCHIVED: archive
    DRAFT --> ARCHIVED: delete
    ARCHIVED --> [*]
```

## Safety Governance

| Check | Description |
|-------|-------------|
| Content safety | Scans for harmful content |
| Variable validation | Ensures all variables are declared |
| Output validation | Validates rendered output |
| Risk level | Assigns risk level to execution |

## REST API

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/v1/prompts` | List templates |
| POST | `/api/v1/prompts` | Create template |
| GET | `/api/v1/prompts/{id}` | Get template |
| PUT | `/api/v1/prompts/{id}` | Update template |
| DELETE | `/api/v1/prompts/{id}` | Delete template |
| POST | `/api/v1/prompts/{id}/render` | Render template |
| POST | `/api/v1/prompts/{id}/execute` | Execute template |

## 🔧 In-Memory Storage

Prompt templates are stored in `ConcurrentHashMap`. Data is lost on restart. Database persistence is planned (V11 migration adds tables).
