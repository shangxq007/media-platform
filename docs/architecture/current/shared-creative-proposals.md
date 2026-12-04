# 项目共享创作提案

创作者在项目中查找提案，选择不可变版本，修改并交给下一位有权访问该项目的人或 Agent。每个版本保存标题、作者、入口、前序、main 修订及内容哈希。配方使用保存定义 ID、版本、摘要、逐槽放置和素材流绑定。切分保存显式放置、素材身份和时间线有理数秒。提案只保存这些描述和覆盖值。正式作品、原始媒体和聊天正文各由其原有边界管理。

## 使用入口

| 入口 | 创建与接续 | 确认与恢复 |
|---|---|---|
| 手动编辑器 | 在 Shared proposals 选择画面和切分时间，或在 Creative recipes 预览绑定后保存为项目提案。打开已存版本，可调整水平位置、删除单个覆盖、显式重新绑定当前修订。 | Review shared proposal 在原时间线播放器展示候选画面。确认按钮提交当前版本的审阅摘要。重新打开提案可读回执并预览 Undo。 |
| 页面 AI | 选择画面，以文字发起切分，或在已有配方版本上修改水平位置、特定羽化关键帧。百分数按组合画幅或源短边换算为百万分比。可以拒绝建议，或单独存为新版本。 | 保存后经相同审阅按钮确认。无法解析、超限、模型不可用或版本已变化时保留可编辑草稿。 |
| MCP | 客户端连接项目凭证调用 `tools/list`，用 `proposal.context` 发现可用配方、放置、流和 HEAD，用 `proposal.list/history/create/revise` 接续。 | `preview/confirm` 需要同一主体；只读者收到授权接续提示。通过 `outcome/undo_preview/undo_confirm` 恢复。原有镜头交付与导出工具继续使用。 |
| HTTP/OpenAPI | 已发布的项目 `creative-proposals` 路径提供相同服务。GET collection、context、versions 和 outcome。POST collection 创建，POST versions 用带双引号的版本号作为 If-Match。 | POST versions/{number}/preview 取得完整有序变更、原始画面、候选和摘要。确认携带带双引号的 reviewDigest 和空正文。Undo 有独立的预览和批次摘要。 |

执行时重新解析凭证、租户和项目。读取、发现和预览使用项目 READ，编写提案、关闭、正式编辑和 Undo 使用 WRITE。跨项目的配方使用还要持有目的项目 grant。撤销后重新授权会产生新的授权实例，待采用版本需要重新审阅。正式渲染需要原有 render.submit 权限，交付另有授权。所有入口都在服务端产生作者和批准者。HTTP 的入口标签只说明操作界面。

## 持久化与并发

V6 在 timeline schema 新建提案谱系、不可变版本、主体审阅记录。API 角色对版本只有 SELECT 和 INSERT。审阅记录将项目、主体、版本内容摘要、批次身份、有效操作以及规划摘要绑定。预览允许写入审阅记录。一次保存、模型推理或预览均不产生时间线编辑。大部分操作以项目和提案行锁串行化。配方使用还会锁定原谱系并重新检查授权。竞争保存返回 409。客户端保留输入，可检查胜出的版本，然后显式调整并重新审阅。

使用层以确定的顺序展开配方，并把有限的水平位置和羽化覆盖应用到指定放置及已有关键帧。原始 RecipeAdoption 与逐槽 pin 随同有效步骤进入同一个操作计划。程序保留其他关键帧的精确时间、缓动和图层属性。独立切分使用平台 timeline.clip.split 1.0。服务器使用每个不可变版本唯一的命令 ID，客户端 request ID 仅用于传输。TimelineBatchTargetDomain 对完整有序候选执行校验，并调用已有修订写入器。

确认在同一数据库事务中锁住提案、检查原审阅和当前权限、调用现有命令写入器并记录返回的回执。有效确认写一次命令和一次修订。原有无变化语义记录完成命令但不新增修订。完成后精确重试检查现行项目权限及配方 grant，返回原始回执；更新的 HEAD 保持在其当前修订。关闭、归档或 Undo 后可按版本和回执找到原始成果。Undo 在采用后的精确 HEAD 上使用 timeline.revision.restore，产生新的可追溯修订。重做时显式选定被采用的修订并重新预览恢复操作。

## 实现边界与扩展

| 已有实现及调用位置 | 在提案中的职责 |
|---|---|
| N71 ProposalBasis、N73 BatchCommitProvenance 与 useTrimHistory | 单步观察和已提交的历史各有独立格式。纯手动切分保留 MANUAL 作者版本，原有检测入口继续携带观察证据。 |
| CreativeRecipeLibrary、CreativeRecipeDefinition、TimelineBatchCommandMapper | 复用已授权定义、源内容 pin、目的放置、精确时钟与操作版本。新增的是一次具体使用及其变更历史。 |
| CanonicalBatchInvocationService、TimelineBatchTargetDomain、TimelineRevisionCommands | 同一个规划器、比较并交换、幂等命令、事务和完成命令回放。 |
| AiTimelineProposalService、InternalTimelineAiProposals | 历史提议附在时间线文档，涉及修订写入；离线的项目提案使用独立账本。 |
| CreativeProposalService、CreativeProposalController、McpCreativeProposals、CreativeProposalPanel | 一个应用服务处理项目提案语义，各适配器映射传输、表单和审批手势。 |
| ProposalConversation、LocalProposalInference | 工作站显式启用本地文本模型。输入包含用户指令与许可的操作名称，输出受限并重新核验。执行主体、凭证、目标地址和正式确认由平台控制。 |
| RevisionRenderSubmissionService、BMF、DeliveryService | 单次显式导出固定采用修订、范围和输出配置。浏览器预览、编辑可行性和输出可行性分别验证。 |

本地文本入口默认关闭。独立测试使用现有 Ollama 工作站进程，通过环回端口访问已安装模型。仅在经授权的本地配置中设置 `platform.proposals.local-inference.enabled=true`。模型输入限于非敏感文本和选项。当前入口支持阿拉伯数字、明确画面，以及可表示的单个变化。模型能力、语言覆盖和运行延迟依赖实际安装。

N95 可以保存项目提案的不可变引用，等待授权人审阅。N96 可以沿已发布的领域工具恢复已保存版本。扩展编辑类型需补完绑定、单位、权限、规划与独立输出验收。行业配方作为项目数据保存。复杂 10 秒 HD 输出的既有超时留在 N89 容量验证项。

编辑器区分正在输入的字段、已暂存的草稿与保存的不可变版本。切换切分画面或时间后，用户可以暂存或还原字段；审阅和确认只对同一画面、源绑定和精确时间有效。切换后返回原画面也需要重新审阅。

发生版本竞争时，刷新可同时查看最新版本和本地手动或页面 AI 草稿。编辑器按画面、字段与精确关键帧时间比较三份草稿，保留对方独立修改，同字段冲突由用户选择。版本、绑定或时间线基础不兼容时可检查原值并重新选择。显式保存以最新版本为前驱，沿用原始编辑来源。已确认保存后读取历史失败时，可刷新恢复同一版本。未保存草稿限当前页面会话。
