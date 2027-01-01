# Private egress verification

Run ./scripts/verify-egress-smoke-config.sh from the repository root. Stop on failure. Configuration alone cannot establish proxy enforcement.

For private offline checks combine docker-compose.dev.yml with infra/egress/compose.yml in that order. All overlay networks are internal. Use approved isolated fixtures. Resolve the approved proxy digest before launch. Supply a reviewed explicit domain list. Keep the sandbox off shared networks. Require authenticated private routes, working name resolution and isolation from unrelated services.

Verify the pinned Squid identity, effective ACL and actual Java client routing using an approved isolated HTTPS fixture with no secrets. Correlate an allowed request with proxy evidence. Test denied domains, direct bypass, metadata, private destinations and sandbox egress. Include DNS changes, proxy outage and recovery. Never log request secrets or full URLs.

If isolation fails, withdraw affected work and restore the reviewed configuration. Recheck denials before admission. See [runtime recovery](deployment/DEPLOY.md).
