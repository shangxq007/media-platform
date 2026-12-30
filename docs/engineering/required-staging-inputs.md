# Required Staging Inputs

This historical staging checklist grants no deployment authority. Record only approved configuration references and non-sensitive outcomes. Keep credentials out of this file, command output and evidence.

## How to Use

1. Collect values for all **Required** fields from your infrastructure/DevOps team
2. Fill in the **Current Value** column
3. Once all required fields are filled, proceed to P4-STAGING-CONFIG-2 to apply them

---

## Required Staging Inputs

| # | Variable | Required | Example | Used By | Validation |
|---|----------|----------|---------|---------|------------|
| 1 | `APP_PUBLIC_DOMAIN` | ✅ Required | `staging.media-platform.example.com` | ingress.yaml, OAuth2 redirect URIs | `nslookup <domain>` resolves |
| 2 | `OIDC_ISSUER_DOMAIN` | ✅ Required | `auth.staging.example.com` | OAuth2/OIDC configmap, security module | HTTPS accessible, JWKS endpoint reachable |
| 3 | `STORAGE_PUBLIC_DOMAIN` | No export requirement | — | Separate approved storage traffic only | Check the actual consumer |
| 4 | `EGRESS_SMOKE_URL` | ⚠️ Required for smoke gate | `https://httpbin.staging.example.com/get` | verify-egress-smoke-config.sh | Host must be in allowed-domains.txt |
| 5 | `STORAGE_PROVIDER` | ✅ Required | `s3` / `minio` / `local` | storage module auto-configuration | Must match available BlobStorage impl |
| 6 | `S3_ENDPOINT` | ⚠️ Required if provider=s3/minio | `https://s3.amazonaws.com` | S3BlobStorageProvider | HTTPS accessible |
| 7 | `S3_REGION` | ⚠️ Required if provider=s3 | `us-east-1` | S3BlobStorageProvider | Valid AWS region or custom |
| 8 | `S3_BUCKET` | ⚠️ Required if provider=s3/minio | `media-platform-staging` | S3BlobStorageProvider | Bucket exists, app has read/write |
| 9 | `S3_ACCESS_KEY_SECRET_NAME` | ⚠️ Required if provider=s3/minio | `s3-credentials` | Kubernetes Secret reference | Secret exists in namespace |
| 10 | `S3_SECRET_KEY_SECRET_NAME` | ⚠️ Required if provider=s3/minio | (same as above) | Kubernetes Secret reference | Secret exists in namespace |
| 11 | `DATABASE_SECRET_NAME` | ✅ Required | `app-secrets` | Kubernetes Secret reference | Contains SPRING_DATASOURCE_PASSWORD |
| 12 | `JWT_SECRET_NAME` | ✅ Required | `app-secrets` | Kubernetes Secret reference | Contains APP_JWT_SECRET |
| 13 | `OTHER_REPLACE_ME_SECRETS` | ✅ Required | `app-secrets` | Kubernetes Secret | All REPLACE_ME values replaced |

---

## Current Values (Fill In)

| # | Variable | Current Value | Source |
|---|----------|---------------|--------|
| 1 | `APP_PUBLIC_DOMAIN` | **MISSING** | _Provide staging app domain_ |
| 2 | `OIDC_ISSUER_DOMAIN` | **MISSING** | _Provide OIDC issuer domain_ |
| 3 | `STORAGE_PUBLIC_DOMAIN` | Not required by export | _Check separate storage needs_ |
| 4 | `EGRESS_SMOKE_URL` | **MISSING** | _Provide smoke test URL_ |
| 5 | `STORAGE_PROVIDER` | `local` (default) | _Confirm or change_ |
| 6 | `S3_ENDPOINT` | N/A (local) | _Required if not local_ |
| 7 | `S3_REGION` | N/A (local) | _Required if s3_ |
| 8 | `S3_BUCKET` | N/A (local) | _Required if not local_ |
| 9 | `S3_ACCESS_KEY_SECRET_NAME` | N/A (local) | _Required if not local_ |
| 10 | `S3_SECRET_KEY_SECRET_NAME` | N/A (local) | _Required if not local_ |
| 11 | `DATABASE_SECRET_NAME` | `app-secrets` (default) | _Confirm_ |
| 12 | `JWT_SECRET_NAME` | `app-secrets` (default) | _Confirm_ |
| 13 | `OTHER_REPLACE_ME_SECRETS` | `app-secrets` (default) | _Confirm all values replaced_ |

---

## Project export checks

[Project export](../media-rendering/project-export.md) supports metadata only on every storage backend. Check JSON and ZIP without media or download links. Authorized requests for `linked_assets` return 501, or 400 when the requested lifetime exceeds 86400 seconds. Keep historical ZIP read checks separate. Do not provision credentials or open egress to exercise this rejection.

## Smoke Rollout Prerequisites

### Before Enabling Smoke

1. ✅ `APP_PUBLIC_DOMAIN` resolves and serves the app
2. ✅ `OIDC_ISSUER_DOMAIN` is accessible and JWKS endpoint responds
3. ✅ `EGRESS_SMOKE_URL` is a reachable HTTPS endpoint
4. ✅ Smoke URL host is listed in `allowed-domains.txt`
5. ✅ `EGRESS_PROXY_SMOKE_ENABLED=true` in configmap
6. ✅ `EGRESS_PROXY_SMOKE_URL` set in configmap

### Smoke Validation Command

```bash
# From repository root
scripts/verify-egress-smoke-config.sh gitops/staging
```

Expected result after all prerequisites met:
```
PASS:     21
FAIL:     0
WARN:     0
```

---

## Per-Field Configuration Mapping

### 1. APP_PUBLIC_DOMAIN

**Used in:** `gitops/staging/ingress.yaml`
```yaml
spec:
  rules:
    - host: <APP_PUBLIC_DOMAIN>
      http:
        paths:
          - path: /
            backend:
              service:
                name: api
```

**Validation:**
```bash
nslookup <APP_PUBLIC_DOMAIN>
curl -I https://<APP_PUBLIC_DOMAIN>
```

### 2. OIDC_ISSUER_DOMAIN

**Used in:** `gitops/staging/configmap.yaml`
```yaml
data:
  APP_SECURITY_OAUTH2_ISSUER_URI: "https://<OIDC_ISSUER_DOMAIN>"
```

**Validation:**
```bash
curl -I https://<OIDC_ISSUER_DOMAIN>/.well-known/openid-configuration
```

### 3. STORAGE_PUBLIC_DOMAIN

A project export requires no additional storage domain or proxy rule. Check other storage consumers independently.

### 4. EGRESS_SMOKE_URL

**Used in:** `gitops/staging/configmap.yaml`
```yaml
data:
  EGRESS_PROXY_SMOKE_ENABLED: "true"
  EGRESS_PROXY_SMOKE_URL: "<EGRESS_SMOKE_URL>"
```

**Validation:**
```bash
curl -I <EGRESS_SMOKE_URL>
# Verify host is in allowed-domains.txt
grep "$(echo <EGRESS_SMOKE_URL> | sed 's|https\?://||' | cut -d/ -f1)" gitops/staging/configmap-egress-proxy.yaml
```

### 5-10. S3/MinIO Fields

**Used in:** `gitops/staging/configmap.yaml` and referenced secrets

```yaml
data:
  STORAGE_PROVIDER: "s3"
  S3_ENDPOINT: "<S3_ENDPOINT>"
  S3_REGION: "<S3_REGION>"
  S3_BUCKET: "<S3_BUCKET>"
```

Verify the configured secret reference through the authorized process.

### 11-13. Secrets

Confirm the authorized configuration references and the presence of required keys through the existing secret manager. Record only pass or fail. Never export a Secret or print its contents.

---

## Checklist for DevOps/Infrastructure Team

Please provide the following:

### Infrastructure

- [ ] **Staging app domain** (e.g., `staging.media-platform.example.com`)
- [ ] **Staging OIDC domain** (e.g., `auth.staging.example.com`)
- [ ] Verify the storage domain only if required by a separate consumer

### Storage Decision

- [ ] **Storage provider for staging:** `s3` / `minio` / `local`
- [ ] If s3/minio:
  - [ ] Endpoint URL
  - [ ] Region
  - [ ] Bucket name
  - [ ] Verify approved access and secret key references without copying values

### Smoke Test

- [ ] **Smoke test URL** (should return 200 OK via HTTPS)
- [ ] Confirm smoke URL host will be added to allowed-domains.txt

### Secrets

- [ ] Check approved database, JWT and remote worker secret references without retrieving their contents.

### Verification Commands (After Applying)

```bash
# Compile
./gradlew compileJava compileTestJava

# Backend tests
./gradlew :shared-kernel:test :identity-access-module:test :artifact-module:test :storage-module:test :render-module:test

# Frontend (must run from frontend/ directory)
(cd frontend && npm run typecheck && npx vitest run)

# Readiness
bash scripts/validate-production-readiness.sh gitops/production

# Staging egress (after applying staging config)
bash scripts/verify-egress-smoke-config.sh gitops/staging
```

---

## Missing Values Summary

| Priority | Missing Fields |
|----------|---------------|
| **Critical** | `APP_PUBLIC_DOMAIN`, `OIDC_ISSUER_DOMAIN` |
| **Required for smoke** | `EGRESS_SMOKE_URL` |
| **Storage** | Check endpoint, bucket, region and approved references against the actual backend |
| **Secrets** | Verify required references and key presence |

---

## Next Steps

Once all required inputs are collected:

1. Update `gitops/staging/configmap.yaml` with real values
2. Update `gitops/staging/configmap-egress-proxy.yaml` with real domains
3. Verify external secret references through the authorized process
4. Update `gitops/staging/ingress.yaml` with real domain
5. Run `scripts/verify-egress-smoke-config.sh gitops/staging`
6. Deploy to staging namespace
7. Run smoke test manually
8. Proceed to P4-STAGING-CONFIG-2

---

## Security Notes

- **Never commit real secrets to git**
- Use Sealed Secrets, External Secrets Operator, or manual secret creation
- Project export does not issue signed URLs
- All external domains must be in allowed-domains.txt
- Smoke test should NOT affect pod readiness (INCLUDE_IN_READINESS=false)
