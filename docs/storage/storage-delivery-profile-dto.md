# Storage delivery profile DTO

The internal `StorageDeliveryProfile` combines a lower-case kebab-case ID,
status, enabled and selectable flags, provider and backend, access mode,
descriptor type, capabilities and security policy. See
[the record](../../platform-app/src/main/java/com/example/platform/storage/delivery/contract/StorageDeliveryProfile.java).

The validator reports issues by profile ID, code, message and severity.
A syntactically valid ID does not register a profile. Test examples exercise
invalid combinations without adding entries to runtime diagnostics.
