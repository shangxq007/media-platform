# User dashboard

## Personal and workspace reads

`GET /api/me/dashboard` uses the authenticated subject and tenant. The personal
client in `frontend/src/api/me.ts` omits the selector. Its `PERSONAL` response
keeps the role summary and aggregates visible projects across workspaces.
The optional workspace ID and name are absent when no workspace was selected.
Use the top-level `tenantId` for tenant identity.

Both `/w/$workspaceId/home` and `/w/$workspaceId/projects` request the same
dashboard with one nonblank `workspaceId`. The server verifies an active
workspace and active membership for the current actor. Blank or repeated
selectors fail with 400. Missing or forbidden selections fail with 403.
A historical tenant-ID link works only if that value independently identifies
an accessible workspace. There is no alias or automatic fallback.

The `WORKSPACE` response identifies the workspace by ID, name, status and
membership role. Each recent project carries the same workspace ID and tenant.
Project READ and workspace filtering precede the five-row limit.
`onboarding.hasProjects` describes that same scope. An authorized empty list is
a successful read. Failure to establish a required project decision fails the
read as a whole. The server does not publish a partial page or total.

The workspace client verifies the response against the current binding.
Refresh or retry a failed read. A rejected scope requires reentry with valid
access. Received errors or invalid data invalidate the displayed projection,
selection and summary. A direct network outage can leave a previously verified
view visible with a warning in the same binding. Revocations cannot be detected
offline. Opening projects remains disabled under FB-GAP-001.

## Quick actions

The response includes six visible hints. New Project, Upload Media, Try Demo
and View Reports retain their existing flags. Invite Team and Manage Billing
require a resolved tenant ADMIN or MEMBER_MANAGE permission. Missing or failed
resolution leaves both disabled with `ADMIN_PERMISSION_REQUIRED`. Enabled
actions omit the optional `disabledReason`. Labels are supplied in English.
The workspace home does not render these hints as controls. A hint never
authorizes the operation.

## Personal project discovery and credit transaction pages

`GET /api/me/projects` returns `projects`, `total`, zero-based `page` and
positive `size` (defaults 0 and 20). The total counts all authorized rows
before pagination. Both project projections order by creation time descending
(nulls last), then ID ascending. GET /api/me/shared-resources lists recipient grants separately.
There is no membership fallback. An installed provider failure is a failed read.
An absent optional sharing provider contributes no grants. An expiry equal to the time
of the decision has already elapsed. Sharing does not substitute for project discovery,
workflow editing or human approval.

GET /api/billing/me/credits/transactions accepts one unsigned decimal int32 value
for each of page (zero-based, default 0) and size (1 through 200, default 20).
The 200-row limit follows AuditRecordQuery and ArtifactApplicationService. The
personal client requests 20 rows by default. Empty, repeated, malformed and
out-of-bounds values return the existing 400 invalid request problem after
authentication, including when there is no wallet. The total covers every eligible
transaction for the current tenant and user wallet before slicing, ordered by
creation time and transaction ID ascending. A valid past-end page has no rows
and retains this total.

## Other dashboard designs

Earlier designs for a dedicated personal landing page, navigation, notification
settings and notification filters are proposals. The dashboard read does not
establish availability of those screens or persistence of notification edits.
