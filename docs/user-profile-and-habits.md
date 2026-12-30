# User Profile & Habits

[HTTP endpoints](user-analytics-api.md) · [Developer guide](architecture/current/current-module-status.md#11-审计可观测性与分析)

## Overview

The optional analytics module records member events and derives profiles, habits and
segment snapshots. Start with the [controller](../user-analytics-module/src/main/java/com/example/platform/analytics/api/AnalyticsController.java)
to check the authenticated tenant, the member who submitted the event and the privilege
required to read the result.

## Privacy Principles

- Submit events only for your own authenticated membership. A user name, a tenant hint
  or an API key cannot substitute for this identity.
- Reading another user's profile or habits and accessing a tenant-wide list require
  platform administration in the current tenant.
- [BehaviorEventService](../user-analytics-module/src/main/java/com/example/platform/analytics/app/BehaviorEventService.java)
  filters known sensitive metadata keys. It cannot identify arbitrary sensitive values.
  Keep secrets, personal contact details and private locations out of the event.

## Architecture

```
┌─────────────────────┐
│  AnalyticsController │  ← REST API (tenant-scoped)
└─────────┬───────────┘
          │
    ┌─────▼─────┐     ┌──────────────────┐
    │ Behavior   │────▶│ UserBehaviorEvent │  ← Event store (in-memory / DB)
    │ EventSvc   │     │ Repository       │
    └───────────┘     └──────────────────┘
          │
    ┌─────▼─────┐     ┌──────────────────┐
    │ User       │────▶│ UserProfile       │  ← Aggregated profile store
    │ ProfileSvc │     │ Repository       │
    └───────────┘     └──────────────────┘
          │
    ┌─────▼─────┐     ┌──────────────────┐
    │ User       │────▶│ UserHabits        │  ← Computed habits store
    │ HabitsSvc  │     │ Repository       │
    └───────────┘     └──────────────────┘
          │
    ┌─────▼─────┐     ┌──────────────────┐
    │ User       │────▶│ UserSegment       │  ← Segment store
    │ SegmentSvc │     │ Repository       │
    └───────────┘     └──────────────────┘
```

## Event Types

| Type | Description |
|------|-------------|
| `page_view` | User viewed a page or screen |
| `action` | User performed an action (click, submit, etc.) |
| `api_call` | Internal API call recorded |
| `render_job` | Render job lifecycle event |
| `auth` | Authentication event (login, logout) |

## Segmentation Criteria

| Criterion | Key | Value | Description |
|-----------|-----|-------|-------------|
| Minimum actions | `minActions` | Integer | Users with ≥ N total actions |
| Minimum sessions | `minSessions` | Integer | Users with ≥ N sessions |
| Active within | `activeWithinDays` | Integer | Users active in last N days |
| Uses feature | `usesFeature` | String | Users who used a specific feature |

## Integration Points

- Identity resolves the signed-in membership and account. The optional tenant hint must
  match the active context.
- [UserProfileService](../user-analytics-module/src/main/java/com/example/platform/analytics/app/UserProfileService.java)
  aggregates up to 1,000 events while preserving the profile ID and display name.
  Both count fields currently reflect the events in that window.
- [UserHabitsService](../user-analytics-module/src/main/java/com/example/platform/analytics/app/UserHabitsService.java)
  reads up to 5,000 events. The average uses the number of active dates as its denominator.
- [UserSegmentService](../user-analytics-module/src/main/java/com/example/platform/analytics/app/UserSegmentService.java)
  computes snapshots from up to 10,000 profiles or matching events per query.
  Segment membership does not grant access to resources or authorize a notification.

## Configuration

| Property | Default | Description |
|----------|---------|-------------|
| `app.analytics.enabled` | `false` | Explicitly assemble analytics API and processing |
| `app.analytics.persistence` | `jdbc` | Required JDBC backend; `memory` only in explicit dev/test without prod |
| `app.analytics.scheduler.enabled` | `false` | Enable timed rebuilds when analytics is enabled |

[AnalyticsConfiguration](../user-analytics-module/src/main/java/com/example/platform/analytics/AnalyticsConfiguration.java)
checks for one repository per data type and verifies the four physical tables in the
`analytics` schema before accepting JDBC operation. A missing table prevents startup.
The event limits above are fixed in the services.

## Limitations (Current Implementation)

- New profiles are created on demand. A rebuild selects existing profile rows.
- Analytics counts are windowed. Use the usage and settlement services for billing.
- The development memory backend loses its data on restart.

## Future Enhancements

- Real-time event streaming (Kafka/Pulsar)
- ML-based user clustering
- Cohort analysis and funnel visualization
- Export to data warehouse (Snowflake, BigQuery)

---

## Scheduler Integration (Phase 20)

With scheduling enabled, [AnalyticsSchedule](../user-analytics-module/src/main/java/com/example/platform/analytics/scheduler/AnalyticsSchedule.java)
runs the profile task at 02:00 and the segment task at 03:00 by default.
[AnalyticsRebuildJob](../user-analytics-module/src/main/java/com/example/platform/analytics/scheduler/AnalyticsRebuildJob.java)
uses the configured tenant list or distinct tenants with profiles.
A successful scheduled run suppresses another run of that task in the same process for
one hour. Restart clears this local state. A failed run leaves the previous success time.

### Manual Triggers

The [internal operations](user-analytics-api.md#internal-endpoints) require a platform
administrator and process the current tenant only. They do not advance scheduling
timestamps. A failure can leave completed rows in place. Inspect the current profiles
and segment snapshots before deciding whether to repeat work.

See the [PostgreSQL composition tests](../platform-app/src/test/java/com/example/platform/analytics/AnalyticsCompositionPostgresTest.java)
for rollback, backend selection and scheduling coverage.

## Default Segments (Phase 20)

The default segment run computes these six groups.

| Segment | Definition |
|---------|------------|
| **new_users** | Profiles first seen in the past 7 days |
| **active_last_30d** | Users with at least one event in the last 30 days |
| **power_users** | Users with 100+ total recorded actions |
| **at_risk_users** | Profiles with more than 10 actions and last activity over 30 days ago |
| **dormant_users** | Profiles with no activity timestamp or last activity over 60 days ago |
| **failed_render_users** | Users with 3+ render job failures |

---

## Enhanced Privacy (Phase 20)

The following metadata keys are now automatically stripped from all behavior events:

- **Network**: `ip`, `ip_address`, `user_ip`, `x-forwarded-for`, `x-real-ip`
- **Browser**: `user-agent`, `useragent`
- **Session**: `cookie`, `session_id`, `sessionid`
- **Auth**: `password`, `token`, `secret`, `apikey`, `api_key`, `auth`, `authorization`, `bearer`
- **Credentials**: `credential`, `credentials`, `ssn`, `social_security`
- **Payment**: `creditcard`, `credit_card`, `cvv`

---

## Frontend SDK (Phase 20)

For current authentication and route requirements, use the
[endpoint reference](user-analytics-api.md#authentication). Historical SDK examples
use a retired path prefix and cannot establish the caller's identity.
