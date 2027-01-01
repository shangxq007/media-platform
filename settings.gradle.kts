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
