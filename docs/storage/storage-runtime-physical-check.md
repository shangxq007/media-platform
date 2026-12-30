# StorageRuntime Physical Object Check

> **历史记录**　没有在线物理检查入口。LocalFsStorageProviderTest 仅在隔离目录核对文件、缺失和路径拒绝。没有远端检查结论。 请参阅[当前开发导航](../architecture/current/current-module-status.md)。本文不授予数据清理权限。

**Date:** 2026-07-09
**Status:** COMPLETE
**Authority:** STORAGE-RUNTIME-PHYSICAL-CHECK.1

---

## Physical Check Scope

| Setting | Default | Description |
|---------|---------|-------------|
| Physical checks | DISABLED | Optional, report-only |
| Scope | Referenced StorageReferences only | No bucket scan |
| Limit | Configurable | Bounded |

---

## Issue Types

| Issue Type | Severity | Description |
|------------|----------|-------------|
| STORAGE_OBJECT_MISSING | HIGH | Referenced object does not exist |
| STORAGE_OBJECT_CHECK_UNSUPPORTED | LOW | Provider does not support check |
| STORAGE_OBJECT_CHECK_FAILED | MEDIUM | Transient check error |

---

## Report-only Guarantee

| Guarantee | Status |
|-----------|--------|
| Never deletes Product | ✅ |
| Never deletes Artifact | ✅ |
| Never deletes StorageReference | ✅ |
| Never deletes files | ✅ |
| Never deletes remote objects | ✅ |
| Never mutates state | ✅ |
| Never repairs missing objects | ✅ |

---

## Implementation

| Component | Status |
|-----------|--------|
| StorageRuntimeOrphanReportService.generatePhysicalReport | ✅ CREATED |
| Local file existence check | ✅ |
| Symlink following prevented | ✅ |
| Path traversal prevented | ✅ |

---

## Status

- STORAGE-RUNTIME-PHYSICAL-CHECK.1: COMPLETE
- Physical check: IMPLEMENTED
- Report-only: GUARANTEED
