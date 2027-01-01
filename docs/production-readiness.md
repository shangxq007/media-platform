# Production readiness

From the repository root run ./scripts/validate-production-readiness.sh and ./scripts/verify-egress-smoke-config.sh without arguments. Stop on failure and retain warnings. Static success cannot authorize promotion.

Verify non-root image identity, protected mounts, authenticated TLS routes, isolation, [real egress controls](egress-smoke-rollout.md), failed readiness, withdrawal and restart. Test installation, update, rollback and forward recovery with consistent data and authorized readback. See [runtime guide](deployment/DEPLOY.md).
