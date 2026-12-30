# Outbox Reliability Guide

## 如何核查事件是否还会投递

业务服务在业务事务内调用 [OutboxEventService](../outbox-event-module/src/main/java/com/example/platform/outbox/app/OutboxEventService.java) 写入事件。事务提交后，[OutboxEventDispatcher](../outbox-event-module/src/main/java/com/example/platform/outbox/app/OutboxEventDispatcher.java) 按到期时间领取，按注册的类型、版本、聚合身份和租户解码后投递。只装配部分事件目录的角色按本地登记范围领取。

查看 `infrastructure.outbox_events` 的状态时，先核对原事件标识及业务端回执。投递已发生、确认尚未保存时可能重试。各处理方须按自己的业务身份去重，单看队列状态不能确认扣费、发信或交付是否发生。

| 状态 | 下一步 |
| --- | --- |
| PENDING | 到期后可由调度器原子领取 |
| PROCESSING | 当前领取者续租，凭事件标识、令牌和有效租期确认结果 |
| PROCESSED | 已确认，保留事件和回执 |
| FAILED | 按该行的重试次数、上限和下次尝试时间处理 |
| DEAD_LETTER | 停止自动投递，核对错误码、历史与业务回执 |

## 重复提交与恢复

同一个非空幂等键的写入在事务中串行化。若租户、事件类型、版本或聚合身份不同，写入会被拒绝。相同范围内，PENDING 或 FAILED 的再次提交可能更新载荷并重置重试状态。其他状态返回已有标识。排查未知结果时保留原始事件和回执，避免用再次提交来查询状态。

默认轮询间隔为 3 秒，重试检查间隔为 30 秒，租期为 60 秒。默认失败上限为 3 次，前两次失败分别退避 2 秒、4 秒。实际调度取决于配置和持久化记录。达到上限或载荷无法按注册契约解释时会进入隔离状态。

进程重启后，重试任务调用 `recoverExpiredClaims` 分批检查过期领取。它跳过已锁行，处理过期租约并隔离缺少领取信息的行。仍有效的领取由当前处理者续租。保留失败原因和次数，避免直接重置状态、时间或令牌。人工处置前由对应业务方核对已有结果和恢复权限。

## 谁能查看全局状态

启用调度器时，[OutboxController](../outbox-event-module/src/main/java/com/example/platform/outbox/api/OutboxController.java) 只提供读取。请求须经身份系统验证，并具备当前账户的平台管理员资格。项目读取权限、租户管理员角色或客户端自行提供的声明均不足以读取全局事件。

| GET 路径 | 返回内容 |
| --- | --- |
| `/api/outbox/overview` | 同一条查询中的五种状态计数 |
| `/api/outbox/recent`、`/api/internal/outbox/events` | 最近事件，默认 20 条 |
| `/api/outbox/failed`、`/api/outbox/dead-letter` | 失败或隔离事件，默认 50 条 |

列表最多 200 条，省去载荷、领取令牌和原始错误消息。HTTP 手动投递、重试和隔离入口已退役。项目评审走项目授权后读取评审记录。预览模式关闭调度器时，上表路径不注册。

[数据库用例](../outbox-event-module/src/test/java/com/example/platform/outbox/app/OutboxEventServiceTest.java) 覆盖领取、状态与失败记录。[HTTP 用例](../platform-app/src/test/java/com/example/platform/preview/OutboxOpenApiTest.java) 核对授权、撤销、旧入口缺席和操作标识。
