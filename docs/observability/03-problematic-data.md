# Problematic Data Handling

> **Flyway governance note:** The V12 reference below is a target or historical design claim, not a current migration. The current executable inventory is V1–V9; see [the canonical Flyway policy](../database/flyway-migration-baseline.md).

> **Module:** `audit-compliance-module`
> **Last Updated:** 2026-05-18

## Overview

Audit records detection and marks each finding for human review. Only the responsible domain can confirm a repair or quarantine. A detection cannot authorize retries, worker reassignment, deletion or accounting changes. Historical status values are retained for reading.

## Detection Rules

### RenderJob Rules

| Rule ID | Type | Severity | Auto-Fix | Description |
|---------|------|----------|----------|-------------|
| RJB-001 | MISSING_FIELD | HIGH | No | Completed without output artifact |
| RJB-002 | INVALID_STATE | MEDIUM | No | Stuck in non-terminal state >30min |
| RJB-003 | DUPLICATE | LOW | No | Same project+profile+timeline |
| SLA-001 | SLA_BREACH | CRITICAL | No | Exceeded SLA time limit |
| CST-001 | COST_ANOMALY | HIGH | No | Cost > 2x estimated |

### PromptExecution Rules

| Rule ID | Type | Severity | Auto-Fix | Description |
|---------|------|----------|----------|-------------|
| PMT-001 | MISSING_FIELD | CRITICAL | No | Sensitive data in execution record |
| PMT-002 | OUTPUT_MISMATCH | HIGH | No | Output doesn't match expected format |
| PMT-003 | LOGIC_CONFLICT | HIGH | No | Risk level escalated post-execution |

### Provider/Worker Rules

| Rule ID | Type | Severity | Auto-Fix | Description |
|---------|------|----------|----------|-------------|
| PRV-001 | ERROR_RATE_SPIKE | HIGH | No | Error rate > 20% |
| WRK-001 | PERFORMANCE_ANOMALY | MEDIUM | No | Stale heartbeat > 5min |
