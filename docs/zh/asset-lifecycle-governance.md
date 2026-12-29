# 资产生命周期与历史引用

Artifact 负责判断制品是否可删除，Storage 只执行经过授权的处置。历史修订、创作引用、共享副本、进行中的执行和交付仍需保护。引用状态无法确认时须拒绝处置。

历史时间线中的资产登记表和墓碑仅保留用于回读和完整性检查。旧的定时清理开关不再生效。时间线扫描不得通过存储 URI 删除对象，也不得改写历史快照。保留期限届满本身不能证明对象可删除。

## 停机与一致性

见 [graceful-shutdown-and-data-consistency.md](graceful-shutdown-and-data-consistency.md)。
