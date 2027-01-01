> Current database-test entry: [PostgreSQL 18 test infrastructure](../../scripts/testinfra/README.md). Older container/H2 test instructions below are superseded for database tests and do not authorize them. Application startup remains a separate contract.

# CI Verification Guide

> **Last Updated:** 2026-06-22
> **Source:** `.github/workflows/ci.yml`

## Verification

Use [local verification](../dev/verify.md). Check the actual event, base, changed paths and classification in scripts/ci/change_impact_classifier.py against .github/workflows/ci.yml. Confirm required jobs run, failures propagate and skipped jobs have a valid classification. Preserve build, test, security and provenance evidence. Review OCI eligibility independently. No deployment or promotion follows these checks.

Use [supported startup, verification and recovery](../deployment/DEPLOY.md).
