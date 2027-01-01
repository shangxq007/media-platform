# 架构与能力检索

本页仅供定位。先核对当前委托和所选版本。

容器、端口、清单生成和故障恢复见[部署架构](08-deployment-architecture.md)。

## 从哪里恢复工作

核对产品提交、树和集成回执。当前任务和候选另查外部委托与封存证据。外部任务或候选须按实际记录核定。

[AGENTS.md](../../AGENTS.md) · [OWNER_DECISIONS.md](../governance/OWNER_DECISIONS.md) · [current-state.yaml](governance/project-state/current-state.yaml) · [creation-capabilities.md](governance/project-state/creation-capabilities.md) · [creation-roadmap.md](governance/project-state/creation-roadmap.md)

按 OD 编号查决定原文。creation_handoff 的 integrated_commit 对应已核产品，integrated_main_commit 保留历史治理回执。分别核对当前主线、外部委托、候选和发布证据。

新检出可按需参考 [VS Code 配置示例](../../.vscode/settings.example.json)。升级前先保护自己的 settings.json，保留个人文件，不能用示例覆盖。

使用真实素材前，按[真实素材验证指南](../dev/verify.md#real-media-fixtures)核对使用权限、时间映射和验证范围。

## 怎样选取或上传素材

SourceBrowser 的 upload 和 selectSource 更新素材选择。语义查询另见下节。

[SourceBrowser.tsx](../../frontend/src/product/timeline/SourceBrowser.tsx) · [NleWorkspace.tsx](../../frontend/src/product/timeline/NleWorkspace.tsx)

## 怎样按语义找画面

网页 semanticSearch 经 sessionBoundRequest 和 versionlessApi 调用 HTTP search。MCP 另由 source.semanticSearch 分派。两者汇入 SemanticSourceSearch，查 cachedQuery 和冷读文件操作。未命中不授予计算权限。

[SourceInterestPanel.tsx](../../frontend/src/product/storyboard/SourceInterestPanel.tsx) · [oidc-transport.ts](../../frontend/src/api/oidc-transport.ts) · [versionless-api.ts](../../frontend/src/api/app/versionless-api.ts) · [SemanticSourceController.java](../../platform-app/src/main/java/com/example/platform/web/render/SemanticSourceController.java) · [McpCreativeProposals.java](../../platform-app/src/main/java/com/example/platform/web/media/McpCreativeProposals.java) · [SemanticSourceSearch.java](../../platform-app/src/main/java/com/example/platform/creative/SemanticSourceSearch.java) · [LocalSemanticQueryRunner.java](../../platform-app/src/main/java/com/example/platform/creative/LocalSemanticQueryRunner.java) · [query_semantic_index.py](../../scripts/workflows/analysis/query_semantic_index.py) · [SemanticSourceSearchTest.java](../../platform-app/src/test/java/com/example/platform/creative/SemanticSourceSearchTest.java)

语音识别（ASR）从 [AssetEnrichmentService](../../render-module/src/main/java/com/example/platform/render/app/asset/AssetEnrichmentService.java) 的 enrichWith 追踪到 [WhisperProviderExtension](../../render-module/src/main/java/com/example/platform/render/infrastructure/asset/provider/WhisperProviderExtension.java) 的 execute 和 [WhisperAsrProvider](../../render-module/src/main/java/com/example/platform/render/infrastructure/asset/provider/WhisperAsrProvider.java) 的 transcribe。核对 OD-015、OD-022 和启用条件。检查同一来源版本、授权、绑定、实际调用、观察提交及读取，切勿把命中字幕当作转录证明。

## 怎样定位已存对白

TimelineMediaPreview 用 subtitleIndex、queryText 查找，pickRange 把选区带回 NleWorkspace。DialogueRange 使用 rangePlan 准备编辑。选择台词既未转录也未提交。

[TimelineMediaPreview.tsx](../../frontend/src/product/timeline/TimelineMediaPreview.tsx) · [subtitle-cues.ts](../../frontend/src/product/timeline/subtitle-cues.ts) · [NleWorkspace.tsx](../../frontend/src/product/timeline/NleWorkspace.tsx) · [SubtitleEdit.tsx](../../frontend/src/product/timeline/SubtitleEdit.tsx) · [edit-suggestion-batch.ts](../../frontend/src/product/timeline/edit-suggestion-batch.ts) · [subtitle-cues.test.ts](../../frontend/src/product/timeline/subtitle-cues.test.ts)

## 怎样只替换第二处镜头

GenerationPanel 管候选状态。用 PicturePair 比较，在 ShotRenditionEdit 核对 placement 对应的 clipId、素材版本、摘要和修订基线。

[GenerationPanel.tsx](../../frontend/src/product/storyboard/GenerationPanel.tsx) · [ShotRenditionEdit.tsx](../../frontend/src/product/timeline/ShotRenditionEdit.tsx) · [GenerationPanel.test.tsx](../../frontend/src/product/storyboard/GenerationPanel.test.tsx) · [ShotRendition.java](../../artifact-module/src/main/java/com/example/platform/artifact/contract/ShotRendition.java)

3D、机位与运镜先查[版本化相机](current/versioned-camera-motion.md)。静帧、预演与传统渲染都要核对产物和权限。[PictureUpdate](../../frontend/src/product/timeline/PictureUpdate.tsx) 的序号和有理时间帮助定位，写入绑定单个 clipId。沿 [ConfirmedClipEdit](../../frontend/src/product/timeline/ConfirmedClipEdit.tsx) 查预览、确认与同批次恢复。拒绝和过期选择见 [PictureUpdate.test](../../frontend/src/product/timeline/PictureUpdate.test.tsx)。

## 怎样确认编辑并恢复丢失的回复

共享提案经明确采用进入 Operation。批量入口区分 preview 与 apply，检查 commit、replayCompleted 及目标域。通过 TimelineRevisionCommands 区分普通保存、恢复和无变化回执，核验预期 HEAD。

[CreativeProposalService.java](../../platform-app/src/main/java/com/example/platform/creative/CreativeProposalService.java) · [TimelineBatchOperationController.java](../../platform-app/src/main/java/com/example/platform/web/render/TimelineBatchOperationController.java) · [CanonicalBatchInvocationService.java](../../operation-module/src/main/java/com/example/platform/operation/application/CanonicalBatchInvocationService.java) · [TimelineBatchTargetDomain.java](../../operation-module/src/main/java/com/example/platform/operation/application/TimelineBatchTargetDomain.java) · [TimelineRevisionCommands.java](../../timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineRevisionCommands.java) · [TimelineRevisionSaveService.java](../../timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionSaveService.java) · [TimelineRevisionSaveServiceIntegrationTest.java](../../render-module/src/test/java/com/example/platform/render/app/timeline/TimelineRevisionSaveServiceIntegrationTest.java)

## 怎样加带声音的转场

先查 TransitionCompositionRecipe.preview、定义版本、实例参数和关键帧。核对 MediaTime、FrameRate、显式路由与混音。另查 bind 的拒绝条件并验证实际导出。

[TransitionCompositionRecipe.java](../../operation-module/src/main/java/com/example/platform/operation/application/TransitionCompositionRecipe.java) · [TransitionCompositionRecipeTest.java](../../operation-module/src/test/java/com/example/platform/operation/application/TransitionCompositionRecipeTest.java) · [EffectDefinitionVersionRegistry.java](../../timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectDefinitionVersionRegistry.java) · [EffectInstance.java](../../timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectInstance.java) · [TransitionInstance.java](../../timeline-module/src/main/java/com/example/platform/timeline/semantics/transition/TransitionInstance.java) · [EffectKeyframe.java](../../render-module/src/main/java/com/example/platform/render/infrastructure/EffectKeyframe.java) · [MediaTime.java](../../shared-kernel/src/main/java/com/example/platform/shared/time/MediaTime.java) · [FrameRate.java](../../shared-kernel/src/main/java/com/example/platform/shared/time/FrameRate.java) · [FrameRateTest.java](../../render-module/src/test/java/com/example/platform/render/domain/timeline/semantics/time/FrameRateTest.java) · [AudioRoute.java](../../audio-module/src/main/java/com/example/platform/audio/domain/mix/AudioRoute.java) · [AudioMix.java](../../audio-module/src/main/java/com/example/platform/audio/domain/mix/AudioMix.java) · [ProviderBindingEntryService.java](../../media-execution-plan-module/src/main/java/com/example/platform/execution/binding/ProviderBindingEntryService.java) · [ProviderBindingEntryServiceTest.java](../../media-execution-plan-module/src/test/java/com/example/platform/execution/binding/ProviderBindingEntryServiceTest.java)

按 OD-023、OD-024、OD-027 从定义版本查参数键、类型、插值与能力要求。按实例和时间基核对预览与成片，分开音轨路由与自动化。对照 [AudioMixOperationPlanningTest](../../render-module/src/test/java/com/example/platform/render/domain/renderplan/AudioMixOperationPlanningTest.java) · [BmfAudioGainSampleAlignmentTest](../../bmf-provider-module/src/test/java/com/example/platform/bmf/BmfAudioGainSampleAlignmentTest.java) · [BmfVideoEffectTransitionGraphTest](../../bmf-provider-module/src/test/java/com/example/platform/bmf/BmfVideoEffectTransitionGraphTest.java)。

## 怎样找已有配方、模板与分发入口

- Recipe / 配方。[项目库](current/creative-recipe-library.md) 的 [CreativeRecipeDefinition](../../operation-module/src/main/java/com/example/platform/operation/application/CreativeRecipeDefinition.java) 组合编辑。[CreativeRecipeLibrary](../../platform-app/src/main/java/com/example/platform/creative/CreativeRecipeLibrary.java) 负责版本、授权和归档。[CreativeRecipePanel](../../frontend/src/product/timeline/CreativeRecipePanel.tsx) 重绑目标再预览，确认后走 Batch。核对 [CreativeRecipePanel.test](../../frontend/src/product/timeline/CreativeRecipePanel.test.tsx)。
- Template / 模板。[EditorialTemplateController](../../platform-app/src/main/java/com/example/platform/web/render/EditorialTemplateController.java) 调 [EditorialTemplatePlanner](../../operation-module/src/main/java/com/example/platform/operation/application/EditorialTemplatePlanner.java) 解析角色与参数。规划不提交编辑。渲染域另有 [TemplateDefinition](../../render-module/src/main/java/com/example/platform/render/domain/template/TemplateDefinition.java)。应用按场景呈现结果。检查 [EditorialTemplatePlannerTest](../../operation-module/src/test/java/com/example/platform/operation/application/EditorialTemplatePlannerTest.java)。
- Creative Pack / 创作包。OD-025、OD-026 区分组合与分发。查 [EffectPackController](../../platform-app/src/main/java/com/example/platform/web/effects/EffectPackController.java) 的实际范围，可执行实现另核准入。[WorkflowPackages](../../platform-app/src/main/java/com/example/platform/creative/WorkflowPackages.java) 管工作流私有复用，接收项目重新绑定依赖，核对 [WorkflowPackagesTest](../../platform-app/src/test/java/com/example/platform/web/render/WorkflowPackagesTest.java)。
- Market / Marketplace / 市场。依 OD-039 区分发现、取得与执行。沿 [MarketplacePublicationSubjectRef](../../marketplace-module/src/main/java/com/example/platform/marketplace/api/MarketplacePublicationSubjectRef.java) 的 ArtifactSubject、[MarketplaceService](../../marketplace-module/src/main/java/com/example/platform/marketplace/internal/MarketplaceService.java) 的 validateSubject 查 [ArtifactSourcePinAuthority](../../artifact-module/src/main/java/com/example/platform/artifact/app/ArtifactSourcePinAuthority.java) 的 resolvePin。核对产物标识、版本摘要及范围，见 [MarketplaceFoundationIntegrationTest](../../platform-app/src/test/java/com/example/platform/component/marketplace/MarketplaceFoundationIntegrationTest.java)。旧 MEDIA_ASSET 示例不能证明当前发布接口。列表或取得记录不授予编辑、外发、执行或支付权。

## 怎样复用身份和金额

从会话解析主体，核验租户、工作区与项目。检查 topUpCredits 的单位与舍入，再核钱包币种和 Money 边界。

[CanonicalActorResolver.java](../../identity-access-module/src/main/java/com/example/platform/identity/api/authorization/CanonicalActorResolver.java) · [ProjectScopeQueries.java](../../identity-access-module/src/main/java/com/example/platform/identity/api/project/ProjectScopeQueries.java) · [RbacAuthorizationDecisionPort.java](../../identity-access-module/src/main/java/com/example/platform/identity/app/RbacAuthorizationDecisionPort.java) · [TimelineProjectAuthorizationService.java](../../platform-app/src/main/java/com/example/platform/security/TimelineProjectAuthorizationService.java) · [MeBillingController.java](../../platform-app/src/main/java/com/example/platform/web/MeBillingController.java) · [CreditWalletService.java](../../billing-module/src/main/java/com/example/platform/billing/app/CreditWalletService.java) · [Money.java](../../shared-kernel/src/main/java/com/example/platform/shared/commercial/Money.java) · [MoneyTest.java](../../shared-kernel/src/test/java/com/example/platform/shared/commercial/MoneyTest.java)

## 怎样判断能力是否可用

区分登记、对外披露、角色、许可及实际执行。按端口和计划查 WorkflowDispatch.ensureStarted，沿进程入口、配置、角色守卫查队列，区分 shotResults 和 creativeResults。需要同一次执行和提交的证据。

[CapabilityRegistryPort.java](../../extension-module/src/main/java/com/example/platform/extension/api/port/CapabilityRegistryPort.java) · [PluginDescriptorValidator.java](../../extension-module/src/main/java/com/example/platform/extension/app/PluginDescriptorValidator.java) · [AssetEnrichmentController.java](../../platform-app/src/main/java/com/example/platform/web/assets/AssetEnrichmentController.java) · [CreativePorts.java](../../workflow-module/src/main/java/com/example/platform/workflow/plan/CreativePorts.java) · [WorkflowPlanCodec.java](../../workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowPlanCodec.java) · [WorkflowDispatch.java](../../workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowDispatch.java) · [ShotWorkflowWorker.java](../../platform-app/src/main/java/com/example/platform/runtime/shot/ShotWorkflowWorker.java) · [application-workflow-worker.yml](../../platform-app/src/main/resources/application-workflow-worker.yml) · [PlatformRuntimeRoleGuard.java](../../platform-app/src/main/java/com/example/platform/runtime/PlatformRuntimeRoleGuard.java) · [ShotWorkerConfiguration.java](../../workflow-module/src/main/java/com/example/platform/workflow/ShotWorkerConfiguration.java) · [ShotActivities.java](../../workflow-module/src/main/java/com/example/platform/workflow/run/ShotActivities.java) · [CreativeResults.java](../../workflow-module/src/main/java/com/example/platform/workflow/run/CreativeResults.java) · [PlanWalkWorkflowImpl.java](../../workflow-module/src/main/java/com/example/platform/workflow/temporal/PlanWalkWorkflowImpl.java) · [PlatformRuntimeRoleGuardTest.java](../../platform-app/src/test/java/com/example/platform/runtime/PlatformRuntimeRoleGuardTest.java)

按 OD-004、OD-005、OD-015、OD-016、OD-021 查 [BMF 执行](current/bmf-operator-execution.md)。优先策略不证明实际绑定。Workflow 协调，Temporal 持久调度，Activity 调用具体实现；领域写者独立提交。分开核验进程、队列、处理器、尝试和回执。

查 CreativePorts 与 WorkflowPlanCodec 的类型和转换，沿平台 Operation 查 [OperationPlanDigest](../../operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanDigest.java)。DSL 不选择供应方。查 OD-032、OD-033 和 [RevisionContract](../../platform-app/src/main/java/com/example/platform/web/render/RevisionContract.java)，对照类型化的版本与受影响的使用位置。

## 怎样锁定 Production 交付版本

核成员和选择性更新，再核输出身份、提交规格、调度与产物提交。保留接收端独立校验。

[ProductionSets.java](../../platform-app/src/main/java/com/example/platform/creative/ProductionSets.java) · [ProductionUpdates.java](../../platform-app/src/main/java/com/example/platform/creative/ProductionUpdates.java) · [ProductionOutputs.java](../../platform-app/src/main/java/com/example/platform/creative/ProductionOutputs.java) · [ProductionFilmAdapter.java](../../platform-app/src/main/java/com/example/platform/web/render/ProductionFilmAdapter.java) · [productionProof.ts](../../frontend/src/product/productionProof.ts) · [RevisionRenderSubmissionService.java](../../platform-app/src/main/java/com/example/platform/config/render/RevisionRenderSubmissionService.java) · [TemporalRenderJobWorkflowStarter.java](../../platform-app/src/main/java/com/example/platform/config/render/TemporalRenderJobWorkflowStarter.java) · [ArtifactCommitService.java](../../artifact-module/src/main/java/com/example/platform/artifact/domain/ArtifactCommitService.java) · [ProductionOutputsTest.java](../../platform-app/src/test/java/com/example/platform/creative/ProductionOutputsTest.java)

## 怎样检查配置与数据来源

从模块装配和角色配置核对启用条件。spring-ai-adapter 需显式启用。按迁移查结构，从控制器与 DTO 核对 HTTP 导出，生成物只供比对。

[settings.gradle.kts](../../settings.gradle.kts) · [flyway-migration-baseline.md](../database/flyway-migration-baseline.md) · [V1__baseline.sql](../../platform-app/src/main/resources/db/migration/V1__baseline.sql) · [V2__domain_schemas.sql](../../platform-app/src/main/resources/db/migration/V2__domain_schemas.sql) · [openapi-preview-current.json](../api/openapi-preview-current.json) · [K1SharedKernelAuthorityGuardTest.java](../../platform-app/src/test/java/com/example/platform/K1SharedKernelAuthorityGuardTest.java) · [architecture_delta.py](../../scripts/dev/architecture_delta.py)

## 怎样识别历史路径

仅供查旧格式和历史调用。新编辑回到共享提案与 Operation，不能据持久化方法推断线上挂载。

[AiTimelineProposalService.java](../../render-module/src/main/java/com/example/platform/render/app/timeline/AiTimelineProposalService.java) · [TimelinePatchApplicationService.java](../../timeline-module/src/main/java/com/example/platform/timeline/app/TimelinePatchApplicationService.java)
