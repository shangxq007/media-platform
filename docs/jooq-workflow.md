# jOOQ 生成与查询排查

要核实表或字段从哪里来，先看[数据库迁移基线](database/flyway-migration-baseline.md)，再从[生成配置](../typed-schema-module/jooq-codegen.xml)定位对应的域。开发、测试和生成使用同一条已批准的 PostgreSQL 18 迁移链。应用启动、数据库测试与代码生成各有独立入口。

## 从业务查询追到表

以发件箱积压数为例。[OutboxController.overview](../outbox-event-module/src/main/java/com/example/platform/outbox/api/OutboxController.java) 先核实平台管理权限。[OutboxEventService.overview](../outbox-event-module/src/main/java/com/example/platform/outbox/app/OutboxEventService.java) 通过 [OutboxEvents](../typed-schema-module/src/main/java/com/example/platform/typedschema/jooq/generated/infrastructure/tables/OutboxEvents.java) 的状态字段一次分组计数，缺失状态返回零。要验证处理中或死信数量，读 [OutboxEventServiceTest](../outbox-event-module/src/test/java/com/example/platform/outbox/app/OutboxEventServiceTest.java) 的 `overviewIncludesProcessingCount` 和 `overviewReturnsDeadLetterCount`。

## 生成物与手写代码

- [gradle.properties](../gradle.properties) 固定 jOOQ 版本。当前生成器与运行依赖为 3.21.9。核对编译和运行依赖时保留独立版本断言。
- [生成目录](../typed-schema-module/src/main/java/com/example/platform/typedschema/jooq/generated/) 随源码提交。核对域、表、记录和有序唯一键，保留表与记录的一一对应。禁止直接修改生成文件。
- [时间转换与向量绑定](../typed-schema-module/src/main/java/com/example/platform/typedschema/contract/) 由手写代码维护。[模块接口标记](../typed-schema-module/src/main/modulith/java/com/example/platform/typedschema/jooq/generated/) 放在生成目录之外，避免重新生成时丢失。
- [源码检查的测试与夹具](../typed-schema-module/src/test/java/com/example/platform/typedschema/guard/) 用 JavaParser 识别方法调用与引用。根构建的 `verifyJooqNoNewUntypedIdentifiers` 仍按匹配行统计，这两个结果不能直接互换。

## 核对变更

1. 按[本地验证入口](../scripts/dev/verify)完成资源预检。使用 [PostgreSQL 18 测试基础设施](../scripts/testinfra/README.md) 运行相关数据库验证，检查失败、回滚、会话关闭和清理。
2. 用已有 Gradle 任务 `verifyJooqVersionAlignment`、`verifyJooqGeneratedSources`、`verifyJooqNamedInterfacePreservation` 分别核对版本、提交内容与迁移定义、模块接口。`verifyJooqRegenerationFailClosed` 在临时夹具里模拟缺依赖、隔离失败、非法目录、迁移失败和无生成物等情况。
3. 需要实际再生时，在获准的隔离环境中使用[正式生成器](../typed-schema-module/regenerate-jooq-schema.sh)。使用本地固定镜像、Flyway 12.11.0 和生成器依赖，保持无根 Pod 的网络隔离与回环访问。两个输出目录均须在仓库外且为空。不得指向现有数据库或共享工作目录。
4. 先核对完整迁移历史和实际目录，再比较两次生成的相对路径与文件摘要。用已提交的生成目录计算对照清单，按生成器的 `manifest_stage` 格式比较。区分两次生成一致与匹配已提交版本。遇到差异时检查迁移、配置、依赖和手写绑定，保留差异及退出记录。生成脚本不将输出自动安装到仓库。
