plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "media-platform"

include(
    "platform-app",
    "shared-kernel",
    "media-capability-contracts",
    "render-module",
    "render-plan-contracts",
    "ai-module",
    "workflow-module",
    "storage-module",
    "delivery-module",
    "prompt-module",
    "secrets-config-module",
    "observability-module",
    "outbox-event-module",
    "audit-compliance-module",
    "audit-contract-module",
    "identity-access-module",
    "billing-module",
    "usage-contract-module",
    "entitlement-module",
    "policy-governance-module",
    "sandbox-isolation-module",
    "sandbox-worker",
    "user-analytics-module",
    "remote-render-worker",
    "social-publish-module",
    "typed-schema-module",
    "artifact-module",
    "media-execution-plan-module",
    "worker-fabric-module",
    "provider-plugin-runtime-module",
    "ffmpeg-provider-module",
    "bmf-provider-module",
    "bmf-provider-plugin-module",
    "platform-distribution",
    "media-module",
    "color-image-module",
    "font-text-module",
    "audio-module",
    "timeline-module",
    "operation-module",
    "composition-module",
)

include(":platform-algorithms:graph")

project(":platform-app").projectDir = file("applications/platform-app")
project(":platform-distribution").projectDir = file("applications/platform-distribution")
project(":remote-render-worker").projectDir = file("applications/remote-render-worker")
project(":sandbox-worker").projectDir = file("applications/sandbox-worker")

project(":identity-access-module").projectDir = file("modules/access/identity-access-module")
project(":entitlement-module").projectDir = file("modules/access/entitlement-module")
project(":policy-governance-module").projectDir = file("modules/access/policy-governance-module")
project(":artifact-module").projectDir = file("modules/assets/artifact-module")
project(":media-module").projectDir = file("modules/assets/media-module")
project(":storage-module").projectDir = file("modules/assets/storage-module")
project(":timeline-module").projectDir = file("modules/editing/timeline-module")
project(":operation-module").projectDir = file("modules/editing/operation-module")
project(":audio-module").projectDir = file("modules/editing/audio-module")
project(":composition-module").projectDir = file("modules/editing/composition-module")
project(":render-module").projectDir = file("modules/rendering/render-module")
project(":font-text-module").projectDir = file("modules/rendering/font-text-module")
project(":color-image-module").projectDir = file("modules/rendering/color-image-module")
project(":media-execution-plan-module").projectDir = file("modules/rendering/media-execution-plan-module")
project(":ai-module").projectDir = file("modules/intelligence/ai-module")
project(":prompt-module").projectDir = file("modules/intelligence/prompt-module")
project(":workflow-module").projectDir = file("modules/execution/workflow-module")
project(":worker-fabric-module").projectDir = file("modules/execution/worker-fabric-module")
project(":sandbox-isolation-module").projectDir = file("modules/execution/sandbox-isolation-module")
project(":delivery-module").projectDir = file("modules/delivery/delivery-module")
project(":social-publish-module").projectDir = file("modules/delivery/social-publish-module")
project(":outbox-event-module").projectDir = file("modules/delivery/outbox-event-module")
project(":billing-module").projectDir = file("modules/operations/billing-module")
project(":audit-compliance-module").projectDir = file("modules/operations/audit-compliance-module")
project(":user-analytics-module").projectDir = file("modules/operations/user-analytics-module")
project(":observability-module").projectDir = file("modules/operations/observability-module")

project(":provider-plugin-runtime-module").projectDir = file("providers/provider-plugin-runtime-module")
project(":ffmpeg-provider-module").projectDir = file("providers/ffmpeg-provider-module")
project(":bmf-provider-module").projectDir = file("providers/bmf-provider-module")
project(":bmf-provider-plugin-module").projectDir = file("providers/bmf-provider-plugin-module")

project(":platform-algorithms").projectDir = file("foundation/platform-algorithms")
project(":audit-contract-module").projectDir = file("foundation/contracts/audit-contract-module")
project(":usage-contract-module").projectDir = file("foundation/contracts/usage-contract-module")
project(":media-capability-contracts").projectDir = file("foundation/contracts/media-capability-contracts")
project(":render-plan-contracts").projectDir = file("foundation/contracts/render-plan-contracts")
project(":shared-kernel").projectDir = file("foundation/shared-kernel")
project(":typed-schema-module").projectDir = file("foundation/typed-schema-module")
project(":secrets-config-module").projectDir = file("foundation/secrets-config-module")
project(":platform-algorithms:graph").projectDir = file("foundation/platform-algorithms/graph")
