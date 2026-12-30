# Cost Control

> **Module:** `billing-module`

## Overview

Check entitlement and quota at admission. Trace operational estimates, budget checks and reservations in the billing module. A cost estimate does not grant access. See the [usage model](07-billing-models.md) for the observation and reconciliation paths.

## Cost Estimation

The `CostEstimationService` estimates render job costs based on:

- **Provider cost profiles** (6 providers): javacv, ofx, gpac, mlt, gstreamer, remote-javacv
- **Preset multipliers**: e.g. `default_1080p` = 1.0x, `4k_2160p` = 3.5x, `preview_720p` = 0.3x
- **Compute cost**: `hours * cpuCostPerHour * multiplier` (or `gpuCostPerHour` for GPU)
- **Storage cost**: `storageCostPerGbMonth * 0.001 * multiplier`
- **API call cost**: fixed per-provider fee

Default provider profiles:

| Provider | CPU/hr | GPU/hr | Storage/GB/mo | API Call |
|----------|--------|--------|---------------|----------|
| javacv | $0.05 | $0.00 | $0.02 | $0.08 |
| ofx | $0.08 | $0.00 | $0.02 | $0.08 |
| gpac | $0.03 | $0.00 | $0.02 | $0.12 |
| mlt | $0.04 | $0.00 | $0.02 | $0.08 |
| gstreamer | $0.04 | $0.00 | $0.02 | $0.08 |
| remote-javacv | $0.06 | $0.25 | $0.02 | $0.08 |

## Budget Guard

The `BudgetGuardService` manages per-tenant cost budgets:

```java
public record BudgetCheckResult(
    boolean allowed,
    boolean warning,
    double currentSpend,
    double budgetLimit,
    double remainingBudget,
    String message
) {}
```

Budget states:
- **No budget configured** → allow (no limits)
- **Under soft limit (80%)** → allow
- **Over soft limit** → allow with warning
- **Hard limit exceeded** → deny

## Cost Reservation

[CostReservationService](../../billing-module/src/main/java/com/example/platform/billing/app/CostReservationService.java) indexes reservations by render job ID. Trace creation, finalization with actual cost and release using the same job. The service stores its index in memory. Verify durable quota receipts at [QuotaUsageAuthority](../../entitlement-module/src/main/java/com/example/platform/entitlement/app/QuotaUsageAuthority.java) before deciding how to recover interrupted work.

## Usage Metering

The `UsageMeteringService` records usage with idempotency support:
- Duplicate `idempotencyKey` → returns existing record (no double-counting)
- Per-tenant and per-meter queries
- Active meter registry

## Anomaly Detection Rules

| Rule ID | Type | Severity | Description |
|---------|------|----------|-------------|
| CST-001 | COST_ANOMALY | HIGH | Cost > 2x estimated |
| SLA-001 | SLA_BREACH | CRITICAL | Exceeded SLA time |
| RJB-001 | MISSING_FIELD | HIGH | Completed without artifact |
| RJB-002 | INVALID_STATE | MEDIUM | Stuck > 30min |
| RJB-003 | DUPLICATE | LOW | Same project+profile+timeline |
| PMT-001 | SENSITIVE_DATA | CRITICAL | Sensitive data in record |
| PMT-002 | OUTPUT_MISMATCH | HIGH | Output format mismatch |
| PMT-003 | LOGIC_CONFLICT | HIGH | Risk level escalated |

## Graduated Mitigation

| Severity | Action |
|----------|--------|
| CRITICAL | Block + Sentry alert |
| HIGH | Warn + require confirmation |
| MEDIUM | Log warning |
| LOW | Log info |
