# 内置 AI、创作 Agent 与外部客户端

创作者今天可以从未放置素材选取区间，也可以从分镜制作画面，再把选择交给有权确认的编辑者。三个入口最值得共用的是**带作用域的能力发现、可恢复的制作请求、绑定到修订的提案审阅**。其中提案已由同一应用服务处理，模型调用、授权期限、预算和取消证据仍分散在几条路径。自动化需要补齐这些差异。人工选材、组装、审阅和回读历史可以独立使用。见[能力与入口](ai-capability-evidence.md)及[请求、恢复与采用](ai-recovery-and-adoption.md)。

本文是架构评审稿。表中的“已定方向”来自有效 Owner 决定及本轮明确方向。“提议”需后续审定。实现与验证各自标注，封存的产品观察只覆盖原有样本。权威索引见 [Owner 决定](../../governance/OWNER_DECISIONS.md)。

## 当前调用路径

```mermaid
flowchart TD
    H[手动页面与项目 HTTP] --> P[项目服务与授权]
    M[MCP media 已注册工具] --> P
    A[页面编辑建议] --> I[ProposalConversation / LocalProposalInference]
    I --> O[本机 Ollama]
    I --> D[需显式保存的草稿]
    D --> P
    H --> Q[SemanticSourceSearch / 复查原件与授权]
    M --> Q
    Q --> E[检查有效授权与缓存 / 未命中可能在本机编码]
    M --> J[直接片段命令 / 项目读写校验与 Operation]
    J --> T
    P --> V[已有分镜、素材标记、提案版本]
    V --> C[主体预览与确认 / Operation 批次]
    C --> T[TimelineRevision]
    H --> G[ShotGeneration / 项目预留和执行域记录]
    G --> W[WorkflowRun / Temporal / PictureProduction]
    W --> F[传统 CPU 场景、BMF 增强或生成适配器]
    F --> S[项目源注册 / Artifact]
    S --> V
    T --> R[固定修订的 Render / 最终交付]
    X[通用 chat 或 generate-script] --> Y[AiGatewayService / 配置的 ChatProvider]
```

上图的最后一条链有独立的路由和回退。页面建议、语义检索、镜头生产都有自己的入口、契约和授权检查。把它们合称为已经统一的 Model Gateway 会掩盖这些差异。源码见 [AiGatewayService.java](../../../modules/intelligence/ai-module/src/main/java/com/example/platform/ai/app/AiGatewayService.java)、[LocalProposalInference.java](../../../applications/platform-app/src/main/java/com/example/platform/web/render/LocalProposalInference.java)、[LocalSemanticQueryRunner.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/LocalSemanticQueryRunner.java)、[shot_picture_worker.py](../../../scripts/workflows/shot_picture_worker.py)。

## 目标调用路径

```mermaid
flowchart TD
    U[人工界面 / 页面副驾 / 持续 Agent 工作区 / 外部受托客户端] --> A[认证主体、显式委托、按动作授权]
    A --> D[项目应用查询与已批准能力版本]
    D --> Q[只读证据与计划草稿]
    Q --> H[人选择目标、范围、出站与成本]
    H --> W[Workflow 持久请求与接管点]
    W --> B[平台准入、预算、选择与绑定]
    B --> E[Temporal / 已准入 Worker 或绑定的外部服务]
    E --> M[类型化 Model Gateway 边界 / 可替换适配器]
    M --> C[校验结果 / Artifact 与来源]
    C --> P[提案版本 / 主体预览与显式批准]
    P --> O[Operation / Timeline 修订与回执]
    O --> R[Render 验收与 Delivery]
    D --> P
```

这里的网关是平台对类型化分析、检索、生成、增强的逻辑责任。简单查询可同步走项目服务；有副作用或可能收费的步骤需要持久身份。仅文本的任务可直接走文本适配器。交互副驾与长时工作区共用发现、计划、查询、Workflow、提案和移交。一个人可以同时创作、审阅或接管，项目数据决定词汇、镜头用途、声画策略和顺序。实施不预设行业、固定角色链或额外服务部署。

## 首批委托的批准边界

[Owner 决定](../../governance/OWNER_DECISIONS.md) OD-035 至 OD-037 已批准。当前实现仍按各项目服务、Operation 和执行域各自的契约运行。下列规则约束委托设计，文档本身不授予任何权限。完整的跨端强制执行和运行验收仍待完成。

- **OD-035 按动作授权。** 只把范围内的既存证据读取、保存草稿、准备提案、预览和等待人审列为初始候选。预览会写审阅记录时须先明示。启动另须逐步获权、固定版本、限定用量、本地执行且无外发。检查和取消只限明确委托的运行。正式采用、通用编辑、Undo/Redo、最终导出和对外发布须人明确授权，排除自主执行。只要无法单独限制动作，就关闭该项委托并移交有权人，严禁给草稿代理配项目级 WRITE。工具可发现、能绑定请求或具有项目凭据都不足以扩大权限。
- **OD-036 外发与费用分别同意。** 发送前明确接收方、处理地点、目的、确切数据或版本、允许的数据类别、期限、调用上限和费用上限。可逐项列明有限批次。本地工作仅可复用有效期内且范围相符的授权。免费外发仍要取得外发同意。换接收方、扩大范围、提高预算或出现范围外收费须重新批准。未知结果先核对，核清前禁止另行提交。现有证据不许可实际外发或购买。
- **OD-037 未知结果持续隔离。** 值班人员只看授权范围内的脱敏状态和回执引用等信息。由受限核对服务验证原始证据并按作业幂等结算。职责和拒绝条件见[恢复与采用](ai-recovery-and-adoption.md)。

## 谁能决定一个事实

| 事实 | 权威写入者或来源 | 可查实现与边界 |
|---|---|---|
| 当前主体和动作授权 | 身份与授权域。项目服务比较 ambient tenant、actor tenant、项目 grant；工作区 Worker 管理由独立许可控制。未来委托由授权域签发和撤销。 | planner 不能赋权或自行提供租户作为覆盖。[TimelineProjectAuthorizationService.java](../../../applications/platform-app/src/main/java/com/example/platform/security/TimelineProjectAuthorizationService.java)、[WorkerNodeAdminController.java](../../../applications/platform-app/src/main/java/com/example/platform/web/admin/WorkerNodeAdminController.java) |
| 能力身份与可选绑定 | Capability Registry 注册能力并内部解析提供方，平台规划/绑定选择合法实现、能力版本和物理计划。 | 发现和模型建议均不能批准未入册能力。更换提供方需新绑定和必要的重新审阅。[CapabilityRegistryPort.java](../../../foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/api/port/CapabilityRegistryPort.java)、[ProviderBindingEntryService.java](../../../modules/rendering/media-execution-plan-module/src/main/java/com/example/platform/execution/binding/ProviderBindingEntryService.java) |
| 节点许可与占用 | 原生管理层保存安装身份、披露、中央策略版本、当前确认；原生准入原子核对分配与共享主机资源。镜头生成另由执行注册表持有精确执行域租约。 | 安装成功、设备可见、排队和 planner 选择均不能预占容量。两套预算是否能跨任务共享尚缺验证。[原生 Worker 管理](native-worker-administration.md)、[WorkerNodeStore.java](../../../applications/platform-app/src/main/java/com/example/platform/runtime/nodes/WorkerNodeStore.java)、[V7__native_worker_administration.sql](../../../applications/platform-app/src/main/resources/db/migration/V7__native_worker_administration.sql) |
| 工作流生命周期与物理执行 | Workflow 写运行、步骤和结果引用；Temporal 安排活动与恢复。Worker 报告绑定的物理尝试。生成执行注册表写该提供方作业的受理、结算和发布状态。 | Workflow 取消意图不能证明物理停止。planner 不能宣布容量空闲。[WorkflowRunService.java](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowRunService.java)、[ShotProductionPlan.java](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/ShotProductionPlan.java)、[ShotGenerationExecutionRegistry.java](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/ShotGenerationExecutionRegistry.java) 与 [JdbcShotGeneration.java](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/JdbcShotGeneration.java) |
| 模型事实、费用、物料 | 适配器提供可观察版本与执行收据；项目预算由平台项目事务维护，本机额度由本机账本维护；供应方账单以其账务证据为准。Artifact 校验、提交和围栏由 Artifact 域维护，源目录记录媒体流。 | 输出路径、模型自述、token 估算、HTTP 成功均不能代替正式收据或授权发布。[local_generation.py](../../../scripts/workflows/generation/local_generation.py)、[JooqArtifactCommitService.java](../../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/infrastructure/JooqArtifactCommitService.java)、[SourceMediaUploadController.java](../../../applications/platform-app/src/main/java/com/example/platform/web/artifact/SourceMediaUploadController.java) |
| 创作版本、观察与人的选择 | 项目创作版本库写场景/素材、模型观察和用户标记的独立类型。分镜保存 occurrence 和候选，提案保存审阅主体、版本及摘要。 | 排名、生成文件或保存草稿不能选择正式剪辑。[ProjectCreativeVersions.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/ProjectCreativeVersions.java)、[StoryboardLibrary.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/StoryboardLibrary.java)、[CreativeProposalService.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/CreativeProposalService.java) |
| 修订、可交付性、最终交付 | Operation 执行带 CAS 的有序变更，Timeline 拥有不可变修订；Render 独立检查固定修订的可规划、可绑定和正式最终输出，Delivery 绑定可读成品。 | planner、客户端、Workflow 均无权直接改 Timeline。编辑预览不能担保最终成片。[TimelineBatchTargetDomain.java](../../../modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TimelineBatchTargetDomain.java)、[RevisionRenderSubmissionService.java](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RevisionRenderSubmissionService.java)、[GraphRenderLifecycle.java](../../../modules/rendering/render-module/src/main/java/com/example/platform/render/api/GraphRenderLifecycle.java) |

## 技术取舍与激活条件

| 技术与已定方向 | 当前观察 | 允许替换的边界、激活条件与风险 |
|---|---|---|
| 平台 Model Gateway、可替换适配器 | 通用 chat 端口已路由；实时建议用 Ollama，检索用本机 CLIP，镜头生产有自己的 Worker 准入。 | 先对齐已有端口、请求身份、权限与收据，再决定哪些调用合流。远程模型、托管 API、在本机包装模型的服务分别记录网络、计费与权重可见性。跨提供方回退需新绑定。 |
| Ollama 与本机模型 | 编辑建议走本机 chat；代表帧标签是限项目、固定图像证据的受控试用。图像/文本 CLIP 编码器直接读取固定权重。 | 保留已证实路径。模型名、标签或一次成功调用不足以证明版本、迁移、质量或可撤销性。[ShotLabelModelTrial.java](../../../applications/platform-app/src/main/java/com/example/platform/config/render/ShotLabelModelTrial.java)、[local_clip_encoder.py](../../../scripts/workflows/analysis/local_clip_encoder.py) |
| ComfyUI | 生成适配器为图像/视频编图并查询同一作业。传统场景 CPU 和 BMF 超分走不同分支。 | 后端可替换，前提是保留绑定、作业查询、精确取消和产物证据。新版本先验证请求 ID、取消回执与不确定状态隔离。[picture_adapter.py](../../../scripts/workflows/generation/picture_adapter.py)、[local_generation.py](../../../scripts/workflows/generation/local_generation.py) |
| BMF、FFmpeg、原生 Worker | BMF 作为已准入媒体图承载解码、变换、组合或编码；2× 增强实现使用 CPU。保留既有 FFmpeg 路径。 | 仅在格式、PTS、色域、采样策略和隔离均等价时共用解码。分开选择 CPU/计算、硬解与硬编。GPU 支持须独立实测，缓冲句柄、硬件名和图语法留在执行层。[BMF 执行](bmf-operator-execution.md)、[bmf_super_resolution_2x.py](../../../scripts/workflows/bmf_super_resolution_2x.py) |
| Workflow 与 Temporal | 镜头制作复用 WorkflowRun 和 Temporal 活动；原生执行另有既有规划、绑定、Worker Fabric。 | Workflow 拥有生命周期，Temporal 的重试只恢复已固化的意图；执行域、容量和 Artifact 验收仍由各自服务维护。[执行原则](execution-architecture-principles.md) |
| Spring AI / LiteLLM | Spring AI 适配器由构建开关隔离，应用默认未依赖它。LiteLLM 租户凭据有 Vault 引用与开发配置，撤销删除是尽力而为。 | 激活延期。先独测运行时主体隔离、凭据轮换失败、脱敏、计费及中断，不能把代理或 SDK 变成授权服务。[settings.gradle.kts](../../../settings.gradle.kts)、[TenantLitellmKeyCredentialService.java](../../../applications/platform-app/src/main/java/com/example/platform/app/ai/TenantLitellmKeyCredentialService.java) |
| Embabel、AgentScope、Hermes | 既有路线把 Embabel 列为可替换的有界实验。可执行产品路径未发现 Embabel/AgentScope 调用；Hermes 运维回执服务单独管理。 | Embabel 仅在基础门槛后试只读应用规划。AgentScope 仅作外部多 Agent 实验。激活前证明无写工具、可移交、可退出。框架都不持有工作流或平台状态。[既有延期表](../governance/project-state/deferred-items.yaml)、[运维回执写入器](../../../scripts/control-plane/hermes_receipt_writer.py) |

## 共享语义的互操作比较

适用 OD-032 的是拟议的调用、委托与恢复语义；现有公开 schema 本次未改。下面比较的是固定版本原文，版本号描述被比较的实现。未开展互操作运行或格式往返试验。

| 一手资料与定位 | 可复用映射 | 适配、拒绝及损失 |
|---|---|---|
| MCP 2025-03-26，`InitializeRequest`、`ListToolsRequest`、`CallToolRequest`、`CancelledNotification`。平台 media 初始化返回同版，声明 tools 与 listChanged=false。 | 复用能力协商、工具名、输入 schema 和结构化错误。单次请求 ID 用于协议响应。 | 工具目录不授予权限；服务端重做作用域检查。取消某个 RPC 不证明物理作业停止，必须另查持久结果 ID。[MCP schema](https://raw.githubusercontent.com/modelcontextprotocol/modelcontextprotocol/2025-03-26/schema/2025-03-26/schema.ts) |
| Ollama v0.6.8，`api/types.go` 的 ChatRequest、Options、模型清单 Digest。 | 适配 messages、format、stream、seed、temperature、输出计数。模型版本和实际控制单列。 | 模型 tag 可移动；keep_alive 只描述装载。跨版本种子不保证相同像素。公开能力不暴露模型服务器配置。[Ollama 类型](https://raw.githubusercontent.com/ollama/ollama/v0.6.8/api/types.go) |
| ComfyUI v0.3.40，`post_prompt`、`post_queue`、`get_history`、`post_interrupt`。 | 对照按 ID 查队列/历史。该版本 POST 在服务端生成 UUID；平台适配器要求已绑定的 job ID 得到确认。 | 不能假设所有版本接收客户端固定 ID。空删除响应及共享进程中断都不能证明指定作业停止；引入新后端需丢回复对照和同域无关作业隔离试验。[ComfyUI server](https://raw.githubusercontent.com/comfyanonymous/ComfyUI/v0.3.40/server.py) |
| Temporal Java SDK v1.33.0，RetryOptions 的 maximumAttempts、backoff、doNotRetry。 | 为可重试活动限定次数并区分确定拒绝。WorkflowRun 和平台请求 ID 跨重试固定。 | 不把活动尝试次数换算成外部计费次数。已可能受理时只对账，工作流成功也不能提交 Artifact。[Temporal RetryOptions](https://raw.githubusercontent.com/temporalio/sdk-java/v1.33.0/temporal-sdk/src/main/java/io/temporal/common/RetryOptions.java) |
| W3C PROV-O 2013-04-30，Starting Point Terms 的 Entity、Activity、Agent、wasDerivedFrom、wasGeneratedBy、wasAssociatedWith。 | 把固定素材版本、制作尝试和主体分别映射，记录双向可查的派生和生成关系。 | 通用关系不能编码版本 CAS、来源时间映射、采用同意、现行读取许可或像素可见性。保留平台 typed pins、回执和所查修订；不新增全局图运行时。[PROV-O](https://www.w3.org/TR/2013/REC-prov-o-20130430/) |

对照用例可从一个客户端读到工具、另一主体预览、第三主体尝试以该摘要确认。期望拒绝，合法写者重新预览后才可提交。另一例让提供方受理后丢回复，更换 Worker 只查既有身份。这两条结果分别依赖项目授权与执行账本；协议相似性无法证明它们已经跨所有能力成立。

## 可接管的创作流程与私有复用

[OD-038 与 OD-039](../../governance/OWNER_DECISIONS.md) 约束工作流与分发。个人可完成全流程，协作者按当前权限接手。工作流编排步骤、分支、等待、恢复与审核，模板声明有类型的参数、素材角色和替换范围，应用决定表单和编辑入口。行业术语、创意、提示和预设属于版本化内容。网页、页面 AI、个人 Agent、MCP 与 HTTP 共用定义、版本和授权语义。辅助修改须形成可审阅差异，人可以接手继续编辑。画布布局独立保存，运行控制与渲染计算分离。手工剪辑可单独完成。

分发包列出领域版本、摘要、依赖闭包、能力与兼容性、来源与派生、预算、许可和数据要求。随包、用户自备、允许替换和另行计费逐项说明。即使内部实现不可见，也须披露对外契约、数据去向、成本、硬件、限制、审核和失败恢复方式。禁止转移凭据、私有素材、运行历史、原项目授权和支付能力。接收方重新绑定并核验。升级显示双向影响，由人选择实例，旧版本及其收据留存。

安装、升级和读取回执只展示已保存的实例代次、定义和版本。打开该版本需要单独操作。编辑器按当前本地工作提示是否放弃更改，等定义与布局返回后再核验回执权限。其间发生编辑、移动、保存、导航或授权失效时，保留当前工作和本地撤销历史。

个人收藏和经授权的团队共享由原有领域维护。读取项目素材、改编、字体嵌入、肖像和声音使用、执行与再分发的权限分别核验。共享不能自动授予其他权利。
