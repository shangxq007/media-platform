#!/usr/bin/env bash
# Stable, bounded verification entry points; filters belong to the immediately preceding project.
set -euo pipefail
cd "$(dirname "$0")/.."
gradle_selection() {
  if [[ "$describe" == true ]]; then
    printf '%s\0' "$@"
  else
    ./gradlew "$@"
  fi
}
describe=false
if [[ "${1:-}" == --describe ]]; then describe=true; shift; fi
case "${1:-}" in
  owner-events)
    gradle_selection --no-daemon --console=plain \
      :outbox-event-module:test :notification-module:test :audit-compliance-module:test \
      :identity-access-module:test --tests '*PermissionServiceTest' --tests '*RbacAuthorizationDecisionPortTest' --tests '*ProjectReadAuthorizationTest' \
      :render-module:test --tests '*SearchReindexTaskHandlerTest' --tests '*RenderOutboxEventsTest' \
      :platform-app:test --tests '*SourceMediaUploadControllerTest' --tests '*MarketplaceMigrationTest' --tests '*MarketplaceRetirementMigrationTest' --tests '*TimelineReviewOwnerIntegrationTest' --tests '*TimelineEventBoundaryTest' --tests '*TimelineSourceValidationArtifactPinWiringTest' --tests '*MediaAuthorityBoundaryTest' --tests '*JwtAuthFilterTest' --tests '*OutboxNotificationCompositionTest' --tests '*NotificationIngressPersistenceTest' --tests '*ModularityTest'
    ;;
  workflow)
    # The controlled PG18 route also requires the isolated Temporal service.
    # Direct Gradle checks alone do not establish integration coverage.
    gradle_selection --no-daemon --console=plain \
      :workflow-module:test :operation-module:test \
      :identity-access-module:test --tests '*PermissionServiceTest' --tests '*RbacAuthorizationDecisionPortTest' --tests '*ProjectReadAuthorizationTest' \
      :provider-plugin-runtime-module:test --tests '*PluginRegistry*' --tests '*PluginRegistration*' --tests '*PluginDescriptor*' --tests '*Capability*' \
      :render-module:test --tests '*CanonicalOperationInvocationServiceTest' --tests '*CanonicalOperationInvocationArchitectureTest' --tests '*ConstrainedGraphSafetyRulesTest' \
      :platform-app:test --tests '*WorkflowFoundationIntegrationTest' --tests '*WorkflowProductionAssemblyTest' --tests '*UserWorkflowDefinitionApiTest' --tests '*ModularityTest'
    ;;
  workflow-plan)
    gradle_selection --offline --no-daemon --console=plain :workflow-module:test \
      --tests '*WorkflowPlanTest' --tests '*PlanWalkSdkTest' --tests '*UserWorkflowNodeTypeVocabularyTest'
    ;;
  identity)
    gradle_selection --no-daemon --console=plain \
      :identity-access-module:test :delivery-module:test \
      :timeline-module:test --tests 'com.example.platform.timeline.app.*' --tests '*TimelineCanonicalProductionBoundaryTest' \
      :entitlement-module:test --tests '*EntitlementDecisionServiceCollaborationTest' --tests '*CommercialAdmissionServiceTest' \
      :workflow-module:test --tests '*AuthorizationContractTest' --tests '*UserWorkflowDefinitionAuthorizationTest' \
      :render-module:test --tests '*CanonicalOperationInvocationServiceTest' --tests '*H7FirstRealMediaCutTest' \
        --tests '*H8OperationInvocationBoundaryGuardTest' --tests '*TimelineRevisionSaveServiceIntegrationTest' \
        --tests '*TimelineRevisionSaveServiceSnapshotIntegrationTest' \
      :social-publish-module:test --tests '*SocialAccountReadServiceTest' --tests '*SocialPostReadServiceTest' \
      :platform-app:test --tests '*RealHttpSecurityBoundaryTest' --tests '*EnabledAdminSecurityTest' \
        --tests '*TimelineReviewOwnerIntegrationTest' --tests '*TimelineEventBoundaryTest' --tests '*H7V2CanonicalOwnershipInvariantTest' --tests '*TimelineAuthorityBoundaryTest' --tests '*TimelineReviewControllerTest' --tests '*TimelineWorkbenchControllerTest' \
        --tests '*TimelineProjectAuthorizationServiceTest' --tests '*CommercialAuthorityDecisionAdapterTest' \
        --tests '*IdentityAuthorizationDenialTransportTest' --tests '*ModularityTest'
    ;;
  observation)
    gradle_selection --no-daemon --console=plain \
      :observability-module:test :audit-compliance-module:test \
      :identity-access-module:test --tests '*ApiKeyAuthenticationContextTest' \
        --tests '*IdentityAccessServiceTest' --tests '*AuthorizationArchitectureGuardTest' \
      :platform-app:test --tests '*ObservationBoundaryTest' --tests '*JwtAuthFilterTest' \
        --tests '*OAuth2RequestContextFilterTest' --tests '*RealHttpSecurityBoundaryTest' \
        --tests '*EnabledAdminSecurityTest' --tests '*AdminAuditHelperTest' --tests '*ModularityTest'
    ;;
  billing)
    gradle_selection --no-daemon --console=plain \
      :billing-module:test --tests '*Usage*' \
      :outbox-event-module:test --tests '*OutboxEventServiceTest' \
      :ai-module:test --tests '*AiUsageEmissionTest' \
      :render-module:test --tests '*RenderLifecycleBoundaryTest' \
      :provider-plugin-runtime-module:test --tests '*PluginRegistration*' --tests '*ProviderPlugin*' \
      :platform-app:test --tests '*RuntimeObservedUsageEmitterTest' --tests '*RegistryExecutionAuthorityTest' --tests '*BillingUsageCompositionTest' --tests '*SandboxRuntimeConvergenceTest' --tests '*ModularityTest'
    ;;
  execution)
    gradle_selection --no-daemon --console=plain \
      :bmf-provider-module:test :bmf-provider-plugin-module:test :provider-plugin-runtime-module:test \
      :worker-fabric-module:test --tests '*RuntimeClosedLoopConformanceTest' --tests '*RuntimeClosedLoopArchitectureGuardTest' \
      :remote-render-worker:test --tests '*RemoteRenderWorkerTest' \
      :outbox-event-module:test \
      :storage-module:test :media-module:test \
      :artifact-module:test --tests '*ArtifactCatalogServiceTest' --tests '*ArtifactLifecycleControllerTest' --tests '*ArtifactApplicationControllerTest' --tests '*ArtifactOutputReadServiceTest' --tests '*ArtifactCommitServiceTest' --tests '*ArtifactApplicationServiceTest' --tests '*JooqArtifactCommitServiceProvenance*' \
      :render-module:test --tests '*RenderCacheArtifactFetcherTest' --tests '*RenderLifecycleBoundaryTest' --tests '*AssetObservationReaderTest' --tests 'com.example.platform.render.app.asset.*' --tests '*TimelineAssetUriResolverTest' --tests '*TimelineMediaSemanticsValidatorTest' --tests '*TimelineSpecTest' --tests '*TimelineScriptParserTest' --tests '*TimelineScriptParserEffectsTest' \
        --tests '*RenderJobInitiatorRepositoryTest' --tests '*RenderJobStateMachineErrorModelTest' --tests '*StaleRenderJobCompensatorTest' --tests '*RenderJobRepositoryTest' \
        --tests '*RenderJobPlanTest' --tests '*SegmentPipelinePayloadBuilderTest' \
        --tests '*RenderCacheContentHasherTest' --tests '*RenderInitiatorContractTest' --tests '*C1Cnm1Cr1RateContractTest' --tests '*FrameRateTest' --tests 'com.example.platform.render.ir.*' --tests '*OpenTimelineioAdapterTest' --tests '*OpenTimelineioAdapterMetadataTest' \
      :platform-app:test --tests '*SourceMediaUploadControllerTest' --tests '*ProviderRuntimeExecutionCompositionTest' --tests '*RenderOutputAcceptanceTest' --tests '*RenderTimeBoundaryTest' --tests '*OtherDomainEventBoundaryTest' --tests '*PreviewUploadHttpTest' --tests '*PreviewCoordinationBoundaryTest' --tests '*TimelineSourceValidationArtifactPinWiringTest' --tests '*MediaAuthorityBoundaryTest' --tests 'com.example.platform.ingest.*' --tests 'com.example.platform.web.assets.*' --tests '*ModularityTest'
    ;;
  outbox)
    gradle_selection --no-daemon --console=plain \
      :outbox-event-module:test \
      :billing-module:test --tests '*Usage*' --tests '*CostObservationEmissionServiceTest' \
      :notification-module:test :render-module:test --tests '*RenderOutboxEventsTest' --tests '*RenderLifecycleBoundaryTest' \
      :platform-app:test --tests '*RuntimeObservedUsageEmitterTest' --tests '*RegistryExecutionAuthorityTest' --tests '*BillingUsageCompositionTest' --tests '*OutboxNotificationCompositionTest' --tests '*NotificationIngressPersistenceTest' --tests '*ModularityTest'
    ;;
  render-read)
    gradle_selection --no-daemon --console=plain \
      :identity-access-module:test --tests '*ProjectReadAuthorizationTest' --tests '*MultiTenancyIsolationTest' --tests '*ProjectImportServiceTest' --tests '*ProjectExportServiceTest' \
      :render-module:test --tests '*RenderJobServiceTest' --tests '*RenderJobReadAuthorizationTest' \
      :platform-app:test --tests '*AuthenticatedOwnerReadsHttpTest' --tests '*ExportPanelScopeHttpTest' --tests '*RenderReadHttpTest' --tests '*RenderJobMutationProjectIsolationTest' --tests '*ModularityTest'
    ;;
  affected)
    [[ "$describe" == false && "$#" -ge 3 ]] || exit 2
    base=$2; head=$3; shift 3
    options=()
    while (( $# )); do
      [[ $# -ge 2 && -n "$2" ]] || exit 2
      case "$1" in
        --gradle|--cache|--postgres-archive|--temporal-archive|--timeout) options+=("$1" "$2") ;;
        *) exit 2 ;;
      esac
      shift 2
    done
    exec python3 -IB scripts/dev/verify affected --base "$base" --head "$head" "${options[@]}"
    ;;
  compile)
    gradle_selection --no-daemon --console=plain compileJava compileTestJava pfirr1RemediationCheck :platform-app:bootJar
    ;;
  *) echo 'Usage: bash scripts/test-authority-modules.sh identity|observation|billing|execution|outbox|render-read|owner-events|workflow|workflow-plan|compile|affected BASE HEAD' >&2; exit 2 ;;
esac
