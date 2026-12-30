# Storage delivery profile contract

A profile declares its access mode, capabilities and security policy. Only an
enabled, verified profile can be selectable. The R2 preview requires signed read
support. Authorize the tenant, workspace and object before issuing any access.
Keep signed access out of persistent identity, logs and diagnostics.

The lab stays disabled. Design-only records cannot be enabled or selected.
The customer-owned external bucket remains blocked even if its status changes.
See the [DTO](storage-delivery-profile-dto.md) and [registry](storage-delivery-profile-registry.md).
