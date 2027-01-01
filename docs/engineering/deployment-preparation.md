# Production Deployment Preparation

## Overview

The June 4 checklist records the state at `140ba5a`. It grants no deployment authority. Check [current export behavior](../media-rendering/project-export.md) and the [migration baseline](../database/flyway-migration-baseline.md) before using any historical claim.

## 1. Feature Flags Checklist

| Flag | Location | Default | Staging | Production | Notes |
|------|----------|---------|---------|------------|-------|
| `editor.effectTaxonomy.enabled` | Not implemented in code | N/A | N/A | N/A | No runtime flag exists. Effect taxonomy is always active. |

**Finding:** No feature flags are implemented in the codebase. The `editor.effectTaxonomy.enabled` flag mentioned in earlier design docs was never added to the Java code. The taxonomy system is always-on.

**Action required:** If runtime toggle is needed, add `ProjectFeatureFlag` entity and `FeatureFlagService` to `identity-access-module`. For v1, this is optional since taxonomy is additive and backward-compatible.

## 2. Project export

JSON and ZIP provide metadata only. Neither includes media or download links. A storage backend capable of signing does not enable linked export. For a caller with project read access, check 501 for `linked_assets` and 400 for a requested lifetime above 86400 seconds. See the [archive and audit assertions](../../modules/access/identity-access-module/src/test/java/com/example/platform/identity/api/ProjectExportControllerArchiveTest.java).

## 3. Egress Smoke Strict Gate

### Current Production Strict Failures

| Failure | Root Cause | Risk | Action Required |
|---------|-----------|------|-----------------|
| Smoke test disabled | `EGRESS_PROXY_SMOKE_ENABLED=false` in production configmap | Medium | Enable after staging validation |
| example.com placeholder | `allowed-domains.txt` contains `.example.com`, `.oidc.example.com`, `.s3.example.com` | Medium | Replace with real domains before production |

### Staging Configuration

| Setting | Value | Status |
|---------|-------|--------|
| `EGRESS_PROXY_SMOKE_ENABLED` | `false` | ⚠️ Enable after validation |
| `allowed-domains.txt` | Real domains should be configured | ⚠️ Verify |

### Production Promotion Gate

| Check | Location | Status |
|-------|----------|--------|
| `validate-production-readiness.sh gitops/production` | `scripts/` | ✅ PASS |
| `verify-egress-smoke-config.sh gitops/staging` | `scripts/` | ✅ PASS |
| `verify-egress-smoke-config.sh gitops/production --strict` | `scripts/` | ⚠️ Expected failure (smoke disabled + example.com) |

**Action required before production:**
1. Replace `.example.com`, `.oidc.example.com`, `.s3.example.com` with real domains
2. Enable `EGRESS_PROXY_SMOKE_ENABLED=true` after staging validation
3. Set `EGRESS_PROXY_SMOKE_URL` to real smoke test endpoint

## 4. Database Migrations

Compare the installed history and catalog with the [supported migration paths](../database/flyway-migration-baseline.md) and [actual scripts](../../applications/platform-app/src/main/resources/db/migration). The old V5 artifact migration label is obsolete. No deployed state is asserted here.

## 5. Runtime Dependencies

| Dependency | Required For | Production Config | Status |
|------------|--------------|-------------------|--------|
| ffmpeg | Render pipeline | System package or container image | ✅ Verified |
| ffprobe | Render validation | System package or container image | ✅ Verified |
| PostgreSQL | All services | `postgresql.media-platform.svc.cluster.local` | ✅ Configured |
| BlobStorage (S3/Local) | Media storage | ConfigMap + Secret | ⚠️ Credentials needed |
| Feature flags (optional) | Runtime toggles | Not implemented | ⚠️ Optional for v1 |
| Audit service | Audit logging | `audit-compliance-module` | ✅ Included |
| Artifact catalog | Asset management | `artifact-module` | ✅ Included |

## 6. Security Checklist

| Check | Status | Details |
|-------|--------|---------|
| Project export | Local | Only `metadata_only` succeeds. Verify archive entries, rejection before packaging and absence of download links in the audit payload. |
| Import network access | Disabled | Preview checks URL eligibility. Download and registration are refused before project or storage changes. |
| Archive validation | Local | Required entries, bounded reads, unique normalized paths and verification of supplied checksums |
| Archive rollback | Local | Project creation and import metadata share one transaction. No blob cleanup or artifact tombstone is dispatched. |
| Tenant isolation | Local | Authenticated tenant and explicit destination workspace with project creation permission |
| StorageUri not in API response | ✅ | DTO excludes storageUri/storageRef |

## 7. Remaining Blockers Before Production Promotion

### P0 (Must fix)

| Blocker | Description | Action |
|---------|-------------|--------|
| Production secrets | `SPRING_DATASOURCE_PASSWORD`, `APP_JWT_SECRET`, etc. are `REPLACE_ME` | Replace with real secrets |
| S3 credentials | Not configured for production | Configure BlobStorage credentials |
| Allowed domains | `example.com` placeholder in production | Replace with real domains |

### P1 (Should fix)

| Blocker | Description | Action |
|---------|-------------|--------|
| Smoke test disabled | `EGRESS_PROXY_SMOKE_ENABLED=false` | Enable after staging |
| Smoke URL empty | `EGRESS_PROXY_SMOKE_URL=""` | Set real URL |

### P2 (Can defer)

| Blocker | Description | Action |
|---------|-------------|--------|
| Feature flags not implemented | No runtime toggle for effect taxonomy | Add if needed |
| Zip packaging | Not implemented | Future task |

## 8. Deployment Checklist

- [ ] Verify approved secret references without printing or committing their values
- [ ] Configure S3/Local storage credentials
- [ ] Replace `example.com` domains in `gitops/production/configmap-egress-proxy.yaml`
- [ ] Enable smoke test in staging first
- [ ] Validate staging deployment
- [ ] Run `validate-production-readiness.sh gitops/production`
- [ ] Run `verify-egress-smoke-config.sh gitops/staging`
- [ ] Verify no new failures in CI
- [ ] Create production promotion PR
- [ ] Do NOT enable `EGRESS_PROXY_SMOKE_ENABLED` in production until staging is validated

## 9. Pre-Deployment Verification Commands

```bash
# Backend
# From repository root
./gradlew compileJava compileTestJava
./gradlew :shared-kernel:test :identity-access-module:test :artifact-module:test :storage-module:test :audit-compliance-module:test :render-module:test
./gradlew :platform-app:test --tests '*production*'

# Frontend
(cd frontend && npm run typecheck && npx vitest run)

# Readiness
scripts/validate-production-readiness.sh gitops/production
scripts/verify-egress-smoke-config.sh gitops/staging
scripts/verify-egress-smoke-config.sh gitops/production --strict
```

## 10. Next Steps

1. **Immediate:** Replace production secrets and configure storage credentials
2. **Staging first:** Deploy to staging, enable smoke test, validate
3. **Production promotion:** After staging validation, promote to production
4. Check the metadata ZIP and its refusal cases against the tested candidate.
