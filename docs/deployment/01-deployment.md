# Deployment Guide

> **Current guidance**  Application processes validate migration history. Use the migration baseline for supported upgrades. [Developer guide](../architecture/current/current-module-status.md) · [Migrations and recovery](../database/flyway-migration-baseline.md)

> **Module:** `platform-app`, `frontend/`, infrastructure
> **Last Updated:** 2026-05-18

## Docker Deployment

Use the [local service matrix](../../DEPLOY.md) for required inputs, dedicated migration, fixed ports and persistent storage. Follow the [development baseline](../development/canonical-baseline.md#private-startup-and-recovery) for a private startup and the [local troubleshooting guide](../runbook-local-docker.md) for probes.

## Production Checklist

See `10-deployment-ops/02-deployment-checklist.md` for full production deployment checklist.

## Render Execution Modes

| Mode | Configuration | Use Case |
|------|--------------|----------|
| Local | `render.execution.mode=local` | Dev, test |
| Temporal | `render.execution.mode=temporal` | Production |

## Temporal Server (Production)

```yaml
# docker-compose.temporal.yml
services:
  temporal:
    image: temporalio/auto-setup:1.24
    ports:
      - "7233:7233"
      - "8233:8233"
```

## Health Checks

Use the local probes above and inspect readiness before sending authenticated requests.

## Database Migration

Run the dedicated migration entry before starting API and Worker processes. They validate the installed schema with their own roles.

At the current checkpoint the repository contains exactly V1 through V9. The
authoritative filenames, checksum guard, release procedure, and rollback
limitations are maintained in the [current Flyway policy](../database/flyway-migration-baseline.md).
Older V10+ descriptions in historical deployment notes are not part of the
current inventory.
