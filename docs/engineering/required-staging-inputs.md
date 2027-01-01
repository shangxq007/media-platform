# Environment inputs

Review the effective inputs and isolation before any rollout.

Verify approved application and issuer addresses, TLS, workspace identity, database roles, migration inputs, protected secrets, storage access, immutable image digests and private routes. For linked assets verify the actual object store, access scope and authenticated readback. Metadata-only tests cannot prove file delivery. Keep credentials and signed URLs out of evidence.

Use [configuration and recovery checks](../deployment/DEPLOY.md) and [egress verification](../egress-smoke-rollout.md).
