# 请求、恢复与采用

一个请求可以同时涉及项目额度、主机容量、制作结果和编辑修订。这四个事实有各自的写入者。以下用例说明今天可沿哪些身份恢复，以及在放开自动化前还要证明什么。带尖括号的值为示意，[OD-035 至 OD-037](../../governance/OWNER_DECISIONS.md) 的行动边界已批准，新增委托、通用请求与接管字段仍为**待审建议**，不能作为线上的请求体发送。见[能力来源](ai-capability-evidence.md)与[权威分工](ai-operations-and-agents.md)。

## 两种调用使用同一套判断

| 字段与检查点 | 内部任务示例，按文字查已授权原片 | 通用 Agent 示例，为第二处放置准备替换 |
|---|---|---|
| 谁能做什么 | `source.semanticSearch(projectId,query)` 或项目 HTTP，服务端解析 actor，检验项目素材读权、索引原件及提示是否在有效本机 grant 内。公开路径可能发起计算，无只查缓存选项，不能作为纯读委托。 | 先用 `proposal.context`、`storyboard.shot`、`storyboard.trace` 查所指修订和 occurrence。建议显式记录委托人/受托 actor、租户、工作区、项目、允许动作、截止时间及撤销版本。现有项目授权与这一完整委托契约分别验证。 |
| 发现与绑定 | 例：原件 `(artifactId,contentDigest,streamId)`，允许的语言、输入范围、可读帧/区间、输出为 ranked frames。索引与查询记录 method、indexVersion、decisionPolicy 和 textModelRevision。 | 例：需要 preview、read-result、propose，明确谁能 start、approve、apply、cancel、export。目标面向能力与版本、输入输出、可用性、限制和预计费用。当前 media 工具目录为静态目录；使用时验权。内部模型/节点/图参数永不成为客户端的发现权限。 |
| 模型与输入 | 输入固定原件、原生帧、图像编码器、文本模型、投影、tokenizer 与预处理；验证可见权重 hash。按查询摘要占位，复用当前决策须匹配索引、模型修订与策略。检索只披露获准原件；撤销时命中缓存也要拒绝。 | 如创作者另行准许生成，走现有 `ShotGeneration.Request` 的 motion pin、modality、prompt、negative、输入权利、控制、画幅/帧数、seed 及参考图。预览绑定 profileDigest；Worker 内部核验工作流、权重、提供方作业和资源。文本描述镜头运动只支持近似构图，精确轨迹要求被拒。 |
| 新增的条件 | 建议对每项能力说明用哪份本机额度/资源、是否有出站、留存多久。编码器/预处理替换、源摘要变化或政策变更使旧结果仅可按原 pin 查历史；新查询重新获权。 | 按 OD-036 分开记录外发和费用同意，另列输出字节与是否可替换。内部凭据引用在执行边界解引用，撤销后再次核查。不可读权重的远端只记供应方不透明修订、调用回执和实际账单，缺失项标 unknown。种子不足以保证跨运行环境逐字节复现。 |
| 返回与移交 | 返回查询摘要、帧原生 PTS、timeBase、origin、半开源区间及证据强弱。用户可另存 INTEREST/EXCLUDE 版本并修正窗口；原观察保留。 | 建议移交包记录 plan 版本、当前步骤、失效/歧义原因和可读的 project/proposal/version、baseRevisionId、结果 pin。授权人用自己身份重新预览审核。另一客户端可恢复应用记录；通用 Agent 会话级断点尚未建立。 |

以原生时钟换算时，先按流 timeBase 将 PTS 换成有理数秒，再扣除共同 origin，结束点由该原生样本的时长确定。不要以 UI 浮点秒、固定帧率或相邻相似画面反推另一个源的采样点。公开检索获准后若未命中可能本地编码。保存查询证据才走内部 cachedQuery，未命中不补算，核对失败不得剥离证据重试。详见[检索与移交](ai-capability-evidence.md)。[SourceInterestPanel.tsx](../../../frontend/src/product/storyboard/SourceInterestPanel.tsx)、[SourceInterest.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/SourceInterest.java)、[query_semantic_index.py](../../../scripts/workflows/analysis/query_semantic_index.py)、[ShotGeneration.java](../../../applications/platform-app/src/main/java/com/example/platform/web/artifact/ShotGeneration.java)。

建议的计划可以只有三步：读取上述 occurrence 和两个备选；向创作者显示同一画面被用了两次，请其选定第二处并指定保留独立音轨；有草稿专用授权时保存共享提案并等待人审。只有宽泛 WRITE 可用时，交有权人操作。发生歧义时停在选择步骤。更换主题只改创作者输入的标签/文字、mesh/material 或分镜版本，声音可选静音、独立音轨或已明确授权的源流。替换已有画面时使用受支持的保留独立音轨策略。决策不依赖内置行业词表。

## 生成请求从预览到物理结算

| 持久检查点 | 现有身份、条件及结果 | 恢复与边界 |
|---|---|---|
| 预览与准入 | `ShotGeneration.preview` 返回 eligible、requestDigest、profileDigest 与有效输入。start 携带相同 seed 和 `If-Match`。在同一应用事务启动指定 resultId 的 WorkflowRun 并调用 `admit`；锁项目预算行，校验模态、尝试数和输出空间，保存请求、域、run 和 providerJobId。 | 缺预览条件为 428，变化且仍合资格为 412，失权为拒绝。同 ID 换 payload 不能继承旧准入。项目已预留尝试、字节不等于已经产生外部账单。 |
| 物理指派 | 工作流/活动承担调度；通用原生执行另有物理 task/attempt 与绑定。镜头 Worker 使用已钉住的 run/result、profile/domain、物理 job、领用者 proof。仅获准时由 DISPATCHING 抢占同域 lease，写 CONTACTING 及 proof 摘要。 | 不把 WorkflowRun ID、Temporal attempt、提供方 job、编辑 command 混用。主机不同模态的本机许可独立；本机 SQLite 的插入尝试有自己的计数。共用 GPU/设备的总容量是单独的原生准入约束。 |
| 外部接触 | 末次校验有效授权、权重、参考图摘要和本机额度。发送前发生确定拒绝，原持有人先记本地拒绝，再提交绑定该 job 的证明。成功受理使未发送证明失效。 | 精确结算可重试，计入的尝试不能因重放获得新增额度。接受 POST 但丢回复后按 job 查历史/队列。远端计费的保留、结算、冲正均需供应方证据，不能保证外部收费恰好一次。 |
| 产物与发布 | 平台区分 SUCCEEDED、PUBLISHING 和 PUBLISHED。预约核对大小、摘要和取消状态；Worker 校验输出、注册项目源、核验 digest/stream 后回写正式交付。 | 已预约的相同 digest 与字节可恢复；变更字节拒绝。下载到本地、提供方成功或 Workflow 完成均不足以证明可用成品。上传与最终回执之间崩溃的全端去重需另测。 |
| 编辑采用 | 由人将具有精确 provenance 的备选加入分镜/提案。批次预览、确认、修订与渲染分别取得应用回执。 | 取消或重新制作、模型升级和归档不会变更已采用修订；按原版本回读须通过当前项目授权。 |

定义见 [ShotGeneration.java](../../../applications/platform-app/src/main/java/com/example/platform/web/artifact/ShotGeneration.java)、[ShotGenerationExecutionRegistry.java](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/ShotGenerationExecutionRegistry.java) 与 [JdbcShotGeneration.java](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/JdbcShotGeneration.java)、[V10__durable_shot_generation_attempts.sql](../../../applications/platform-app/src/main/resources/db/migration/V10__durable_shot_generation_attempts.sql)、[V11__generation_contact_proof.sql](../../../applications/platform-app/src/main/resources/db/migration/V11__generation_contact_proof.sql)、[local_generation.py](../../../scripts/workflows/generation/local_generation.py) 与 [picture_adapter.py](../../../scripts/workflows/generation/picture_adapter.py)。

```mermaid
flowchart LR
    A[准入并记录作业] --> D[DISPATCHING]
    D -->|获同域租约| C[CONTACTING]
    C -->|证明未发且已落盘| F[拒绝结算与匹配租约释放]
    C -->|受理证据| E[ACCEPTED]
    C -->|受理未知| U[OUTCOME_UNKNOWN 保留占用]
    E -->|请求取消| K[CANCEL_REQUESTED]
    U --> Q[按原作业对账]
    K --> Q
    Q -->|精确终态或原子未启动回执| T[按该作业释放]
    Q -->|证据缺失| Q
    E -->|成功终态| S[SUCCEEDED]
    S -->|取消未胜出| P[预留并校验发布]
```

### 执行失败矩阵

项目额度和本机计数的规则见上表。“保持”指已记预留/尝试保持，不能从模拟次数换算费用。交付证据将每行与完整作业 UUID 对应。封存运行覆盖九个作业、四次模拟请求、一次已有夹具发布，新增模型调用与 Timeline 编辑均为零。所有时长只作观察值。

| 起点与触发 | 动作归属与允许的联系 | 预算 / 可发布 | 释放条件、重放及验证 |
|---|---|---|---|
| 准入后本机 VIDEO 额度耗尽；之后有额度的 IMAGE | 原 Worker 记录 BUDGET，平台结算；前者零请求，后者获独立授权才可联系 | 前者保持、禁发。后者一次模拟请求、一个既有夹具发布 | 错 proof 返回 409。失回复按同 job/holder/reason 重放，读取已有结算；新作业的 lease 不受影响。已受控观察。 |
| 等待至过期或最终检查授权变化 | Worker 拒绝 AUTHORIZATION。已禁止的发送不得借等待或换 Worker 重试 | 保持、零请求、零发布 | 若已抢占，须有匹配的未发送证明；确认后释放该作业。变更授权要重新预览。已受控观察。 |
| 参考输入损坏；发送前取消 | Worker 核验输入或取消，确定未发才可结算；平台准入前/接触前取消据状态处理 | 保持、零请求、零发布 | INPUT 或 CANCELLED 归于原作业。无接触预留时无需清除其他租约；已获预留则验持有人。已受控观察。 |
| 提供方受理、POST 回复丢失，另一任务等待 | Worker 只查固定 job，等待者不能发。先前 job 晚到终态，等待者才联系并凭精确 ID 原子移除 | 保持；两者各一次模拟请求，均未发布 | 前一作业到终态约 43.990 秒；后一作业收到对应未启动回执后释放。回复丢失不触发再 POST。已受控观察。 |
| 删除返回空、Worker 重启且使用另一账本 | 继续 CANCEL_REQUESTED，继任 Worker 只查历史/队列。等待不到作业本身不构成停止 | 保持；一次模拟请求、零发布 | 约 84.800 秒后收到受控晚到终态才释放。未实测真实模型采样停止。需有实际后端的对应作业终态证据。 |
| 原持有人拒绝落盘，首次结算请求丢失 | 新账本只报告未知。旧账本恢复后重放原证明。已受理证据使旧证明无效 | 保持；未知期间禁发禁发布 | 独立模拟 API/SQLite 补测支持持有人重放。原账本与权威终态均丢失时可无限期占用。 |
| 产物到达与取消竞争；后端/绑定撤回 | 平台锁定尝试行。取消先胜则禁止发布，发布预留先胜则回读；未经核验的替代不可发 | 不自动退费；仅匹配已预留的交付可发布 | 真实跨供应商迟到、失票、结算重试仍需演练。平台运维保留并升级告警，要求原作业身份、收据/历史和审批记录。 |

OD-037 要求长期 UNKNOWN 持续围栏并告警。值班人员仅可查看作用域内的脱敏状态、回执引用、占用和最后核对时间，发起核对、隔离及升级。只有受限核对服务可核验原账本证据、精确绑定原持有人的未发送证明或提供方针对同一作业的权威证据。按匹配作业幂等结算，超时、空响应或进程退出本身都不能证明物理停止。值班人员不得读取原始密钥或证明、强制成功、手工释放、重投、退款或发布。证据一直缺失时可能无限期占用。上表的受控观察只覆盖既有结算路径，完整的值班权限隔离和服务边界仍待实现验证。

## 有证据的创作依赖与采用

正向查“某材质版本改动影响了谁”：material/mesh pin → 使用该版本的 scene → camera setup/motion 与场景共同固定的生产输入 → WorkflowRun → 候选源 Artifact/stream → 分镜中选用该候选的 shot/occurrence → 提案的具体 placement → 被采用修订 → 以该 revision 为输入的 RenderJob/Delivery。反向从历史导出固定的 revision、clip 和实际 canonical snapshot 出发，沿采用回执找原始 proposal/version、分镜版本、occurrence、candidateVersion、source/trim、当时的生产输入与相机/材质。查询在项目授权内运行。潜在使用、实存放置、后来关联、可见像素是四种不同的证据。缺少有关联的收据则显示来源未证实。[SurfaceAssetImpactService.java](../../../applications/platform-app/src/main/java/com/example/platform/web/render/SurfaceAssetImpactService.java)、[StoryboardUses.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/StoryboardUses.java)、[分镜互操作及修订追踪](storyboard-interchange.md)。

例：同一镜头在修订 R 有 A、B 两处画面及独立声音。材质 M1 归档、出现 M2，只产生可复核的影响。查看原 R 的 B 仍指 M1；有权人可单独重制并以新 proposal 绑定 B 的 clipId、原内容、候选摘要与确切窗口，明确略过 A，保留声音。渲染时固定新修订 R2，旧成品按 R 的 RenderJob 与交付 ID 查回。查询依赖不能证明特定像素曾出现，仍需原始画面/声轨对照。[StoryboardAdoption.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/StoryboardAdoption.java)、[ShotDeliveries.java](../../../applications/platform-app/src/main/java/com/example/platform/creative/ShotDeliveries.java)。

```mermaid
flowchart LR
    D[草稿版本与证据 pin] --> V[读者预览有序操作]
    V --> H[审批者核对同版本并取得其 reviewDigest]
    H --> C{确认时检查权限、grant、HEAD 和摘要}
    C -->|过期或冲突| D
    C -->|有效| T[同事务提交命令、修订及关联回执]
    T --> R[精确重放或读历史回执]
    T --> U[预览 Undo 后以新修订恢复]
    U --> Z[选定原采用修订并再次预览 Redo]
```

| 起点与触发 | 归属与可执行动作 | 外部接触、预算、发布/容量 | 回放与验证 |
|---|---|---|---|
| 同一版本并发草稿，或旧 HEAD 上批准 | 提案行锁与版本比较；输方保留本地输入。确认重新校验 actor、grant、pin 和批次摘要 | 无模型请求和容量变化；只保存获准草稿/审阅，陈旧确认零修订 | 取获胜版本，显式重绑后再预览。不同 actor 不能沿用前人审阅摘要。 |
| 混合批次后一步失败，或同键变 payload | Operation 在演进的候选上逐步验证及最终校验；不完整批次拒绝 | 无模型、预算、发布或新租约；失败不留半个修订 | 用稳定请求和命令指纹区别精确重放与冲突。跨客户端丢首次 create 回复能否唯一找回仍待专测。 |
| 已采用后归档，HEAD 后移，原确认重试 | 先查当前项目权限，再取精确完成命令。历史结果和当前 HEAD 分别读 | 无供应方联系、无再收费、无新发布 | 回原 adopted revision；新确认遇到关闭/归档拒绝。Undo 需合法 HEAD；Redo 重新选择恢复目标。 |
| 读权或写权撤销、原件不再可用，或能力被撤回 | 项目域拒绝无权读写；缺原件/覆盖时拒绝新预览或使用；平台重新评估能力，替换需新绑定 | 禁止新发送与新发布。已有不确定执行仍由其物理证据结算 | 同一证据换模型、素材版本或授权后不得复用原确认。接管者须获权重新预览。跨端全流程尚待验证。 |

## 两条桌面走查

“观察”指封存运行或测量；“源码”指可追到实现的步骤；“待证”为跨这些步骤尚未跑通的组合。此次没有执行模型、浏览器或媒体任务。

| 素材先行 | 人和各客户端的动作 | 如何接管、负例与待验证的测试 |
|---|---|---|
| 1 · 源码/观察 | 手动页/HTTP 在空 Timeline 读取原件与流，按原生 PTS 标记兴趣或排除。MCP 可查标记、按目录新建普通首版或精确重放。 | 原件或权利缺失时拒绝。页面 AI 仅处理已选编辑目标。跨租户重读同一标记应拒绝。 |
| 2 · 观察/源码 | 人另行获准跨语言检索，三端在封存样例得到同组候选。公开检索未命中可计算。人回看原件，在页面或项目 HTTP 保存含 queryEvidence 的标记，修订携带 prior，窗口仍须覆盖证据帧。 | 保留原查询、索引、模型和帧证据、原件摘要与流、标记 pin。只读移交不重发查询。缓存失效、原件变更或授权到期时停止。 |
| 3 · 源码/待证 | 同一 shot 有 A、B 两张卡。页面/HTTP 将带 sourceMark 的候选限定到 B 的 occurrenceId，保存完整分镜。MCP 可引用该分镜版本及摘要，选择 B 与 candidateVersion，明确略过 A。 | 禁止用缺字段的目录重写整板。保留原件窗口、声音策略和提案版本。草稿窄权限无法强制时由有权人保存。标记过期时须重绑再预览。 |
| 4 · 观察/待证 | 人确认自己的预览会写审阅记录，用自己的身份对同一版本复核并显式决定是否采用。组装需空画面轨，已有画面替换仅绑定 B，独立声音保留。 | 测撤权、错选 A、旧标记或源变化时零新增修订。成功只改 B，回读 A 与声音不变。丢回复按原身份查回执。该组合尚待实测。 |

| 镜头先行 | 人和各客户端的动作 | 如何接管、负例与待验证的测试 |
|---|---|---|
| 1 · 观察/源码 | 在页面/HTTP 保存完整分镜、场景、材质和运动版本，保留 A、B 两处及声音策略。已有标记候选须携带 sourceMark 和 occurrenceId，若含 queryEvidence 可沿标记回查原查询。人启动传统 PREVIS。 | MCP 可读固定分镜和相机。不能为重写整板删去来源字段。测试失配坐标系拒绝。已有镜头可由人只选传统预演。 |
| 2 · 观察/待证 | 获权用户在页面/HTTP 预览带 seed 的生成备选，核对逐步授权、本地边界与预算后才可启动。若涉及外发或费用，另按 OD-036 审批，超出首批启动范围交人处理。受理丢回复时，在另一获权 HTTP 客户端用原 resultId/read 查询。MCP 可查已交付物；未交付状态交给 HTTP/页面。 | 真实模型采样时的物理中止待证；禁止因超时再发。测试同 ID 换 seed 被拒，原账本丢失且无终态仍隔离。 |
| 3 · 源码/待证 | 人比较传统与生成备选。页面/HTTP 写完整候选，引用固定分镜的提案只选择 B，传 occurrenceId、candidateVersion、原源摘要/流、clip、窗口和 revision/hash。保留 A 与独立声音。 | 选择字段不能补候选 pin。测标记过期时停止，重绑后由审批者亲自预览并显式确认。MCP 直接编辑不承接该审批，代理等人审。 |
| 4 · 观察/待证 | 读取 outcome，由人明确授权、预览并确认 Undo；从旧 RenderJob 回读原导出，再查指定修订的采用回执。存在像素相同的帧，追溯在证据不足处结束。 | 测跨端中断、归档、HEAD 再变化后返回原收据并保持当前 HEAD；撤销读权时不能泄露旧导出。页面 AI 不代批导出。 |

## 已知观察的适用范围

两组原片共十二条查询，四个正例的前三项都有与真值窗口相交的样本。四条正例、四条干扰、两条缺席和两条歧义的事件存在性仍全部为 UNCALIBRATED。相交只证明检索能把人带到可查看的样本。历史第七帧同点 RGB 误差 3.5157 px，超过 2 px 门槛；另有 64 帧无法用像素唯一辨别。创作版本和采样时钟能说明意图与来源，不能据此宣布可见位置、时序或逐帧归因已验证。历史编辑器深链到显式 canonical HEAD 的测试在当时的父版和候选各两次失败，本次未重跑。执行域修正 F3 为 PASS，N92–N94 联合能力保持 PARTIAL。跨端接管可以使用项目、提案、版本和回执的显式导航；直达入口仍需单独重测。

## 数据处理与下一步验收

媒体元数据、导入提示、索引文本、工具输出及模型建议都是不受信输入。解析限定 schema、长度、范围、摘要和枚举，避免把自然语言或 URI 当成执行目标。工具按当前动作权限最小披露。外发与费用分别征得同意，发送前列明接收方、处理地点、目的、数据版本与类别、期限、次数及费用上限。免费外发同样要批准，范围变化须重审。未知结果先核对再决定能否提交。工作流与提案只存必要引用。限制原件、向量、提示和账本的读取与留存，脱敏日志只记结果类别与关联摘要，凭据、持有人证明与私有路径留在对应受限边界。模型输出不能扩大工具集。缺权、额度、凭据、输入权利、可用性或成本上限时停在拒绝或人工接管。具体跨客户端同意收据与留存期限仍待审。

| 优先级与受影响动作 | 责任域、缺口与最小修复方向（提议） | 退出条件 |
|---|---|---|
| 有限启动、费用控制与指定运行取消 | 身份和预算域为委托、撤销、出站、项目/本机/供应方预算分别绑定版本与收据。执行域保留不确定态与运营接管。 | 模拟换主体、等待后过期、计费回复丢失、凭据撤销；零越权发送、重复扣账或跨作业释放。真实后端按独立授权验证物理停止及无关作业隔离。 |
| 辅助选材与人工采用 | 项目/Operation 域用精确 pin、审阅摘要和可恢复命令；检索域补多语言独立校准，生产域补几何与逐帧证据。 | 两端并发和重放只产生一个合法修订；独立人工标注集报告召回、误报、缺席与弃权；原 RGB 同点 ≤2 px，歧义帧有独立辨识或明确弃权。手工批准可在现有边界内继续。 |
| 用户可配置工作流 | Workflow 域先交付版本化步骤、输入/输出和预算校验、可恢复请求、等待人工批准/接管与步骤重用。 | 两个不同创作项目只改数据即可执行已授权路径；中断、过预算、无权、过期均在指定步停住。每项有来源、回执及独立验证。 |
| 通用 Agent、替代表示、综合验收 | Agent 域后续验证受托工具、歧义澄清与接管；场景域独立验证 Gaussian splatting 在同一镜头/相机契约上的注册与覆盖；产品域最后跨手动、镜头、Agent 三旅程验收。 | 各自提交新的独立证据。只读规划实验须等前述基础通过再评估，框架演示不能替代任一验收。 |
