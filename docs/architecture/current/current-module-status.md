---
status: current
last_verified: 2026-12-30
scope: source-project-navigation
truth_level: implemented
owner: platform
---

# Current Module Status

**CURRENT · 从用户操作找代码**

遇到导出异常，先从同一项目、同一修订开始。下列四步可以区分素材、编辑、渲染和交付问题。

1. [上传与探测](#02-素材接入与存储)。保留请求键，核对 Artifact、流和摘要。遇到拒绝先查[身份](#01-身份项目与访问)与[额度](#10-用量成本与商业功能)。
2. [剪辑、保存与重开](#03-编辑时间线与修订)。对照预览里的剪辑、应用回执里的修订和重开时请求的快照。字幕差异另查[排版](#04-字幕字体与图像)。
3. [按修订提交渲染](#06-渲染提交与执行规划)。跟踪作业和计划标识。无法绑定时查[引擎与插件](#07-媒体引擎与插件)，已经绑定但未启动时查[调度与隔离](#08-调度执行与隔离)。
4. [私有取回](#09-交付通知与发布)。核对交付记录指向的作业与产物，再核对实际返回的长度和摘要。需要还原事件顺序时查[审计](#11-审计可观测性与分析)。

十二组是阅读顺序，每个源工程只列一次主归属。原有十九项职责继续由原组件决定。跨组排查顺着方法调用查下一位责任方。工程边界见[模块依赖图](../03-module-architecture.md)，变更依据见[有效决定](../../governance/OWNER_DECISIONS.md)。

按 [Gradle 设置](../../../settings.gradle.kts)统计，默认构建包含 **42 个源工程**，没有额外可选或保留工程。根工程与隐式父工程 `platform-algorithms` 只参与组织，默认项目模型共 44 项。没有复合构建引入的额外源工程。生成的 jOOQ 类型随 `typed-schema-module` 计一次。存储提供方契约由 storage-module 维护。角色包、部署容器、测试夹具不另算工程。

**TARGET**　中长期希望将默认源工程控制在 30 个以内。每次合并需核对职责、传递依赖、角色包和回滚。远端渲染 Worker 不应因合并获得计费或用量依赖。数量不参与产品验收。

**HISTORICAL**　`marketplace-module`、`federation-query-module`、`scheduler-module`、`cloud-resource-module`、`composite-resource-module`、`config-module`、`datasource-module` 已退出默认工程清单。定时与工作流见第 08 组，当前配置和数据源从第 12 组的装配入口追踪。下方保留早期清单供查旧提交。

### 从业务组到源码目录

[Gradle 设置](../../../settings.gradle.kts)把原有工程名映射到物理目录。选择测试时仍使用原工程名，例如从仓库根运行 `./gradlew :identity-access-module:test --tests '*AuthPermissionVocabularyConsistencyTest'`。

| 要找的代码 | 从这里开始 |
|---|---|
| API、独立 Worker 和发行装配 | [applications](../../../applications) |
| 权限、素材、编辑、渲染、智能辅助、执行、交付和运营 | [modules](../../../modules) 下按业务查找 |
| 插件运行时、FFmpeg 和 BMF | [providers](../../../providers) |
| 共享契约、内核、数据库、配置和算法 | [foundation](../../../foundation)，图算法任务仍用 `:platform-algorithms:graph` |
| 黄金样本和跨工程测试源码 | [testing](../../../testing)，由使用它们的工程发现 |

## 01 身份、项目与访问

**成员能打开项目，为什么不能保存？**

从 [`TimelineProjectAuthorizationService.requireWrite`](../../../applications/platform-app/src/main/java/com/example/platform/security/TimelineProjectAuthorizationService.java) 进入，比较当前登录主体、请求租户与项目。[`RbacAuthorizationDecisionPort.decide`](../../../modules/access/identity-access-module/src/main/java/com/example/platform/identity/app/RbacAuthorizationDecisionPort.java) 判断成员和资源权限，[`ProjectScopeService.resolveForAcceptance`](../../../modules/access/identity-access-module/src/main/java/com/example/platform/identity/app/ProjectScopeService.java) 在受理时核对活动工作区。项目归属由身份域提供，写权限与功能额度分别判定。

先查 [`TimelineProjectAuthorizationServiceTest.tenantMismatchFailsBeforeAuthorizationDecision`](../../../applications/platform-app/src/test/java/com/example/platform/web/render/TimelineProjectAuthorizationServiceTest.java)。路径和会话租户冲突时，授权服务应在进入资源决策前拒绝。再查 [`AccountResourceExecutionAcceptanceTest`](../../../applications/platform-app/src/test/java/com/example/platform/component/workspace/AccountResourceExecutionAcceptanceTest.java) 对历史归属、成员变化和资源回滚的覆盖。

主归属工程　[`identity-access-module`](../../../modules/access/identity-access-module/build.gradle.kts)、[`entitlement-module`](../../../modules/access/entitlement-module/build.gradle.kts)、[`policy-governance-module`](../../../modules/access/policy-governance-module/build.gradle.kts)

## 02 素材接入与存储

**上传成功后，剪辑器为何仍找不到可用视频流？**

在 `platform-app` 先定位 [`SourceMediaUploadController.upload`](../../../applications/platform-app/src/main/java/com/example/platform/web/artifact/SourceMediaUploadController.java)。沿请求键查 Storage 的对象回执，再看 [`ArtifactUploadAdmissionService.prepare`](../../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/infrastructure/ArtifactUploadAdmissionService.java) 的探测结果及 [`ArtifactUploadAdmissionService.admitPrepared`](../../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/infrastructure/ArtifactUploadAdmissionService.java) 的提交。[`MediaProbeNormalizer.normalizeSource`](../../../modules/assets/media-module/src/main/java/com/example/platform/media/domain/probe/MediaProbeNormalizer.java) 解析流事实。Storage 管字节与副本，Artifact 管准入、摘要及版本身份，媒体流标识用于选择具体流。

[`SourceMediaUploadControllerTest.retryAfterStorageInterruptionDoesNotProbeOrChargeFirstAttempt`](../../../applications/platform-app/src/test/java/com/example/platform/web/artifact/SourceMediaUploadControllerTest.java) 覆盖写入中断。恢复时从原键查明已有事实，避免重传或重复扣量。若物理副本失效，进一步核对 [`JdbcStorageObjectAuthorityRepository.findPlacement`](../../../modules/assets/storage-module/src/main/java/com/example/platform/storage/infrastructure/identity/JdbcStorageObjectAuthorityRepository.java)。

主归属工程　[`artifact-module`](../../../modules/assets/artifact-module/build.gradle.kts)、[`media-module`](../../../modules/assets/media-module/build.gradle.kts)、[`storage-module`](../../../modules/assets/storage-module/build.gradle.kts)

## 03 编辑、时间线与修订

**预览正确，保存后重开却回到旧剪辑，先看哪里？**

在 `platform-app` 对照 [`TimelineClipEditOperationController.preview`](../../../applications/platform-app/src/main/java/com/example/platform/web/render/TimelineClipEditOperationController.java) 和 [`TimelineClipEditOperationController.apply`](../../../applications/platform-app/src/main/java/com/example/platform/web/render/TimelineClipEditOperationController.java)。[`TimelineClipEditCommand.toOperationRequest`](../../../modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TimelineClipEditCommand.java) 将编辑意图转换为精确时间和目标。只有应用分支能提交变更。音频路由与画面编排属于创作状态。

在 `timeline-module` 从 [`TimelineRevisionSaveService.saveRevisionForCommand`](../../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionSaveService.java) 跟到 [`TimelineRevisionRepository`](../../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/adapter/TimelineRevisionRepository.java)。对照命令、预期父修订、实际头和固定的 Artifact。重开从 [`TimelineRevisionController.revisionSnapshot`](../../../applications/platform-app/src/main/java/com/example/platform/web/render/TimelineRevisionController.java) 追至 [`TimelineSnapshotService.findOwnedById`](../../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/adapter/TimelineSnapshotService.java)，核对同一项目与租户。[`TimelineRevisionSaveServiceSnapshotIntegrationTest.conflict_leavesNoOrphanSnapshotPayload`](../../../modules/rendering/render-module/src/test/java/com/example/platform/render/app/timeline/TimelineRevisionSaveServiceSnapshotIntegrationTest.java) 检查头冲突后没有孤立快照。

主归属工程　[`operation-module`](../../../modules/editing/operation-module/build.gradle.kts)、[`timeline-module`](../../../modules/editing/timeline-module/build.gradle.kts)、[`audio-module`](../../../modules/editing/audio-module/build.gradle.kts)、[`composition-module`](../../../modules/editing/composition-module/build.gradle.kts)

## 04 字幕、字体与图像

字体净化、覆盖和清单组装在第 06 组的 [render-module 字体包](../../../modules/rendering/render-module/src/main/java/com/example/platform/fontpipeline) 中。原生字体测试使用该工程的 `fontPipelineTest` 任务。

**字幕里一个表情缺失，是字体覆盖还是换行导致的？**

[`SubtitleLayoutController.layout`](../../../applications/platform-app/src/main/java/com/example/platform/web/render/SubtitleLayoutController.java) 先核对项目读权限，再把输出宽度、字体区间和选区交给 [`SubtitleBlockLayout.png`](../../../modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/typography/SubtitleBlockLayout.java)。比较返回的 PNG 与同一字体清单下的布局。[`TechnicalFontResolver.resolve`](../../../modules/rendering/font-text-module/src/main/java/com/example/platform/fonttext/resolution/TechnicalFontResolver.java) 负责按受支持的覆盖范围选字形。图像与色彩处理保留自己的像素语义，字幕原文和时间仍归第 03 组。

[`SubtitleBlockLayoutTest.pinnedEmojiSequencesRenderAndUnsupportedGlyphsAreRejected`](../../../modules/rendering/font-text-module/src/test/java/com/example/platform/fonttext/typography/SubtitleBlockLayoutTest.java) 同时覆盖可显示的组合表情和不支持的字形。后者应明确拒绝。

主归属工程　[`font-text-module`](../../../modules/rendering/font-text-module/build.gradle.kts)、[`color-image-module`](../../../modules/rendering/color-image-module/build.gradle.kts)

## 05 智能辅助与模板

**智能建议已经预览，为何确认时还要再审？**

[`CreativeProposalController.confirm`](../../../applications/platform-app/src/main/java/com/example/platform/web/render/CreativeProposalController.java) 接收指定版本。[`CreativeProposalService.confirm`](../../../applications/platform-app/src/main/java/com/example/platform/creative/CreativeProposalService.java) 核对审阅人、摘要、工作流证据和当前版本头，再把确定的批次交给 Operation。提案服务保存版本与采纳回执。创作素材的镜头和相机引用随版本核对，建议与模板不直接改时间线。

计划变化时应重新预览。[`CreativeProposalDraftTest.missingPlacementTimeOrDuplicatedFieldFailsWithoutChangingAnySourceStep`](../../../applications/platform-app/src/test/java/com/example/platform/creative/CreativeProposalDraftTest.java) 检查缺失时间与重复字段都不会改写原步骤。人工编辑仍从第 03 组进入。


主归属工程　[`ai-module`](../../../modules/intelligence/ai-module/build.gradle.kts)、[`prompt-module`](../../../modules/intelligence/prompt-module/build.gradle.kts)

## 06 渲染提交与执行规划

**导出已返回作业号，是否已经渲染完成？**

在 `platform-app` 从 [`RenderJobSubmissionController.submit`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RenderJobSubmissionController.java) 进入 [`RevisionRenderSubmissionService.submit`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RevisionRenderSubmissionService.java)。它按固定修订授权，调用 [`RenderSubmissionIdempotencyService.reserve`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RenderSubmissionIdempotencyService.java) 和 [`RevisionRenderPlanningAndBindingService.planAndBind`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RevisionRenderPlanningAndBindingService.java)。图算法处理遍历与依赖，规划组件决定执行计划与绑定。[`RenderBoundGraphService.save`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RenderBoundGraphService.java) 持久化绑定输入。

在 `render-module` 从 [`RenderJobRepository.findByIdAndProjectAndTenant`](../../../modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/RenderJobRepository.java) 查实际作业。响应中的 `PLANNED` 只描述受理时计划。同键不同请求应冲突。[`RenderJobSubmissionControllerTest.replayNormalizesFrameRateAndDistinguishesRaster`](../../../applications/platform-app/src/test/java/com/example/platform/config/render/RenderJobSubmissionControllerTest.java) 检查等值帧率与不同画幅。[`RenderJobRepositoryTest.findByIdAndProjectAndTenantRejectsWrongProject`](../../../modules/rendering/render-module/src/test/java/com/example/platform/render/infrastructure/RenderJobRepositoryTest.java) 检查跨项目拒读。

主归属工程　[`render-module`](../../../modules/rendering/render-module/build.gradle.kts)、[`render-plan-contracts`](../../../foundation/contracts/render-plan-contracts/build.gradle.kts)、[`media-capability-contracts`](../../../foundation/contracts/media-capability-contracts/build.gradle.kts)、[`media-execution-plan-module`](../../../modules/rendering/media-execution-plan-module/build.gradle.kts)、[`platform-algorithms/graph`](../../../foundation/platform-algorithms/graph/build.gradle.kts)

## 07 媒体引擎与插件

**插件已安装，为什么仍不能执行渲染？**

[`ProviderPluginHost.loadAndStart`](../../../providers/provider-plugin-runtime-module/src/main/java/com/example/platform/providerplugin/ProviderPluginHost.java) 负责可信加载，[`ProviderPluginHost.catalog`](../../../providers/provider-plugin-runtime-module/src/main/java/com/example/platform/providerplugin/ProviderPluginHost.java) 提供已登记的类型化贡献。[`FfmpegProviderPluginContribution.createRuntimeBinding`](../../../providers/ffmpeg-provider-module/src/main/java/com/example/platform/ffmpeg/FfmpegProviderPluginContribution.java) 核对可执行文件和字体分发，错配时拒绝绑定。BMF 引擎与 [`BmfProviderExtension`](../../../providers/bmf-provider-plugin-module/src/main/java/com/example/platform/bmfprovider/BmfProviderExtension.java) 桥接分别保留。平台契约决定能力，插件提供实现，业务接口不接收具体实现身份。

[`ProviderPluginHostLifecycleTest.load_failure_stops_and_unloads_pf4j_and_clears_partial_typed_catalog`](../../../providers/provider-plugin-runtime-module/src/test/java/com/example/platform/providerplugin/ProviderPluginHostLifecycleTest.java) 验证加载失败后的回收。FFmpeg 和 BMF 的契约分别查 [`FfmpegProviderPluginContributionTest`](../../../providers/ffmpeg-provider-module/src/test/java/com/example/platform/ffmpeg/FfmpegProviderPluginContributionTest.java) 与 [`BmfCpuProviderContractTest`](../../../providers/bmf-provider-module/src/test/java/com/example/platform/bmf/BmfCpuProviderContractTest.java)。

主归属工程　[`provider-plugin-runtime-module`](../../../providers/provider-plugin-runtime-module/build.gradle.kts)、[`ffmpeg-provider-module`](../../../providers/ffmpeg-provider-module/build.gradle.kts)、[`bmf-provider-module`](../../../providers/bmf-provider-module/build.gradle.kts)、[`bmf-provider-plugin-module`](../../../providers/bmf-provider-plugin-module/build.gradle.kts)

## 08 调度、执行与隔离

**作业已入队，工作进程为什么没有产出？**

从 [`RenderJobDispatchService.tryDispatch`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RenderJobDispatchService.java) 查作业锁、派发意图和截止时间。[`TemporalRenderJobWorkflowStarter.start`](../../../applications/platform-app/src/main/java/com/example/platform/config/render/TemporalRenderJobWorkflowStarter.java) 用固定工作流身份发起调度。派发记录由渲染域保留，Worker Fabric 管领取、租约与执行回执，[`SandboxRuntimeCommandExecutor.execute`](../../../modules/execution/worker-fabric-module/src/main/java/com/example/platform/workerfabric/domain/providernative/SandboxRuntimeCommandExecutor.java) 负责受限执行。远端渲染与沙箱进程各有独立角色。

[`TemporalRenderJobWorkflowStarterTest.missingTemporalClientFailsClosed`](../../../applications/platform-app/src/test/java/com/example/platform/config/render/TemporalRenderJobWorkflowStarterTest.java) 区分服务不可用和已启动。即使进程返回零，缺少输出仍须拒绝，见 [`SandboxRuntimeCommandExecutorTest.exit_zero_without_candidate_bytes_cannot_reach_output_staging_or_completion`](../../../modules/execution/worker-fabric-module/src/test/java/com/example/platform/workerfabric/domain/providernative/SandboxRuntimeCommandExecutorTest.java)。

如果工作流已经受理却没有步骤回执，先用 [`WorkflowDispatch.ensureStarted`](../../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowDispatch.java) 对照[独立工作流角色](../../../applications/platform-app/src/main/resources/application-workflow-worker.yml)。镜头交付和创作计划各有指定队列。普通计划发往 `workflow-process`，由同一独立工作流角色登记等待、步骤和终态。该角色不能代替成员执行时间线编辑。API 只发起请求，不能开启监听。检查[实际装配](../../../applications/platform-app/src/test/java/com/example/platform/runtime/WorkflowProductionAssemblyTest.java)和[角色限制](../../../applications/platform-app/src/main/java/com/example/platform/runtime/PlatformRuntimeRoleGuard.java)，避免因缺少回执重复提交。

主归属工程　[`workflow-module`](../../../modules/execution/workflow-module/build.gradle.kts)、[`worker-fabric-module`](../../../modules/execution/worker-fabric-module/build.gradle.kts)、[`remote-render-worker`](../../../applications/remote-render-worker/build.gradle.kts)、[`sandbox-isolation-module`](../../../modules/execution/sandbox-isolation-module/build.gradle.kts)、[`sandbox-worker`](../../../applications/sandbox-worker/build.gradle.kts)

## 09 交付、通知与发布

**收到了完成通知，为什么还是不能下载成片？**

分三步检查，分别保留结果。

1. [`NotificationEventHandler.handle`](../../../modules/delivery/delivery-module/src/main/java/com/example/platform/notification/app/NotificationEventHandler.java) 处理事件。用 [`NotificationEventHandlerTest.handlePersistsEventAndRefusesUnaddressedDelivery`](../../../modules/delivery/delivery-module/src/test/java/com/example/platform/notification/app/NotificationEventHandlerTest.java) 核对缺少可信收件人时的处理。通知、出站事件与社交发布均不能授予下载权。
2. 从 [`ProjectDeliveryController.result`](../../../modules/delivery/delivery-module/src/main/java/com/example/platform/delivery/api/ProjectDeliveryController.java) 进入 [`DeliveryService.result`](../../../modules/delivery/delivery-module/src/main/java/com/example/platform/delivery/app/DeliveryService.java)，核对项目权限、源作业和交付记录选中的 Artifact。[`DeliveryServiceTest.readyRecordCannotBypassArtifactRevocation`](../../../modules/delivery/delivery-module/src/test/java/com/example/platform/delivery/app/DeliveryServiceTest.java) 检查已撤权的产物。
3. 从 [`ArtifactContentController.content`](../../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/api/ArtifactContentController.java) 查 [`ArtifactContentReadService.read`](../../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/infrastructure/ArtifactContentReadService.java)，核对租户、项目、作业、当前副本和实际字节。[`ArtifactContentReadTest.wrongLengthOrDigestIsNotDisclosedEvenIfStorageClaimsVerification`](../../../modules/assets/artifact-module/src/test/java/com/example/platform/artifact/app/ArtifactContentReadTest.java) 检查长度或摘要错误时拒绝返回。

主归属工程　[`delivery-module`](../../../modules/delivery/delivery-module/build.gradle.kts)、[`social-publish-module`](../../../modules/delivery/social-publish-module/build.gradle.kts)、[`outbox-event-module`](../../../modules/delivery/outbox-event-module/build.gradle.kts)

## 10 用量、成本与商业功能

**上传重试后，怎样确认额度只扣了一次？**

沿第 02 组的请求键查 [`CommercialAdmissionService.decideForAcceptance`](../../../modules/access/entitlement-module/src/main/java/com/example/platform/entitlement/app/CommercialAdmissionService.java)、[`QuotaUsageAuthority.execute`](../../../modules/access/entitlement-module/src/main/java/com/example/platform/entitlement/app/QuotaUsageAuthority.java) 和 [`QuotaUsageJdbcRepository.apply`](../../../modules/access/entitlement-module/src/main/java/com/example/platform/entitlement/infrastructure/QuotaUsageJdbcRepository.java)。额度归第 01 组的权益服务，按主体、周期和操作键核对回执。[`UsageBillingController.listUsage`](../../../modules/operations/billing-module/src/main/java/com/example/platform/billing/api/UsageBillingController.java) 按租户读取计量记录。核对成本时保留原始观测、单位和计量规则版本。

[`QuotaUsageAuthorityPostgresTest.concurrentDuplicateKeyHasOneAuditRowAndOneCommittedResult`](../../../modules/access/entitlement-module/src/test/java/com/example/platform/entitlement/app/QuotaUsageAuthorityPostgresTest.java) 验证并发同键。载荷改变时应拒绝，见 [`QuotaUsageAuthorityPostgresTest.reusedIdempotencyKeyWithDifferentSemanticPayloadFailsClosed`](../../../modules/access/entitlement-module/src/test/java/com/example/platform/entitlement/app/QuotaUsageAuthorityPostgresTest.java)。商城、购物车、新结账、公开取消订阅和周期扣款入口已退出。商城与支付工程已退出默认构建和角色包。原迁移保留。

主归属工程　[`usage-contract-module`](../../../foundation/contracts/usage-contract-module/build.gradle.kts)、[`billing-module`](../../../modules/operations/billing-module/build.gradle.kts)

## 11 审计、可观测性与分析

**如何查明一次操作为何被拒，又避免泄露敏感信息？**

从 [`AuditQueryController.getRecord`](../../../modules/operations/audit-compliance-module/src/main/java/com/example/platform/audit/api/AuditQueryController.java) 进入 [`AuditQueryService.findById`](../../../modules/operations/audit-compliance-module/src/main/java/com/example/platform/audit/app/AuditQueryService.java)。核对事件时间、动作、资源与主体，查看 [`AuditService.record`](../../../modules/operations/audit-compliance-module/src/main/java/com/example/platform/audit/app/AuditService.java) 留下的事实和 [`AuditQueryService.sanitizePayload`](../../../modules/operations/audit-compliance-module/src/main/java/com/example/platform/audit/app/AuditQueryService.java) 的输出。可观测性用于定位请求，统计分析不决定权限或结算。

[`AuditQueryServiceTest.findById_notFound_returnsEmpty`](../../../modules/operations/audit-compliance-module/src/test/java/com/example/platform/audit/app/AuditQueryServiceTest.java) 检查不存在的记录，[`AuditQueryServiceTest.sanitizePayload_redactsSensitiveKeys`](../../../modules/operations/audit-compliance-module/src/test/java/com/example/platform/audit/app/AuditQueryServiceTest.java) 检查敏感字段脱敏。

主归属工程　[`observability-module`](../../../modules/operations/observability-module/build.gradle.kts)、[`audit-compliance-module`](../../../modules/operations/audit-compliance-module/build.gradle.kts)、[`audit-contract-module`](../../../foundation/contracts/audit-contract-module/build.gradle.kts)、[`user-analytics-module`](../../../modules/operations/user-analytics-module/build.gradle.kts)

## 12 应用装配与共享基础

**相同的代码在一种启动方式下可用，另一种为什么拒绝启动？**

从 [`PlatformApplication.main`](../../../applications/platform-app/src/main/java/com/example/platform/PlatformApplication.java) 找到应用装配，再按[启动配置](current-startup-profiles.md)核对角色、条件 Bean 和分发包。[`ProductionSafetyValidator.validateProductionReadiness`](../../../applications/platform-app/src/main/java/com/example/platform/production/ProductionSafetyValidator.java) 负责启动前检查。共享内核提供基础类型，生成的数据库类型由[迁移基线](../../database/flyway-migration-baseline.md)约束，密钥配置留在受控环境。

[`ProductionSafetyValidatorTest.failsWhenJwtUsesInsecureDefault`](../../../applications/platform-app/src/test/java/com/example/platform/production/ProductionSafetyValidatorTest.java) 验证不安全的默认值被拒绝。排障记录只需检查结果和配置项名。

主归属工程　[`platform-app`](../../../applications/platform-app/build.gradle.kts)、[`platform-distribution`](../../../applications/platform-distribution/build.gradle.kts)、[`shared-kernel`](../../../foundation/shared-kernel/build.gradle.kts)、[`typed-schema-module`](../../../foundation/typed-schema-module/build.gradle.kts)、[`secrets-config-module`](../../../foundation/secrets-config-module/build.gradle.kts)

---

> Treat the June 2026 inventory below as historical context. Check the [current handoff](../governance/project-state/current-state.yaml) and [capability lookup](../ARCHITECTURE_AND_CAPABILITIES.md) before reuse.

> **Last validated:** 2026-06-22 (Source of Truth Validation)

## 当前范围与退役判断

[模块图](../03-module-architecture.md)按构建和入口拆分，依赖约束见 [Owner 决定](../../governance/OWNER_DECISIONS.md)。下方 2026-06 的统计只描述当时的快照。

| 候选处理 | 依据与保留条件 |
|---|---|
| 能力查询与插件注册 | 渲染计划、工作流和组合读取 media-capability-contracts。provider-plugin-runtime-module 负责注册、验证兼容性、加载和失败清理。API 与独立 Worker 使用各自的宿主实例 |
| 聊天能力 | 保留路由和租户密钥管理。无可用模型时明确拒绝。测试替身不参与生产装配 |
| AiTimelineProposalService 与 TimelinePatchApplicationService | 前者执行内存变换，后者仍有持久化方法及集成测试。两个包均为公开 NamedInterface。保留接口待 Owner 逐项决定。新写入只允许共享提案和 Operation，检查所有新增调用点 |
| FFmpeg、复合资源、远端及沙箱 Worker | 打包、服务加载、独立进程与外部模板不能由主应用依赖图排除。逐一验证消费者和历史引用后再裁定。缺少模型实现时拒绝生成请求 |

## Module Status Overview (historical)

| Module | Gradle Module | Modulith Type | Test Coverage | Status | Notes |
|--------|---------------|---------------|---------------|--------|-------|
| shared-kernel | `shared-kernel` | OPEN | — | ✅ Stable | Root dependency, no outgoing deps |
| platform-app | `platform-app` | — | 42% | ✅ Stable | Composition root, depends on all 35 |
| render-module | `render-module` | CLOSED | 26% | ✅ Stable | Largest module (600 main files), 7+ active providers (FFmpeg, GStreamer, MLT, Remotion, GPAC, OFX, Natron) |
| workflow-module | `workflow-module` | CLOSED | — | ⚠️ Disabled (preview) | Temporal workflows, disabled in preview |
| ai-module | `ai-module` | CLOSED | — | ⚠️ Isolated | Not in platform-app runtime path |
| notification-module | `notification-module` | CLOSED | — | ✅ Stable | Multi-channel notifications |
| storage-module | `storage-module` | CLOSED | — | ✅ Stable | S3-compatible object storage |
| delivery-module | `delivery-module` | CLOSED | — | ⚠️ Disabled (preview) | SFTP/SMB/WebDAV delivery |
| prompt-module | `prompt-module` | CLOSED | — | ✅ Stable | Prompt template management |
| config-module | `config-module` | CLOSED | **0%** | ⚠️ No tests | Zero test files |
| cloud-resource-module | `cloud-resource-module` | CLOSED | 11% | ⚠️ Stub | Stub provider only |
| secrets-config-module | `secrets-config-module` | CLOSED | — | ⚠️ Disabled (preview) | Vault integration disabled by default |
| datasource-module | `datasource-module` | CLOSED | — | ✅ Stable | Multi-datasource routing |
| observability-module | `observability-module` | CLOSED | — | ✅ Stable | Sentry + OpenTelemetry |
| outbox-event-module | `outbox-event-module` | CLOSED | — | ⚠️ Disabled (preview) | Dispatcher disabled in preview |
| audit-compliance-module | `audit-compliance-module` | CLOSED | — | ✅ Stable | Audit logging |
| scheduler-module | `scheduler-module` | CLOSED | 14% | ⚠️ Disabled (preview) | In-memory only, scheduling disabled |
| identity-access-module | `identity-access-module` | CLOSED | 34% | ✅ Stable | IAM, authz, user management |
| quota-billing-module | `quota-billing-module` | CLOSED | 13% | ⚠️ Low coverage | Quota tracking |
| commerce-module | `commerce-module` | CLOSED | — | ⚠️ Disabled (preview) | Commerce/order management |
| payment-module | `payment-module` | CLOSED | 10% | ⚠️ Disabled (preview) | Stripe/Hyperswitch |
| billing-module | `billing-module` | CLOSED | — | ✅ Stable | Billing/invoicing |
| entitlement-module | `entitlement-module` | CLOSED | — | ✅ Stable | Feature entitlement/quota profiles |
| policy-governance-module | `policy-governance-module` | CLOSED | 51% | ✅ Stable | Policy rules, feature flags |
| artifact-catalog-module | `artifact-catalog-module` | CLOSED | — | ✅ Stable | Artifact/media catalog |
| sandbox-runtime-module | `sandbox-runtime-module` | CLOSED | — | ⚠️ Disabled (preview) | Isolated (no shared-kernel) |
| sandbox-worker | `sandbox-worker` | — | 14% | ⚠️ Disabled (preview) | Separate deployable |
| federation-query-module | `federation-query-module` | CLOSED | 40% | ⚠️ Disabled (preview) | GraphQL gateway, highest fan-in (12 deps) |
| user-analytics-module | `user-analytics-module` | CLOSED | — | ✅ Stable | 授权报表与自然语言查询 |
| remote-render-worker | `remote-render-worker` | — | 13% | ✅ Stable | Separate deployable |
| social-publish-module | `social-publish-module` | CLOSED | 3% | ⚠️ Missing package-info | No `@ApplicationModule` declaration |
| product-layer-module | `product-layer-module` | CLOSED | — | ✅ Stable | Product layer |

---

## Status Summary

### By Status

| Status | Count | Modules |
|--------|-------|---------|
| ✅ Stable | 15 | shared-kernel, platform-app, render-module, notification-module, storage-module, prompt-module, datasource-module, observability-module, audit-compliance-module, identity-access-module, billing-module, entitlement-module, policy-governance-module, artifact-catalog-module, user-analytics-module, remote-render-worker, product-layer-module |
| ⚠️ Disabled (preview) | 9 | workflow-module, delivery-module, outbox-event-module, scheduler-module, commerce-module, payment-module, sandbox-runtime-module, sandbox-worker, federation-query-module |
| ⚠️ Low Coverage | 3 | quota-billing-module, config-module, cloud-resource-module |
| ⚠️ Structural Issue | 1 | social-publish-module (missing `@ApplicationModule`) |

### Test Coverage Distribution

| Coverage Range | Modules |
|---------------|---------|
| > 40% | policy-governance (51%), platform-app (42%), federation-query (40%) |
| 20–40% | identity-access (34%), render-module (26%) |
| 10–20% | scheduler (14%), sandbox-worker (14%), remote-render-worker (13%), quota-billing (13%), cloud-resource (11%) |
| < 10% | payment (10%), social-publish (3%) |
| 0% | config-module |

---

## Modulith Boundary Status

| Check | Status | Details |
|-------|--------|---------|
| `ModularityTest` | ✅ PASS | Re-enabled, zero-tolerance assertion |
| Registered violations | 2 | `identity → artifact`, `identity → storage` (in `ALLOWED_VIOLATIONS`) |
| Unregistered violations | 0 | None |
| `package-info.java` | 29/30 | `social-publish-module` missing |

---

## Cross-Module Dependencies (Non-trivial)

| From | To | Type | Status |
|------|----|------|--------|
| render-module | ai-module | `api`, `domain` | ✅ Allowed |
| render-module | storage-module | `api`, `domain` | ✅ Allowed |
| workflow-module | policy-governance-module | `feature-flags` | ✅ Allowed |
| identity-access | entitlement, artifact-catalog, storage | Mixed | ⚠️ Registered debt (8 entries) |
| federation-query | 12 modules | Highest fan-in | ✅ Allowed (declared) |

---

## References

- [Module Architecture](../03-module-architecture.md)
- [Platform Fact Gathering Report](../platform-fact-gathering-report.md)
- [Backend-first Stabilization Plan](../backend-first-stabilization-plan.md)
- [Capability Opening Blueprint](../blueprint/capability-opening-blueprint.md)
- [Capability Opening Roadmap](../../roadmap/capability-opening-roadmap.md)

---

## Capability Opening Status

> **Note:** The capability opening model is blueprint only. See [Capability Opening Blueprint](../blueprint/capability-opening-blueprint.md) for target architecture.

| Component | Status | Notes |
|-----------|--------|-------|
| Capability opening model | Blueprint only | Not implemented |
| Contract skeleton | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/` |
| Registry skeleton | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/registry/` |
| Event contracts | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/event/` |
| Hook contracts | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/hook/` |
| Formal SystemAction registry | ⚠️ Skeleton only | Registry exists, runtime execution not implemented |
| Automation flow engine | ❌ Not implemented | No workflow execution engine |
| ExtensionPoint SPI | ⚠️ Skeleton only | Registry exists, runtime execution not implemented |
| ExtensionProvider registry | ⚠️ Skeleton only | Registry exists, provider invocation not implemented |
| EventType registry | ⚠️ Skeleton only | Registry exists, event bus not implemented |
| HookPoint registry | ⚠️ Skeleton only | Registry exists, hook runtime not implemented |
| Flow validation skeleton | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/validation/` |
| Flow validation rules | ✅ Implemented | Validates registry references, cycles, disconnected nodes |
| Built-in SystemAction catalog | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/action/` |
| Built-in action metadata | ✅ Implemented | 12 metadata-only actions (render, media, artifact, review, notification, webhook) |
| Execution skeleton | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/execution/` |
| Validating executor | ✅ Implemented | Validates requests, supports dry-run, returns NOT_IMPLEMENTED for real execution |
| AutomationFlow dry-run executor | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/flow/` |
| Dry-run capabilities | ✅ Implemented | Validates flows, produces traces, dry-runs ACTION nodes, marks non-runtime nodes |
| Execution trace model | ✅ Implemented | `foundation/shared-kernel/src/main/java/com/example/platform/shared/capability/trace/` |
| Dry-run trace mapper | ✅ Implemented | Converts dry-run results to explain-plan traces |
| Explain-plan concept | ✅ Implemented | Dry-run traces show what flow would do before execution |
| Event bus | ❌ Not implemented | Contracts only |
| Hook runtime | ❌ Not implemented | Contracts only |
| Connector marketplace | ❌ Not implemented | No marketplace infrastructure |
| Plugin marketplace | ❌ Not implemented | No marketplace infrastructure |
| Sandbox runtime | ❌ Not implemented | Stub only |
| BYOK/custom AI provider | ❌ Roadmap | Not in platform-app runtime |
| Plugin security sandbox | ❌ Not implemented | No Wasm/container isolation |
| Temporal integration | ✅ Implemented | workflow-module (20 files): RenderWorkflow, RenderPipelineWorkflow, activities, adapters |
| LiteFlow integration | ✅ Implemented | render-module (7 files): LiteFlow nodes for subtitle burn-in, policy routing |


## Render Module Status (2026-07-07)

| Component | Status |
|-----------|--------|
| Provider Config | ACTIVE |
| FFmpeg Provider | ENABLED |
| Execution Validation | PENDING |
| Artifact Validation | PENDING |
| OpenCue Worker | NOT STARTED |
