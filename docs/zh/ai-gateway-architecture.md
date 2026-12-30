# AI 网关与租户密钥

## 判断聊天能力是否可用

先看 [路由契约](../ai-engine-spi.md)，再核对运行包中的实现。默认运行包没有聊天提供方。
没有主路由和默认目标时，`ConfigurableModelRouter` 抛出 `AiCapabilityUnavailable`。
界面应提示能力不可用，保留用户输入。测试替身不能作为生产回退。

## 管理已有密钥

`TenantLitellmKeyService` 管理租户密钥引用，只向管理端返回掩码视图。
`TenantLitellmKeyCredentialService` 负责保存和撤销，`TenantLitellmKeyVaultMigrationService` 负责迁移。
租户配置与 Vault 可用性分开检查。启用密钥管理不会加载聊天模型，也不会回退到平台主密钥。

排查时先确认当前租户的管理权限，再核对密钥引用、Vault 状态和迁移结果。
日志和证据中不得出现密钥原文。参阅[开发导航](../architecture/current/current-module-status.md#05-智能辅助与模板)。
