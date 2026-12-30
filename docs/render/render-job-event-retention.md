# RenderJob Event Retention

> **历史记录**　旧的定期清理与预演没有生效入口。不要按下面的期限、状态或批次删除历史事件。 请参阅[当前开发导航](../architecture/current/current-module-status.md)。本文不授予数据清理权限。

**Date:** 2026-07-09
**Status:** COMPLETE
**Authority:** RENDER-JOB-EVENT-RETENTION.0

---

## Retention Policy

| Setting | Default | Description |
|---------|---------|-------------|
| `render.job.events.retention.enabled` | `false` | Enable cleanup |
| `render.job.events.retention.max-age` | `30d` | Max event age |
| `render.job.events.retention.batch-size` | `1000` | Batch size |
| `render.job.events.retention.dry-run` | `true` | Dry-run mode |

---

## Cleanup Eligibility

| Condition | Eligible |
|-----------|----------|
| event_time < cutoff | ✅ |
| Job not EXECUTING | ✅ |
| Recent events | ❌ |
| Active EXECUTING job events | ❌ |

---

## Implementation

| Component | Status |
|-----------|--------|
| RenderJobLifecycleEventRepository.countEventsOlderThan | ✅ |
| RenderJobLifecycleEventRepository.findOldestEventTime | ✅ |
| RenderJobLifecycleEventRepository.deleteEventsOlderThan | ✅ |
| RenderJobLifecycleEventRetentionService | ✅ |

---

## Safety Rules

| Rule | Status |
|------|--------|
| Bounded batch deletes | ✅ |
| Active EXECUTING events protected | ✅ |
| Recent events protected | ✅ |
| Dry-run supported | ✅ |
| RenderJob state not mutated | ✅ |

---

## Status

- RENDER-JOB-EVENT-RETENTION.0: COMPLETE
- Retention service: IMPLEMENTED
- Cleanup: BATCH + BOUNDED
