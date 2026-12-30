# Storage delivery profile registry

[StorageDeliveryProfileCatalog](../../platform-app/src/main/java/com/example/platform/storage/delivery/registry/StorageDeliveryProfileCatalog.java)
supplies two entries to the internal registry.

| ID | Status | Enabled | Selectable |
|---|---|---|---|
| preview-r2-signed-url | PREVIEW_VERIFIED | yes | yes |
| lab-rustfs-s3-signed-url | LAB_ONLY | no | no |

The registry validates the catalog and exposes a snapshot. Lookup of an unknown
ID returns an empty result. The lab entry documents the S3-compatible interface.
It does not authorize activation or prove a successful connection.
