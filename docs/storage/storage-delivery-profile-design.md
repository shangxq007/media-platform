# Storage delivery design

Keep identity, storage access and delivery separate. The stored reference identifies
the object. An authorized delivery request may obtain short-lived access. Neither a
signed URL nor a local path can replace the reference.

The [catalog](storage-delivery-profile-registry.md) describes the preview and the
isolated lab. Registration does not switch the active storage backend. Keep lab
data and credentials separate. The RustFS configuration lives under
`infra/lab/rustfs`. A local liveness response from `/minio/health/live` alone
cannot establish authenticated write, recovery or download behavior.
