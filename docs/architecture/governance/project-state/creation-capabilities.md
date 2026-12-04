# 创作能力与证据边界

## N91 评审候选

个人 Agent、浏览器和 HTTP 客户端共享机位与运镜的不可变版本。作者可逐通道设关键帧、查看空间与镜头视图，在既有生产流程登记预演，并以共享提案替换选中的一个放置。正式输出固定时间线修订。真实标定、场景白模及生成式画面另行评估。[契约、适配损失与权限](../../current/versioned-camera-motion.md)

G-BMF-R1-F2 已集成。N90 任务分支在已验证的 CPU Worker 基础上增加剧本、叙事场景、同镜头多画格、候选、逐放置采用及影响查询；集成状态由独立回执记录。N91–N98 及 G-BMF-R2 维持原依赖与范围。[N90 语义、操作及互操作比较](../../current/storyboard-interchange.md)


工作区 Worker 管理页、独立登记、确认版本、Temporal 进程队列与原子本地准入已进入纠正候选。CPU 媒体质量沿用经审查的 BMF 语义；逐项产品验收以最终冻结树的实测台账为准。 [操作说明](../../current/native-worker-administration.md)


面向个人、团队和外部 Agent。同一人可从素材直接剪辑，也可先定义镜头，或让 Agent 提交建议，再接管精修。平台持有可编辑对象、时间与坐标、版本、授权、操作、修订及交付关系。行业角色、词汇、声音策略和风格归用户数据。当前产品基线见[集成记录索引](current-state.yaml)，已采纳方向见[决策登记](../../../governance/OWNER_DECISIONS.md)，未完成的验收见[创作路线](creation-roadmap.md)。

## 项目共享提案（N88-F1 已集成）

N88 将手动编辑、页面 AI、个人 MCP Agent 和 HTTP/OpenAPI 接入同一项目版本库。提案保存与时间线采用分别计数。批准、回执、撤销和输出固定独立身份。候选身份和验收由冻结后的外部回执记录。[共享提案契约](../../current/shared-creative-proposals.md)

## 已集成的项目配方

工程库保存已创作的单放置动画或跨放置组合，允许发布显式新版本、归档、授予与撤销另一项目的使用权。目标项目重新绑定本地素材，审阅有序参数与画面，确认后恢复为普通可编辑时间线属性。可执行组合须经过实际 Batch 预览。N87-F1 已集成，归档后的精确完成命令可在现行授权下回放。[接口、时钟和替换规则](../../current/creative-recipe-library.md)

## 镜头替换如何穿过各入口

以下为 N75 的同一条实测链。N76 在这条链上增加了 MCP 的前两项只读工具。两轮各有自己的工程、修订和证据。可在代码中按下列符号查找。

1. **登记和生产。** Artifact 登记源媒体字节、内容摘要及流事实；Storage 管物理内容。镜头版本由 `ShotRendition.shotVersion` 从镜头 ID、毫米单位起终点、水平视角和精确时长导出。一个镜头可有多个 rendition 和独立 placement。用户从项目下的 `ShotDeliveryController.start` 发起生产，固定请求修订、放置、既有图像引用、所需区间和请求幂等键。Workflow 通过 `ShotProductionPlan`、`WorkflowRunService` 记录 run 和交付。拿到 admission receipt、完成生产、登记 final 各有独立的状态。N75 实测在已登记 final 时仍为 7 修订、7 命令。
2. **定位与预览。** Web 的 `ShotDeliveryPanel`、项目 HTTP 目录可发现交付；外部 Agent 可在已认证的 `POST /api/mcp/media` 调 `shot_delivery.list` 和 `shot_delivery.preview_replacement`。后者由 run 找到请求的 placement、旧 pin 和新 pin，读当前 HEAD，保留生产请求基线，构造有序 Operation。MCP 与 HTTP 经 `TimelineBatchCommandMapper` 汇合到 `BatchInvocationPort.preview`。检查 actor、tenant、项目读取权限、前版、指纹、流、放置和可用区间。旧 HEAD 或错放置需要重新审阅。N76 的输入是 projectId 和 runId，不能替换成调用方私选的素材。真实记录中发现、预览、拒绝和取消均停在 7 修订。
3. **确认。** 浏览器或直接 HTTP 调用者将同一正文和带双引号的预览摘要提交到项目的 `timeline-operations/batch/v2/apply`。控制器解析已认证主体；`CanonicalBatchInvocationService.commit` 重算计划、绑定摘要、主体、项目和编辑 ref，检查 TIMELINE_EDIT。`TimelineBatchTargetDomain.commit` 生成 provenance，经 `TimelineRevisionCommands` 提交，验证预期 HEAD、持久化命令和新修订。N75 的 batch `91c7d78d-83fe-4ca1-b5d7-b23ff6ad2cbb` 得到 201，修订从 `4bd7f449-cb30-4da4-b9b7-309eb8ae10d8` 到 `5b0d8aa1-645d-43c3-b10d-a0c76757c939`。一次采用只换指定放置。原样重试后仍是 8 修订、8 命令。历史详情能回到 run 和交付。读回失败时按回执查询；结果未知时原样重放。对新 HEAD 的调整需要新预览。
4. **撤销与导出。** Web 的 `useTrimHistory` 对当前可撤销的位置构造 `timeline.revision.restore`，再次预览确认。N75 的 Undo 留下第 9 条修订/命令，旧作品和已确认回执仍可读。随后 peer 前进，旧确认被拒；正式 `POST /api/render-jobs` 分别固定修改前和采用后的修订。`RevisionRenderSubmissionService` 核对幂等、调用 `planAndBind`，事务内接受作业与计划，提交后调度。BMF 编译执行受支持的时序和像素操作，Artifact 确认输出，Render 负责作业终态。N75 以 320×180、24 fps 的 4 秒片核对画面、字幕和声音，最终计 2 次 render。N76 的这组 MCP 接续记录计 0 次 render。

原始定位为 N75 评审包 `runtime/shot/result.json` 的 `http.accepted-apply/retry/undo-confirm/before-submit/after-submit`、`db`、`runtime/shot/measurements.json`，以及 N76 包 `runtime/handoff/result.json`、`SOURCE-TRACE.md`。N76 报告沿用 N75 的成片。上述为历史运行及本轮记录读回。MCP 另有单 Operation、render 和 delivery 工具。通用跨端 Batch 提案存储、聊天修改后再次确认、用户自定义流程恢复属于后续验收。

## N89-F2 已集成的素材与质量能力

平台按项目展示原件流、显示矩阵和实测时钟。编辑器在原件与有摘要的代理之间切换。正式交付回执列出固定原件和输出。复杂 HD 容量和适用边界由冻结候选的正式全片、区间与进程采样确定。N58-F1 的历史严格色彩结果仍为 419/420。[素材与输出契约](../../current/source-normalization-and-delivery.md)

N89-F2 验证了方形像素、无旋转的原生奇宽和奇高。High 4:4:4 源的代表帧观察曾返回 422 DECODE_UNAVAILABLE；源观察、预览和正式导出各自记录覆盖。原交付与回执保留。

## G-BMF-R1 待复核

版本化图和算子由打包 Worker 载入。CPU 为实际执行路径，显式回退和必需资源拒绝在物理层处理。GPU 混合计划只在受控能力样本中演练。逐算子的输入输出、资源支持与增加算子的方法见[执行说明](../../current/bmf-operator-execution.md)。

## 对象、写入与失效

| 对象 | 负责写入、固定依据和域 | 变化和恢复 |
|---|---|---|
| 原始素材、流及区间 | Artifact 与源登记服务保留 artifactId、digest、streamId、解码覆盖及时间原点。精确源播放区间可跨多个连续段。 | 摘要、流或覆盖不同须重新验证。N72 正式交付还检查退场所需范围。仅编辑合法无法保证输出可交付。 |
| 观察、人工判断、建议 | 分析保留派生依据；`TimelineShotLabelService` 管项目内按修订、镜头固定的人工标签版本。代表帧和片内切点有源时钟、帧对和观察摘要。提案可附 `proposalBasis`、标签版本、模板/策略版本。 | 改标签或时间线可能使旧依据失效；跨版复用要显式核对。浏览、拒绝或分析不会采用编辑。原片入轨前的通用检索待 N94。 |
| 脚本、分镜与镜头意图 | N74 现有镜头描述固定毫米起终点、视角和时长。N90 分支的脚本、场景和有序分镜为创作意图建立独立版本，N91 明确姿态、轨迹与坐标系。 | 修改脚本或路径产生新版本。制作可复用已采用版本；后续逐放置确认换版。当前还不能据此宣称有完整摄影机或剧本编辑。 |
| 候选产物与采用 | Workflow 管请求与 run；Artifact 管预演/成品与输入依赖；Timeline placement 固定所选 rendition、source trim、轨道和动效。 | 同一 shot 可有多个候选、多次放置。新产物不会自动替换。正式生成的随机结果保留实际字节，重新生成计新 run。 |
| 合成、声音与修订 | Operation 唯一写 Timeline。时间线时刻 T、放置起点 S、局部键时钟 T−S 与源采样位置各有含义。位置/尺寸依定义使用合成或源空间。音频由显式 route 和采样域决定。 | 预览固定基线和内容摘要；提交以 CAS 处理并发、命令身份保证精确重试。恢复创建新修订；旧修订维持原始表示。 |
| 代理与导出 | 已有源帧与正式 revision-pinned Render。N89 的代理记录原件版本、流、空间及时间映射；选择输出源在绑定时记录。 | 代理失效可重建。原件缺失或覆盖不足应有诊断。发布、计费、媒体使用权、执行配额和允许外发的范围须分别核对。 |

## 能力矩阵

“历史实测”指提交对应的封存场景。本次文档检查没有新增产品实测。这里只在各行写明的输入和入口内报告已集成功能。部署需查独立环境记录。

| 能力及入口 | 当前可用范围、证据 | 限制及下一完成测试 |
|---|---|---|
| 基本剪辑、轨道与审片，GUI / 项目 HTTP | N01–11 的修订、命名分支、Undo/Redo、多选、普通/波纹删除与插入、Roll/Slip/Slide；N26–33 替换配音、字幕分支、A/B 及逐帧评论。可查 `useTrimHistory`、Timeline 操作及分支提交。 | 每类操作独立检查命名 ref、锁定、跨轨和范围；用真实项目验证动画拆分/裁切能保留键及声音同步。 |
| 字幕、声音、时序，GUI / Operation / 正式输出 | N15–21 字体、选区和装饰；N23–28 增益、淡化、交叉淡化、替换配音；N56 字幕进出；N82 恒速并跟随音高，N83 倒放、定格。见 `TemporalMapping`、字幕编辑器及历史 PCM 对照。 | 音频须显式路由；保音高、曲线变速、响度/母带、软字幕多语交付未综合验收。用有效 PCM 样本、源时钟与编码填充分开检查。 |
| 转场和效果，GUI / Batch | N34–46 擦除、推移、方向/缓动、复制/批量替换与移除；N53 目录、N77 匹配剪辑、N78 源遮罩、N80 模糊背景、N81 可编辑组合。已有定义、样例和导入模板。 | 用户项目预设、版本与素材槽位持久发现待 N87。证明两个无关题材重绑及后续单独编辑。 |
| 图像空间、关键帧、图层，GUI / HTTP / BMF | N54–55、59、84–86。每通道至多 16 键，N86 单放置矩形/椭圆、反选、羽化、Normal/Multiply/Screen。源空间遮罩与合成空间变换分别计算。F1 的 84 组完整 Alpha 平面、72 项无损检查和 592 组固定边缘检查限定于复审案例。[通道](../../current/picture-animation-r1.md) · [图层](../../current/picture-layer-r1.md) | 正向方形像素视频或已验证静图；形状切换有移除确认，丢键的裁切/拆分有限制。父版拒绝同一放置的空间变换和图层组合。N87 候选支持在 main 编辑引用上依序执行空间变换、图层及动画并一次采用。[版本化配方](../../current/creative-recipe-library.md) |
| 观察、模板和建议，GUI / 受限 Agent / HTTP | N47–52、60–71，标签与代表帧、单帧模型建议、切点、混合批、源覆盖预检、模板替换词表。受控样片及模型建议、保存与跨版复用有各自边界。[模板入口](../../../development/editorial-templates.md) | 行业模板可换；单帧建议与人工标签权威不同。重新绑定源、一处标签清空、跨修订引用和通用未剪源检索需分别测。 |
| 交付及自动化，Workflow / GUI / MCP / HTTP | N72–76 的正式源覆盖、跨端回执、定版镜头、多放置及生产交付。MCP 镜头工具只发现和预览，见上方真实链。已有 `UserWorkflowDefinitionController`、版本及 validator，可复用。 | N88 共通提案与 N95 可恢复多步运行须验证权限、过期、中断、重复计费及零重复采用；通用外部 Agent 未验收。 |
| 质量、增强与正式输出 | N57 样片、N58 局部颜色对照、N79 实验 2× 超分。N86 实拍 1080p 全片与区间；F1 独立读回 range 对应全片 78–137 帧，最大单帧 RGB 平均绝对误差约 2.622/255；正片与 Normal 解码音频逐样本相同。 | N58 特定 Chrome 蓝块例外继续单列。超分不保证画质收益；N89 验证代理、原件选择、色彩与长片资源。高清源不构成原生 UHD 输出证明。 |
| 三维、AI 制作与外部 Agent | 已有镜头描述及可替换候选的采用流程；手动选择已交付结果可用。真实剧本、通用场景依赖、白模执行、生成约束保真、Gaussian splat 与通用自然语言工作流均待端到端验收。 | N90–98 同一镜头意图经传统和 AI 两种制作交付；报告可精确、只能近似与不可表达的约束，再用第二场景表示、第二题材验收。 |

## N86-F1 复审所覆盖的质量

外层进程退出 143，首次候选运行的沙箱启动失败。重试时受控启动器的 67 条内部命令全部为 0，最终结果和清理回执 PASS；外层终止原因未确定。交付方报告前端 820/820、PostgreSQL 75/75、JVM 699/700 通过且 1 条有条件跳过（Worker FFmpeg 缺 drawtext）。沿用 81 项 ESLint、17 项前端架构诊断和该架构自测 1 项失败。独立复审读回封存图像、码流、数据库与 HTTP 记录并复算若干测量；未重新启动整套 Chrome、Worker 和 PostgreSQL。F1 高清耗时仅一次 58.85 秒，三次导出采到的原生合成进程最高 RSS 在原报告中记为 11.29 GiB（原值 11,843,740 KiB，换算 11.29507 GiB，四舍五入到两位为 11.30 GiB），编辑器重绘中位 49.95 毫秒。容器 avc1 未见 colr；H.264 码流为 limited、matrix 5、primaries 2、transfer 2。上述记录不足以确定播放器实际色彩管理或持续播放帧率。
