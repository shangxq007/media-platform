# User Analytics API

> Module `user-analytics-module` · [AnalyticsController](../user-analytics-module/src/main/java/com/example/platform/analytics/api/AnalyticsController.java)
>
> The controller is available under `/api/analytics` when `app.analytics.enabled=true`.
> [Configuration and storage](user-profile-and-habits.md#configuration) are separate from the NLQ endpoints.

## Authentication

Use the platform login for the active tenant. The verified membership supplies the user ID
and tenant. A tenant header cannot grant access. A conflicting tenant hint is rejected.

| Action | Who can call it |
| --- | --- |
| Submit an event | The authenticated member for their own membership ID |
| Read a profile or habits | The member themselves, or a verified platform administrator in that tenant |
| List events or profiles, inspect or compute segments, use internal operations | A verified platform administrator in that tenant |

An unauthenticated request is rejected by the enabled security chain. A tenant administrator
without a platform grant receives HTTP 403 on the administrative operations.
[HTTP coverage](../platform-app/src/test/java/com/example/platform/component/authentication/EnabledAdminSecurityTest.java)
includes a caller with a tenant role and a separate caller with the platform grant.

---

## Endpoints

### Ingest Behavior Event

```
POST /api/analytics/events
```

**Request body:**

```json
{
  "userId": "user-123",
  "eventType": "page_view",
  "action": "click",
  "resourceType": "dashboard",
  "resourceId": "dash_001",
  "metadata": {
    "language": "en",
    "source": "web"
  }
}
```

**Response:** `200 OK`

```json
{
  "eventId": "evt_abc123",
  "tenantId": "tenant-1",
  "userId": "user-123",
  "eventType": "page_view",
  "action": "click",
  "resourceType": "dashboard",
  "resourceId": "dash_001",
  "metadata": { "language": "en", "source": "web" },
  "occurredAt": "2026-01-15T10:30:00Z"
}
```

**Notes:**
- Sensitive metadata keys (password, token, secret, apikey, auth, credential, ssn, creditcard) are automatically stripped.
- `userId` and `eventType` are required. Use the membership ID from the current session.
- Filtering uses a finite list of metadata keys. Keep personal data and secrets out of all fields.

---

### List Events

```
GET /api/analytics/events?limit=100
```

**Response:** `200 OK` — Array of `UserBehaviorEventResponse`

---

### Get User Profile

```
GET /api/analytics/profiles/{userId}
```

Reads up to 1,000 events and persists the resulting profile. An empty history can create a default profile.

**Response:** `200 OK`

```json
{
  "profileId": "prof_abc123",
  "tenantId": "tenant-1",
  "userId": "user-123",
  "preferredLanguages": ["en", "fr"],
  "featureUsageCounts": { "dashboard": 15, "render-job": 3 },
  "actionCounts": { "view": 10, "click": 8 },
  "totalSessions": 18,
  "totalActions": 18,
  "firstSeenAt": "2026-01-01T00:00:00Z",
  "lastActiveAt": "2026-01-15T10:30:00Z",
  "updatedAt": "2026-01-15T10:35:00Z"
}
```

---

### List Profiles

```
GET /api/analytics/profiles?limit=100
```

**Response:** `200 OK` — Array of `UserProfileResponse`

---

### Get User Habits

```
GET /api/analytics/habits/{userId}
```

Computes and stores activity patterns, peak hours, retention and top features using up to 5,000 events.

**Response:** `200 OK`

```json
{
  "tenantId": "tenant-1",
  "userId": "user-123",
  "dailyActivityBuckets": { "h09": 5, "h14": 12, "h18": 8 },
  "weeklyActivityPattern": { "MONDAY": 10, "WEDNESDAY": 15 },
  "mostUsedFeatures": ["dashboard", "render-job", "storage"],
  "mostUsedActions": ["view", "click", "submit"],
  "averageSessionDepth": 11.0,
  "peakActivityHour": "h14",
  "peakActivityDay": "WEDNESDAY",
  "retentionDays": 14,
  "computedAt": "2026-01-15T10:35:00Z"
}
```

---

### Get Segment

```
GET /api/analytics/segments/{segmentId}
```

**Response:** `200 OK` or `404 Not Found`

---

### List Segments

```
GET /api/analytics/segments
```

**Response:** `200 OK` — Array of `UserSegmentResponse`

---

### Compute Active Users Segment

```
POST /api/analytics/segments/active?activeWithinDays=30
```

Finds users active within the specified number of days.

**Response:** `200 OK`

```json
{
  "segmentId": "seg_abc123",
  "tenantId": "tenant-1",
  "name": "active_last_30d",
  "description": "Users active in the last 30 days",
  "criteria": { "activeWithinDays": "30" },
  "userIds": ["user-1", "user-2"],
  "userCount": 2,
  "computedAt": "2026-01-15T10:35:00Z"
}
```

---

### Compute Power Users Segment

```
POST /api/analytics/segments/power-users?minActions=100
```

Finds users with at least `minActions` total actions.

**Response:** `200 OK` (same format as active segment)

---

## Data Model

### UserBehaviorEvent

| Field | Type | Description |
|-------|------|-------------|
| eventId | String | Unique event identifier (`evt_` prefix) |
| tenantId | String | Tenant scope |
| userId | String | User identifier |
| eventType | String | Category: `page_view`, `action`, `api_call`, etc. |
| action | String | Specific action: `view`, `click`, `submit`, etc. |
| resourceType | String | Feature or resource type |
| resourceId | String | Optional resource identifier |
| metadata | Map<String,String> | Metadata after filtering known sensitive keys |
| occurredAt | Instant | Event timestamp |

### UserProfile

| Field | Type | Description |
|-------|------|-------------|
| profileId | String | Unique profile identifier (`prof_` prefix) |
| tenantId | String | Tenant scope |
| userId | String | User identifier |
| preferredLanguages | Set<String> | Detected from event metadata |
| featureUsageCounts | Map<String,Integer> | Usage count per resource type |
| actionCounts | Map<String,Integer> | Count per action type |
| totalSessions | int | Currently uses the same event count as totalActions |
| totalActions | int | Number of events in the profile window |
| firstSeenAt | Instant | First event timestamp |
| lastActiveAt | Instant | Most recent event timestamp |

### UserHabits

| Field | Type | Description |
|-------|------|-------------|
| tenantId | String | Tenant scope |
| userId | String | User identifier |
| dailyActivityBuckets | Map<String,Integer> | Hourly activity (`h00`–`h23`) |
| weeklyActivityPattern | Map<String,Integer> | Activity per day of week |
| mostUsedFeatures | List<String> | Top 5 features by usage |
| mostUsedActions | List<String> | Top 5 actions by count |
| averageSessionDepth | double | Avg events per active day |
| peakActivityHour | String | Hour with most activity |
| peakActivityDay | String | Day with most activity |
| retentionDays | int | Inclusive days from first to last activity, zero for no activity |

### UserSegment

| Field | Type | Description |
|-------|------|-------------|
| segmentId | String | Unique segment identifier (`seg_` prefix) |
| tenantId | String | Tenant scope |
| name | String | Segment name |
| description | String | Human-readable description |
| criteria | Map<String, String> | Segment criteria used |
| userIds | List<String> | Matched user IDs |
| userCount | int | Number of matched users |

---

## Internal Endpoints

> Scope these operations to platform administrators in the authenticated tenant.
> Manual rebuilds never select tenants from scheduler configuration. HTTP 500 during processing
> can follow successful individual writes. Inspect the stored results before any further action.

### Rebuild All Profiles

```
POST /api/analytics/internal/rebuild-profiles
```

Rebuilds existing profiles in the authenticated tenant. More than 10,000 selected profiles fails the operation before writes. A failed record prevents a completed response.

**Response:** `200 OK`

```json
{
  "status": "completed",
  "profilesRebuilt": 42
}
```

---

### Rebuild All Segments

```
POST /api/analytics/internal/rebuild-segments
```

Creates six segment snapshots for that tenant. Repeating the request can create further snapshots.

**Response:** `200 OK`

```json
{
  "status": "completed",
  "segmentsRebuilt": 6
}
```

---

### Scheduler Status

These timestamps reflect successful timed runs in the current process. They start at the Unix epoch.

```
GET /api/analytics/internal/scheduler-status
```

**Response:** `200 OK`

```json
{
  "lastProfileRebuild": "2026-01-15T02:00:00Z",
  "lastSegmentRebuild": "2026-01-15T03:00:00Z"
}
```

---

## Default Segments

| Segment | Criteria | Description |
|---------|----------|-------------|
| `new_users` | `withinDays: 7` | Profiles first seen in the past 7 days |
| `active_last_30d` | `activeWithinDays: 30` | Users active in the last 30 days |
| `power_users` | `minActions: 100` | Users with 100+ total actions |
| `at_risk_users` | `inactiveDays: 30` | More than 10 recorded actions and last activity over 30 days ago |
| `dormant_users` | `inactiveDays: 60` | Users with no activity in 60+ days |
| `failed_render_users` | `minFailures: 3` | Users with 3+ failed render jobs |

---

## Scheduler Configuration

| Property | Default | Description |
|----------|---------|-------------|
| `app.analytics.scheduler.profiles-cron` | `0 0 2 * * ?` | Cron for daily profile rebuild (2 AM) |
| `app.analytics.scheduler.segments-cron` | `0 0 3 * * ?` | Cron for daily segment rebuild (3 AM) |
| `app.analytics.scheduler.enabled` | `false` | Enable both timed tasks within the analytics module |

---

## Frontend SDK

The early examples in `docs/examples/analyticsClient.ts` and `docs/examples/frontend-analytics-guide.md` use older authentication and routing assumptions. Verify the current session and request paths against the controller above.
