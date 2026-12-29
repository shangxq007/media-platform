# Novu Integration

> **Module:** `notification-module/src/main/java/com/example/platform/notification/infrastructure/NovuNotificationProvider.java`
> **Last Updated:** 2026-12-30

## Overview

For user notifications, the router uses one enabled, verified binding in the authenticated tenant. Workspace-specific bindings cannot authorize a tenant-wide message. If multiple eligible bindings remain, the router declines to select one. The trusted addressed publisher supplies the subscriber ID and the event definition supplies the workflow ID. A version 1 inbound resource event has no authorized recipient and cannot reach this transport. The binding verification endpoint only reads independent proof. A channel test or manual retry cannot trigger Novu.

### NovuNotificationProvider

`NovuNotificationProvider` implements the `NotificationProvider` interface:

```java
public interface NotificationProvider {
    String channel();           // Returns "NOVU"
    String providerCode();      // Returns "novu"
    DeliveryResult send(DeliveryCommand command);
}
```

Spring registers the component only when `app.notification.novu.enabled` is true. A nonblank key is also required for transport availability.

## Configuration

### Environment Variables

| Variable | Default | Required | Description |
|----------|---------|----------|-------------|
| `app.notification.novu.api-key` | `""` (empty) | Yes (for Novu) | Novu API key for authentication |
| `app.notification.novu.base-url` | `https://api.novu.co/v1` | No | Novu API base URL (useful for self-hosted Novu) |

### Auto-Enable Logic

```java
this.enabled = apiKey != null && !apiKey.isBlank();
```

If the API key is not configured, `isEnabled()` returns `false` and the provider throws `NOTIFICATION-NOVU-503-001` on send attempts.

### Spring Configuration

The provider is auto-detected via component scanning. No explicit `@Configuration` class is required. The `RestClient` is built from Spring's `RestClient.Builder`:

```java
this.restClient = restClientBuilder.baseUrl(baseUrl).build();
```

## Send Flow

When the verified binding selects Novu, the provider uses the following request flow.

1. Extract `novuWorkflowId` from `command.metadata()`
2. Extract `subscriberId` from `command.metadata()` and refuse a missing or blank subscriber
3. Build Novu trigger payload:
   ```json
   {
     "workflowId": "<novuWorkflowId>",
     "to": { "subscriberId": "<subscriberId>" },
     "payload": { "subject": "<subject>", "body": "<body>" }
   }
   ```
4. POST to `{baseUrl}/events/trigger` with `Authorization: ApiKey {apiKey}`
5. Require a boolean `data.triggered` in the response. A positive result records ACCEPTED. A negative result records FAILED. Missing evidence or a transport exception records UNCERTAIN.
6. Retain the bounded transaction identifier when supplied. Keep raw error responses out of the receipt and audit messages.

The local inbox records its own persisted item. There is no simulated production fallback. Missing transport configuration or a missing verified route cannot claim a successful send. Confirm outstanding effects independently before attempting recovery.

## Production Deployment Configuration

To enable Novu in production:

### 1. Create Novu Account and Workflow

1. Sign up at https://novu.co (or deploy self-hosted Novu)
2. Create a workflow for each notification event type
3. Note the workflow IDs

### 2. Configure Environment Variables

```bash
# Required
export APP_NOTIFICATION_NOVU_API_KEY="your-novu-api-key"

# Optional (for self-hosted Novu)
export APP_NOTIFICATION_NOVU_BASE_URL="https://your-novu-instance.com/v1"
```

### 3. Set Novu Workflow IDs on Event Definitions

Update each `NotificationEventDefinition` with the corresponding `novuWorkflowId`:

```sql
UPDATE notification.notification_event_definition
SET novu_workflow_id = 'your-workflow-id'
WHERE event_key = 'render.job.completed';
```

Or via the admin UI (`/admin/notifications/events`).

### 4. Subscriber Management

Novu requires subscribers to be created before they can receive notifications. The `subscriberId` in the delivery metadata is set to the user ID. Your application must:

1. Create Novu subscribers when users register
2. Update subscriber profiles when user details change
3. Delete subscribers when users are removed

### 5. Verify Provider Status

The administrative provider-status response reports configuration availability. Only an acknowledged trigger can establish ACCEPTED. It gives no evidence that a subscriber received the notification.

### 6. Docker Compose (Self-Hosted Novu)

```yaml
services:
  novu-api:
    image: ghcr.io/novuhq/novu/api:latest
    environment:
      - NODE_ENV=production
      - MONGO_URL=mongodb://mongo:27017/novu
      - REDIS_HOST=redis
    ports:
      - "3000:3000"

  mongo:
    image: mongo:6
    volumes:
      - novu-mongo-data:/data/db

  redis:
    image: redis:7-alpine
    volumes:
      - novu-redis-data:/data
```

## Error Codes

| Code | HTTP | Description |
|------|------|-------------|
| `NOTIFICATION-NOVU-503-001` | 503 | Novu notification provider is not configured |
| `NOTIFICATION-NOVU-400-001` | 400 | Missing novuWorkflowId in delivery metadata |
