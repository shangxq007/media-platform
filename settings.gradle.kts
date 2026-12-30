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
    "notification-module",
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
    "font-pipeline-module",
    "audio-module",
    "timeline-module",
    "operation-module",
    "composition-module",
)

include(":platform-algorithms:graph")
