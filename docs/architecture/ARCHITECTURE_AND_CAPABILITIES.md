# 架构与能力检索

按用户操作查找入口、判断和测试，请先看[十二组开发导航](current/current-module-status.md)。本页补充跨组调用路径，使用前核对所选版本。

## 从哪里恢复工作

查看 [LikeC4 架构图](https://r2.scribe.cc.cd/architecture/maps/latest/index.html)、[模型源文件](https://r2.scribe.cc.cd/architecture/maps/likec4/media-platform.likec4) 和 [JSON 导出](https://r2.scribe.cc.cd/architecture/maps/latest/exports.json) 时，请核对生成版本。图表仅供导航，当前行为以源码和可执行契约为准。

核对产品提交、树和集成回执。当前任务和候选另查外部委托与封存证据。外部任务或候选须按实际记录核定。

[AGENTS.md](../../AGENTS.md) · [OWNER_DECISIONS.md](../governance/OWNER_DECISIONS.md) · [current-state.yaml](governance/project-state/current-state.yaml) · [creation-capabilities.md](governance/project-state/creation-capabilities.md) · [creation-roadmap.md](governance/project-state/creation-roadmap.md)

按 OD 编号查决定原文。creation_handoff 的 integrated_commit 对应已核产品，integrated_main_commit 保留历史治理回执。分别核对当前主线、外部委托、候选和发布证据。

新检出可按需参考 [VS Code 配置示例](../../.vscode/settings.example.json)。升级前先保护自己的 settings.json，保留个人文件，不能用示例覆盖。

物化媒体的身份和生命周期归 Artifact 管理，存储负责字节和位置。[OD-040](../governance/OWNER_DECISIONS.md#od-040-materialized-media) 规定，剪辑须锁定 Artifact、内容摘要、流和源区间。查找素材用 ArtifactSourceCatalog，技术事实查 ArtifactSourceFacts。换源须通过授权的 Operation 预览和确认，交付下载由 Delivery 鉴权。历史记录按原版本验证，未核实的引用保持隔离。

使用真实素材前，按[真实素材验证指南](../dev/verify.md#real-media-fixtures)核对使用权限、时间映射和验证范围。

## 怎样选取或上传素材

SourceBrowser 的 upload 和 selectSource 更新素材选择。语义查询另见下节。

[SourceBrowser.tsx](../../frontend/src/product/timeline/SourceBrowser.tsx) · [NleWorkspace.tsx](../../frontend/src/product/timeline/NleWorkspace.tsx)

## 怎样按语义找画面

网页 semanticSearch 经 sessionBoundRequest 和 versionlessApi 调用 HTTP search。MCP 另由 source.semanticSearch 分派。两者汇入 SemanticSourceSearch，查 cachedQuery 和冷读文件操作。未命中不授予计算权限。

[SourceInterestPanel.tsx](../../frontend/src/product/storyboard/SourceInterestPanel.tsx) · [oidc-transport.ts](../../frontend/src/api/oidc-transport.ts) · [versionless-api.ts](../../frontend/src/api/app/versionless-api.ts) · [SemanticSourceController.java](../../applications/platform-app/src/main/java/com/example/platform/web/render/SemanticSourceController.java) · [McpCreativeProposals.java](../../applications/platform-app/src/main/java/com/example/platform/web/media/McpCreativeProposals.java) · [SemanticSourceSearch.java](../../applications/platform-app/src/main/java/com/example/platform/creative/SemanticSourceSearch.java) · [LocalSemanticQueryRunner.java](../../applications/platform-app/src/main/java/com/example/platform/creative/LocalSemanticQueryRunner.java) · [query_semantic_index.py](../../scripts/workflows/analysis/query_semantic_index.py) · [SemanticSourceSearchTest.java](../../applications/platform-app/src/test/java/com/example/platform/creative/SemanticSourceSearchTest.java)

语音识别从 [AssetSemanticMetadataService](../../modules/rendering/render-module/src/main/java/com/example/platform/render/app/asset/AssetSemanticMetadataService.java) 的 `evaluate` 查租户、项目、源摘要和待处理状态。[AssetEnrichmentService](../../modules/rendering/render-module/src/main/java/com/example/platform/render/app/asset/AssetEnrichmentService.java) 的 `analyze` 选择能力并核对返回版本。未匹配时返回 `CAPABILITY_UNAVAILABLE`，见 [AssetEnrichmentServiceTest](../../modules/rendering/render-module/src/test/java/com/example/platform/render/app/asset/AssetEnrichmentServiceTest.java) 的 `missingOrUnsupportedDoesNotComplete`。核实 OD-015、OD-022 所需授权、实际执行和 `completeEnrichment` 的提交结果后，才能认定转录成功。

## 怎样定位已存对白

TimelineMediaPreview 用 subtitleIndex、queryText 查找，pickRange 把选区带回 NleWorkspace。DialogueRange 使用 rangePlan 准备编辑。选择台词既未转录也未提交。

[TimelineMediaPreview.tsx](../../frontend/src/product/timeline/TimelineMediaPreview.tsx) · [subtitle-cues.ts](../../frontend/src/product/timeline/subtitle-cues.ts) · [NleWorkspace.tsx](../../frontend/src/product/timeline/NleWorkspace.tsx) · [SubtitleEdit.tsx](../../frontend/src/product/timeline/SubtitleEdit.tsx) · [edit-suggestion-batch.ts](../../frontend/src/product/timeline/edit-suggestion-batch.ts) · [subtitle-cues.test.ts](../../frontend/src/product/timeline/subtitle-cues.test.ts)

## 怎样只替换第二处镜头

通过 [相机与运动版本](current/versioned-camera-motion.md) 和 [分镜及素材来源](current/creative-source-production.md) 查固定版本。StoryboardLibrary 读取分镜，ShotProduction 管镜头生成，StoryboardAdoption 按出现位置绑定候选。CreativeProposalService 预览提案，确认后通过 Operation 批次写入时间线。

GenerationPanel 管候选状态。用 PicturePair 比较，在 ShotRenditionEdit 核对 placement 对应的 clipId、素材版本、摘要和修订基线。

[GenerationPanel.tsx](../../frontend/src/product/storyboard/GenerationPanel.tsx) · [ShotRenditionEdit.tsx](../../frontend/src/product/timeline/ShotRenditionEdit.tsx) · [GenerationPanel.test.tsx](../../frontend/src/product/storyboard/GenerationPanel.test.tsx) · [ShotRendition.java](../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/contract/ShotRendition.java)

3D、机位与运镜先查[版本化相机](current/versioned-camera-motion.md)。静帧、预演与传统渲染都要核对产物和权限。[PictureUpdate](../../frontend/src/product/timeline/PictureUpdate.tsx) 的序号和有理时间帮助定位，写入绑定单个 clipId。沿 [ConfirmedClipEdit](../../frontend/src/product/timeline/ConfirmedClipEdit.tsx) 查预览、确认与同批次恢复。拒绝和过期选择见 [PictureUpdate.test](../../frontend/src/product/timeline/PictureUpdate.test.tsx)。

## 怎样确认编辑并恢复丢失的回复

共享提案经明确采用进入 Operation。批量入口区分 preview 与 apply，检查 commit、replayCompleted 及目标域。通过 TimelineRevisionCommands 区分普通保存、恢复和无变化回执，核验预期 HEAD。

[CreativeProposalService.java](../../applications/platform-app/src/main/java/com/example/platform/creative/CreativeProposalService.java) · [TimelineBatchOperationController.java](../../applications/platform-app/src/main/java/com/example/platform/web/render/TimelineBatchOperationController.java) · [CanonicalBatchInvocationService.java](../../modules/editing/operation-module/src/main/java/com/example/platform/operation/application/CanonicalBatchInvocationService.java) · [TimelineBatchTargetDomain.java](../../modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TimelineBatchTargetDomain.java) · [TimelineRevisionCommands.java](../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineRevisionCommands.java) · [TimelineRevisionSaveService.java](../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionSaveService.java) · [TimelineRevisionSaveServiceIntegrationTest.java](../../modules/rendering/render-module/src/test/java/com/example/platform/render/app/timeline/TimelineRevisionSaveServiceIntegrationTest.java)

## 怎样加带声音的转场

先查 TransitionCompositionRecipe.preview、定义版本、实例参数和关键帧。核对 MediaTime、FrameRate、显式路由与混音。另查 bind 的拒绝条件并验证实际导出。

[TransitionCompositionRecipe.java](../../modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TransitionCompositionRecipe.java) · [TransitionCompositionRecipeTest.java](../../modules/editing/operation-module/src/test/java/com/example/platform/operation/application/TransitionCompositionRecipeTest.java) · [EffectDefinitionVersionRegistry.java](../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectDefinitionVersionRegistry.java) · [EffectInstance.java](../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectInstance.java) · [TransitionInstance.java](../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/transition/TransitionInstance.java) · [EffectKeyframe.java](../../modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/EffectKeyframe.java) · [MediaTime.java](../../foundation/shared-kernel/src/main/java/com/example/platform/shared/time/MediaTime.java) · [FrameRate.java](../../foundation/shared-kernel/src/main/java/com/example/platform/shared/time/FrameRate.java) · [FrameRateTest.java](../../modules/rendering/render-module/src/test/java/com/example/platform/render/domain/timeline/semantics/time/FrameRateTest.java) · [AudioRoute.java](../../modules/editing/audio-module/src/main/java/com/example/platform/audio/domain/mix/AudioRoute.java) · [AudioMix.java](../../modules/editing/audio-module/src/main/java/com/example/platform/audio/domain/mix/AudioMix.java) · [ProviderBindingEntryService.java](../../modules/rendering/media-execution-plan-module/src/main/java/com/example/platform/execution/binding/ProviderBindingEntryService.java) · [ProviderBindingEntryServiceTest.java](../../modules/rendering/media-execution-plan-module/src/test/java/com/example/platform/execution/binding/ProviderBindingEntryServiceTest.java)

按 OD-023、OD-024、OD-027 从定义版本查参数键、类型、插值与能力要求。按实例和时间基核对预览与成片，分开音轨路由与自动化。对照 [AudioMixOperationPlanningTest](../../modules/rendering/render-module/src/test/java/com/example/platform/render/domain/renderplan/AudioMixOperationPlanningTest.java) · [BmfAudioGainSampleAlignmentTest](../../providers/bmf-provider-module/src/test/java/com/example/platform/bmf/BmfAudioGainSampleAlignmentTest.java) · [BmfVideoEffectTransitionGraphTest](../../providers/bmf-provider-module/src/test/java/com/example/platform/bmf/BmfVideoEffectTransitionGraphTest.java)。

## 怎样复用模板和私有素材

- Template / 模板。[EditorialTemplateController](../../applications/platform-app/src/main/java/com/example/platform/web/render/EditorialTemplateController.java) 调 [EditorialTemplatePlanner](../../modules/editing/operation-module/src/main/java/com/example/platform/operation/application/EditorialTemplatePlanner.java) 解析角色与参数。规划不提交编辑。渲染域另有 [TemplateDefinition](../../modules/rendering/render-module/src/main/java/com/example/platform/render/domain/template/TemplateDefinition.java)。应用按场景呈现结果。检查 [EditorialTemplatePlannerTest](../../modules/editing/operation-module/src/test/java/com/example/platform/operation/application/EditorialTemplatePlannerTest.java)。
- Creative Pack / 创作包。OD-025、OD-026 区分组合与分发。查 [EffectPackController](../../applications/platform-app/src/main/java/com/example/platform/web/effects/EffectPackController.java) 的实际范围，可执行实现另核准入。[WorkflowPackages](../../applications/platform-app/src/main/java/com/example/platform/creative/WorkflowPackages.java) 管工作流私有复用，接收项目重新绑定依赖，核对 [WorkflowPackagesTest](../../applications/platform-app/src/test/java/com/example/platform/web/render/WorkflowPackagesTest.java)。

## 怎样核对身份和用量

先核验会话主体、租户和资源权限。租户管理员通过 [UsageBillingController.listUsage](../../modules/operations/billing-module/src/main/java/com/example/platform/billing/api/UsageBillingController.java) 按计量项核对用量。普通成员的使用资格由成员关系、授权和额度决定。核对跨租户拒绝用例见 [UsageBillingControllerTenantTest](../../modules/operations/billing-module/src/test/java/com/example/platform/billing/api/UsageBillingControllerTenantTest.java)。

[CanonicalActorResolver.java](../../modules/access/identity-access-module/src/main/java/com/example/platform/identity/api/authorization/CanonicalActorResolver.java) · [ProjectScopeQueries.java](../../modules/access/identity-access-module/src/main/java/com/example/platform/identity/api/project/ProjectScopeQueries.java) · [RbacAuthorizationDecisionPort.java](../../modules/access/identity-access-module/src/main/java/com/example/platform/identity/app/RbacAuthorizationDecisionPort.java) · [TimelineProjectAuthorizationService.java](../../applications/platform-app/src/main/java/com/example/platform/security/TimelineProjectAuthorizationService.java) · [Money.java](../../foundation/shared-kernel/src/main/java/com/example/platform/shared/commercial/Money.java) · [MoneyTest.java](../../foundation/shared-kernel/src/test/java/com/example/platform/shared/commercial/MoneyTest.java)

## 怎样判断能力是否可用

本地实现可从 [RegistryAvailabilityProjection](../../modules/editing/composition-module/src/main/java/com/example/platform/composition/app/RegistryAvailabilityProjection.java) 追到 [PluginRegistryImpl](../../providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/app/PluginRegistryImpl.java)。目录仅说明注册资格。费用未知时不报价，缺少类型适配器时拒绝转码。[CompositionService](../../modules/editing/composition-module/src/main/java/com/example/platform/composition/app/CompositionService.java) 校验草稿，[CompositionProviderBoundExecutionPlanAdapter](../../modules/editing/composition-module/src/main/java/com/example/platform/composition/app/CompositionProviderBoundExecutionPlanAdapter.java) 在准入时绑定节点并复用该输出版本。核对 [CompositionCapabilityCatalogCoverImageTest](../../modules/editing/composition-module/src/test/java/com/example/platform/composition/CompositionCapabilityCatalogCoverImageTest.java) 和 [CompositionProviderBoundExecutionPlanAdapterTest](../../modules/editing/composition-module/src/test/java/com/example/platform/composition/CompositionProviderBoundExecutionPlanAdapterTest.java)。这些用例不能证明 Worker 已执行或功能已发布。

区分登记、对外披露、角色、许可及实际执行。按端口和计划查 WorkflowDispatch.ensureStarted，沿进程入口、配置、角色守卫查队列，区分 shotResults 和 creativeResults。需要同一次执行和提交的证据。

[CapabilityRegistryPort.java](../../foundation/contracts/media-capability-contracts/src/main/java/com/example/platform/extension/api/port/CapabilityRegistryPort.java) · [PluginDescriptorValidator.java](../../providers/provider-plugin-runtime-module/src/main/java/com/example/platform/extension/app/PluginDescriptorValidator.java) · [AssetEnrichmentController.java](../../applications/platform-app/src/main/java/com/example/platform/web/assets/AssetEnrichmentController.java) · [CreativePorts.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/CreativePorts.java) · [WorkflowPlanCodec.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowPlanCodec.java) · [WorkflowDispatch.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowDispatch.java) · [ShotWorkflowWorker.java](../../applications/platform-app/src/main/java/com/example/platform/runtime/shot/ShotWorkflowWorker.java) · [application-workflow-worker.yml](../../applications/platform-app/src/main/resources/application-workflow-worker.yml) · [PlatformRuntimeRoleGuard.java](../../applications/platform-app/src/main/java/com/example/platform/runtime/PlatformRuntimeRoleGuard.java) · [ShotWorkerConfiguration.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/ShotWorkerConfiguration.java) · [ShotActivities.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/ShotActivities.java) · [CreativeResults.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/CreativeResults.java) · [PlanWalkWorkflowImpl.java](../../modules/execution/workflow-module/src/main/java/com/example/platform/workflow/temporal/PlanWalkWorkflowImpl.java) · [PlatformRuntimeRoleGuardTest.java](../../applications/platform-app/src/test/java/com/example/platform/runtime/PlatformRuntimeRoleGuardTest.java)

按 OD-004、OD-005、OD-015、OD-016、OD-021 查 [BMF 执行](current/bmf-operator-execution.md)。优先策略不证明实际绑定。Workflow 协调，Temporal 持久调度，Activity 调用具体实现；领域写者独立提交。分开核验进程、队列、处理器、尝试和回执。

查 CreativePorts 与 WorkflowPlanCodec 的类型和转换，沿平台 Operation 查 [OperationPlanDigest](../../modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanDigest.java)。DSL 不选择供应方。查 OD-032、OD-033 和 [RevisionContract](../../applications/platform-app/src/main/java/com/example/platform/web/render/RevisionContract.java)，对照类型化的版本与受影响的使用位置。

## 怎样核对剪辑版本与交付

按时间线版本核对提交规格、调度与产物提交。接收端独立校验下载文件。

[RevisionRenderSubmissionService.java](../../applications/platform-app/src/main/java/com/example/platform/config/render/RevisionRenderSubmissionService.java) · [TemporalRenderJobWorkflowStarter.java](../../applications/platform-app/src/main/java/com/example/platform/config/render/TemporalRenderJobWorkflowStarter.java) · [ArtifactCommitService.java](../../modules/assets/artifact-module/src/main/java/com/example/platform/artifact/domain/ArtifactCommitService.java)

## 怎样检查配置与数据来源

从模块装配和角色配置核对启用条件。模型路由未配置时明确拒绝。按迁移查结构，从控制器与 DTO 核对 HTTP 导出，生成物只供比对。

[settings.gradle.kts](../../settings.gradle.kts) · [flyway-migration-baseline.md](../database/flyway-migration-baseline.md) · [V1__baseline.sql](../../applications/platform-app/src/main/resources/db/migration/V1__baseline.sql) · [V2__domain_schemas.sql](../../applications/platform-app/src/main/resources/db/migration/V2__domain_schemas.sql) · [openapi-preview-current.json](../api/openapi-preview-current.json) · [K1SharedKernelAuthorityGuardTest.java](../../applications/platform-app/src/test/java/com/example/platform/K1SharedKernelAuthorityGuardTest.java) · [architecture_delta.py](../../scripts/dev/architecture_delta.py)

## 怎样识别历史路径

仅供查旧格式和历史调用。新编辑回到共享提案与 Operation，不能据持久化方法推断线上挂载。

[AiTimelineProposalService.java](../../modules/rendering/render-module/src/main/java/com/example/platform/render/app/timeline/AiTimelineProposalService.java) · [TimelinePatchApplicationService.java](../../modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelinePatchApplicationService.java)
