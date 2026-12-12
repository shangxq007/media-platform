> [!NOTE]
> **Authority:** Supporting documentation.
> Canonical semantics are defined by the contracts in
> [canonical-contracts/](governance/canonical-contracts/).
> If this document conflicts with those contracts, the canonical contracts win.

# Module Architecture & Boundaries

> **Module:** All
> **Last Updated:** 2026-05-18

## 当前依赖与运行入口

[Owner 决定](../governance/OWNER_DECISIONS.md)和[模块状态及退役记录](current/current-module-status.md)说明约束与候选处理。下表从 settings 与各工程 build.gradle.kts 的正式依赖生成。55 个默认显式子工程，另列 HOLD。构建还可见根与隐式父工程。基线 268 条声明对应 267 条唯一有向边，治理候选只去掉一条重复声明。platform-app 静态闭包含自身共 49 个工程。50 处 Spring 模块声明对应 49 个包，config 同包声明需单列复核。实际扫描取决于应用类路径，生成图的文件数不能用作运行模块总数。

```mermaid
flowchart LR
    Web[项目 Web] --> API[授权 HTTP]
    MCP[受支持 MCP] --> API
    API --> WF[定义和版本化流程]
    WF --> Q[Temporal]
    Q --> P[流程 Worker]
    P --> D[待审结果]
    D --> R[显式移交共享提案]
    API --> R
    R --> H[本人预览与确认]
    H --> O[Operation]
    O --> T[Timeline 命令和修订]
    T --> J[固定修订的 RenderJob]
    J --> W[媒体 Worker]
    W --> A[Artifact 和交付]
```

API、流程 Worker、媒体 Worker 和迁移是不同的启动职责。远端及沙箱 Worker 有独立入口。发行装配另行引入插件，BMF 评分不能替代 FFmpeg 发行检查。配置声明、打包、加载、授权和实际执行分别取证。由 `scripts/dev/architecture_delta.py` 比较两树变化。

| 工程 | 职责 | 直接工程依赖（去重） |
|---|---|---|
| ai-module | 聊天、脚本与视频分析端口 | shared-kernel, usage-contract-module |
| artifact-module | 源事实、可见性与正式产物提交 | audit-contract-module, outbox-event-module, shared-kernel, storage-module, typed-schema-module |
| audio-module | 混音及路由类型 | shared-kernel |
| audit-compliance-module | 合规事件与告警消费 | artifact-module, audit-contract-module, marketplace-module, observability-module, outbox-event-module, render-module, shared-kernel, timeline-module, typed-schema-module |
| audit-contract-module | 跨域审计端口 | — |
| billing-module | 用量、预留、账单及对账 | audit-contract-module, outbox-event-module, shared-kernel, typed-schema-module, usage-contract-module |
| bmf-provider-module | CPU 原生图、Python 和 C 算子 | extension-module, media-execution-plan-module, sandbox-isolation-module, worker-fabric-module |
| bmf-provider-plugin-module | 进程内 BMF 贡献 | bmf-provider-module, extension-module, media-execution-plan-module, provider-plugin-runtime-module, sandbox-isolation-module, shared-kernel, worker-fabric-module |
| cloud-resource-module | 资源配置或模拟供给 | shared-kernel |
| color-image-module | 图像与色彩契约 | — |
| commerce-module | 商品、购物车与订单 | shared-kernel, typed-schema-module |
| composite-resource-module | 组合资源定义与解析 | shared-kernel |
| composition-module | 组合定义与能力解析 | artifact-module, entitlement-module, extension-module, identity-access-module, media-execution-plan-module, media-module, shared-kernel, storage-module, worker-fabric-module |
| config-module | 平台配置查询与管理 | typed-schema-module |
| datasource-module | 数据源与联邦查询适配 | shared-kernel |
| delivery-module | 项目交付记录与读取 | artifact-module, identity-access-module, render-module, shared-kernel, storage-module, typed-schema-module |
| entitlement-module | 授予、配额与覆盖 | audit-contract-module, billing-module, policy-governance-module, shared-kernel, typed-schema-module |
| extension-module | 能力契约、插件注册、CLI 工具 | audit-contract-module, shared-kernel, usage-contract-module |
| federation-query-module | 跨域查询、NLQ 和报告 | ai-module, audit-compliance-module, audit-contract-module, billing-module, datasource-module, entitlement-module, extension-module, identity-access-module, observability-module, policy-governance-module, prompt-module, render-module, shared-kernel, user-analytics-module |
| ffmpeg-provider-module | PF4J 实现、工件与评分素材 | extension-module, font-text-module, media-execution-plan-module, provider-plugin-runtime-module, sandbox-isolation-module, worker-fabric-module |
| font-pipeline-module | 净化、覆盖和清单 | font-text-module, sandbox-isolation-module |
| font-text-module | 文本类型、字体资源与许可 | shared-kernel |
| identity-access-module | 认证主体、租户、项目、工作区 | artifact-module, audit-contract-module, entitlement-module, observability-module, shared-kernel, storage-module, typed-schema-module |
| marketplace-module | 发布主题和资产许可证接口 | identity-access-module, media-module, outbox-event-module, shared-kernel, typed-schema-module |
| media-capability-contracts | 媒体请求和结果类型 | shared-kernel |
| media-execution-plan-module | 物理计划、互操作、提供方绑定 | artifact-module, audio-module, color-image-module, extension-module, platform-algorithms/graph, render-plan-contracts |
| media-module | 媒体类型、流和探测 | color-image-module, identity-access-module, shared-kernel, storage-module, typed-schema-module |
| notification-module | 收件箱和多种投递适配器 | artifact-module, audit-contract-module, delivery-module, marketplace-module, outbox-event-module, render-module, shared-kernel, timeline-module, typed-schema-module |
| observability-module | 上下文、监控和查询 | audit-contract-module, shared-kernel |
| operation-module | 意图解析、计划、批处理与确认 | artifact-module, audio-module, font-text-module, identity-access-module, media-module, observability-module, shared-kernel, timeline-module |
| outbox-event-module | 事务出箱与订阅 | sandbox-isolation-module, shared-kernel, typed-schema-module |
| payment-module | 支付和回调 | commerce-module, shared-kernel |
| platform-algorithms/graph | 通用算法与拓扑 | — |
| platform-app | 启动、API、项目提案与读模型 | ai-module, artifact-module, audio-module, audit-compliance-module, audit-contract-module, billing-module, bmf-provider-plugin-module, cloud-resource-module, commerce-module, composition-module, config-module, datasource-module, delivery-module, entitlement-module, extension-module, federation-query-module, font-text-module, identity-access-module, marketplace-module, media-capability-contracts, media-module, notification-module, observability-module, operation-module, outbox-event-module, payment-module, policy-governance-module, prompt-module, provider-plugin-runtime-module, render-module, sandbox-isolation-module, scheduler-module, secrets-config-module, shared-kernel, social-publish-module, storage-module, timeline-module, typed-schema-module, user-analytics-module, worker-fabric-module, workflow-module |
| platform-distribution | 两种分发及插件一致性 | artifact-module, bmf-provider-plugin-module, extension-module, media-execution-plan-module, provider-plugin-runtime-module, render-module, sandbox-isolation-module, shared-kernel, storage-module, worker-fabric-module |
| policy-governance-module | 规则及功能开关 | audit-contract-module, shared-kernel |
| prompt-module | 版本、配置和校验 | audit-contract-module, shared-kernel |
| provider-plugin-runtime-module | PF4J、发现、安装与装载 | artifact-module, extension-module, media-execution-plan-module, sandbox-isolation-module, shared-kernel, worker-fabric-module |
| remote-render-worker | 独立 HTTP 执行与取消 | artifact-module, media-execution-plan-module, provider-plugin-runtime-module, sandbox-isolation-module, shared-kernel, worker-fabric-module |
| render-module | 逻辑图、提交、状态与输出接收 | ai-module, artifact-module, audio-module, color-image-module, entitlement-module, extension-module, font-pipeline-module, font-text-module, identity-access-module, marketplace-module, media-module, observability-module, operation-module, outbox-event-module, platform-algorithms/graph, render-plan-contracts, sandbox-isolation-module, shared-kernel, storage-module, timeline-module, typed-schema-module, usage-contract-module |
| render-plan-contracts | 共享计划和图类型 | audio-module, color-image-module, extension-module, font-text-module, platform-algorithms/graph, shared-kernel, timeline-module |
| sandbox-isolation-module | 隔离执行契约与限制 | — |
| sandbox-worker | 独立 HTTP 入口 | sandbox-isolation-module |
| scheduler-module | 定时任务 | shared-kernel |
| secrets-config-module | 受保护的解析与适配 | shared-kernel, typed-schema-module |
| shared-kernel | 跨域基础类型 | — |
| social-publish-module | 社交发布适配和审核 | identity-access-module, shared-kernel |
| spring-ai-adapter (HOLD) | 可选模型接入 | — |
| storage-module | 物化、校验及引用 | shared-kernel, typed-schema-module |
| storage-provider-opendal | 文件与 S3 适配 | shared-kernel, storage-module |
| timeline-module | 规范文档、不可变修订及序列化 | artifact-module, audio-module, font-text-module, identity-access-module, media-module, outbox-event-module, shared-kernel, typed-schema-module |
| typed-schema-module | jOOQ 生成类型 | — |
| usage-contract-module | 用量观测接口 | shared-kernel |
| user-analytics-module | 分析事件和用户查询 | identity-access-module, shared-kernel |
| worker-fabric-module | 准入、占用、派发和执行证明 | artifact-module, entitlement-module, media-execution-plan-module, outbox-event-module, sandbox-isolation-module, storage-module |
| workflow-module | 定义、计划、运行、审核与回放 | extension-module, identity-access-module, media-execution-plan-module, observability-module, operation-module, outbox-event-module, platform-algorithms/graph, policy-governance-module, render-module, shared-kernel, timeline-module |

## 2026-05-18 的示意图及后续原文（历史）

旧图与旧测试数字仅供追溯。当前约束取自源码包声明和当次 ModularityTest 结果。

```mermaid
graph TD
    PA["platform-app<br/>(historical aggregator)"]
    SK["shared-kernel<br/>(OPEN)"]

    subgraph Media["Media Processing"]
        RM["render-module"]
        AI_MOD["ai-module"]
        STO["storage-module"]
        WF["workflow-module"]
        RRW["remote-render-worker"]
        AC["artifact-catalog-module"]
    end

    subgraph Commerce["Commerce & Access"]
        COM["commerce-module"]
        PAY["payment-module"]
        BILL["billing-module"]
        ENT["entitlement-module"]
        QUOTA["quota-billing-module"]
        PG["policy-governance-module"]
    end

    subgraph Platform["Platform Services"]
        PM["prompt-module"]
        EXT_MOD["extension-module"]
        SANDBOX["sandbox-runtime-module"]
        FQ["federation-query-module"]
        IAM["identity-access-module"]
        SCHED["scheduler-module"]
        NOTIF["notification-module"]
        OBS["observability-module"]
        AUDIT["audit-compliance-module"]
        OUTBOX["outbox-event-module"]
        UA["user-analytics-module"]
        CLOUD["cloud-resource-module"]
        CFG["config-module"]
        SEC["secrets-config-module"]
        DS["datasource-module"]
    end

    %% Shared kernel dependencies
    RM --> SK
    AI_MOD --> SK
    STO --> SK
    WF --> SK
    COM --> SK
    PAY --> SK
    BILL --> SK
    ENT --> SK
    PM --> SK
    EXT_MOD --> SK
    IAM --> SK
    NOTIF --> SK
    OBS --> SK
    AUDIT --> SK
    OUTBOX --> SK
    UA --> SK
    CLOUD --> SK
    QUOTA --> SK
    CFG --> SK
    SEC --> SK
    DS --> SK
    RRW --> SK
    AC --> SK
    FQ --> SK
    MIG --> SK

    %% Cross-module dependencies
    RM -->|"api"| AI_MOD
    RM -->|"api, domain"| STO
    WF -->|"feature-flags"| PG
    COM --> PAY
    PAY --> BILL
    BILL --> ENT
```

## Module Classification

### By Spring Modulith Type

| Type | Module | Justification |
|------|--------|---------------|
| `OPEN` | `shared-kernel` | Cross-module shared types |
| `CLOSED` | All other 29 modules | Boundary-enforced access |

### By Named Interfaces

| Module | Named Interface | Exposed Package |
|--------|----------------|-----------------|
| `ai-module` | `API` | `ai.api` (AiGatewayPort, AiController) |
| `ai-module` | `domain` | `ai.domain` (ChatResult, ChatRequest, ChatProvider) |
| `storage-module` | `API` | `storage.api` (StorageCatalogPort) |
| `storage-module` | `domain` | `storage.domain` (BlobStorage, StorageObjectRef) |
| `policy-governance-module` | `feature-flags` | `policy.api` (FeatureFlagEvaluator) |

## Cross-Module Dependencies (non-shared-kernel)

| Source | Target | Named Interfaces | Justification |
|--------|--------|------------------|---------------|
| `render-module` | `ai-module` | `API`, `domain` | AI script generation via port |
| `render-module` | `storage-module` | `API`, `domain` | Artifact storage via port |
| `workflow-module` | `policy-governance-module` | `feature-flags` | Feature flag evaluation in activities |

## Event-Based Decoupled Dependencies

| Source | Target | Events | Mechanism |
|--------|--------|--------|-----------|
| `render-module` | `audit-compliance-module` | `RenderJobCompletedEvent`, `RenderJobFailedEvent` | `@EventListener` |
| `render-module` | `notification-module` | `RenderJobCreatedEvent`, `RenderJobStatusChangedEvent`, `ArtifactCreatedEvent` | `@EventListener` |
| `commerce-module` | `payment-module` | `CheckoutInitiatedEvent` | `@EventListener` |
| `payment-module` | `billing-module` | `PaymentSucceededEvent` | `@EventListener` |
| `billing-module` | `entitlement-module` | `BillingStateChangedEvent` | `@EventListener` |

## Forbidden Dependencies

| # | Forbidden | Reason |
|---|-----------|--------|
| 1 | Any → `platform-app` | Aggregator only |
| 2 | `shared-kernel` → any | Root of graph |
| 3 | `observability-module` → business | Infrastructure independence |
| 4 | `audit-compliance-module` → business | Infrastructure independence |
| 5 | `outbox-event-module` → `notification-module` | Use events |
| 6 | `outbox-event-module` → `audit-compliance-module` | Use events |
| 7 | `entitlement-module` → `payment-module` | Consumes billing, not payment |
| 8 | `entitlement-module` → `commerce-module` | No direct dependency |
| 9 | `billing-module` → `entitlement-module` | Billing feeds entitlement |
| 10 | `quota-billing-module` → `entitlement-module` | Quota is input to entitlement |
| 11 | `sandbox-runtime-module` → any business | Isolated by design |
| 12 | `render-module` → `audit-compliance-module` (direct) | Must use events |

## ModularityTest

```java
// platform-app/src/test/java/.../ModularityTest.java
class ModularityTest {
    @Test
    void verifiesModuleStructure() {
        ApplicationModules.of(PlatformApplication.class).verify();
    }
}
```

Historical status applies only to the recorded snapshot.
