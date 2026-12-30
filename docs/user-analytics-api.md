# 授权报表与自然语言查询

## 报表

[ReportController](../user-analytics-module/src/main/java/com/example/platform/analytics/nlq/api/ReportController.java) 处理 /api/analytics/reports 下的操作。登录后按当前账户的租户与工作区授权查询报表。筛选参数不授予访问权。修改前先读取当前版本，发生冲突时重新核对报表和访问范围。

## 查询

[NaturalLanguageQueryController](../user-analytics-module/src/main/java/com/example/platform/analytics/nlq/api/NaturalLanguageQueryController.java) 提供 /api/analytics/nlq 下的数据集、预览、解释、执行和图表建议。先核对当前账户可用的数据集。执行仍受权限、查询安全、只读限制和审计约束。参见[数据集目录](../user-analytics-module/src/main/java/com/example/platform/analytics/nlq/app/QueryCatalogService.java)。

## 数据保护

旧版事件采集、画像、习惯、分群和定时重算入口已退出。历史表及已应用迁移保留。旧配置不再启用写入。恢复数据库时遵循[迁移基线](database/flyway-migration-baseline.md)。
