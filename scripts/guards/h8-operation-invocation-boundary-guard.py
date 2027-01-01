#!/usr/bin/env python3
"""Fail-closed structural guard for the H8 Operation invocation boundary."""

from __future__ import annotations

import argparse
import hashlib
import re
import subprocess
import sys
from h7_input_boundary import candidate_files
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path


FROZEN_EXECUTABLE_DEFINITIONS = {
    "ADD_MEDIA_CLIP": "timeline.media-clip.add@1.0",
}

H8_PRE_CANONICAL_BASE_SHA = "b82b0dadfbee56e0436c7623e8ebc18971dc953a"
H8_ACCEPTED_CANONICAL_SHA = "16e0022e91e384fc05dfd8497c29640c8deec195"

H8_AUTHORIZED_CHANGED_PATHS = frozenset({
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationContext.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationException.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationFailureCode.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationPort.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationResult.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionId.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionVersion.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationParameters.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationRequest.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationTargetRequest.java",
    "modules/editing/operation-module/src/test/java/com/example/platform/operation/invocation/OperationInvocationContractTest.java",
    "modules/rendering/render-module/src/main/java/com/example/platform/render/app/operation/CanonicalOperationInvocationService.java",
    "modules/rendering/render-module/src/main/java/com/example/platform/render/app/operation/TimelineMediaClipOperationService.java",
    "modules/rendering/render-module/src/main/java/com/example/platform/render/package-info.java",
    "modules/rendering/render-module/src/test/java/com/example/platform/render/app/operation/CanonicalOperationInvocationArchitectureTest.java",
    "modules/rendering/render-module/src/test/java/com/example/platform/render/app/operation/CanonicalOperationInvocationServiceTest.java",
    "modules/rendering/render-module/src/test/java/com/example/platform/render/app/operation/H7FirstRealMediaCutTest.java",
    "modules/rendering/render-module/src/test/java/com/example/platform/render/app/operation/H8OperationInvocationBoundaryGuardTest.java",
    "scripts/check-architecture-drift.sh",
    "scripts/guards/h8-operation-invocation-boundary-guard.py",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/package-info.java",
    "modules/execution/workflow-module/src/test/java/com/example/platform/workflow/architecture/OperationInvocationBoundaryArchitectureTest.java",
})

REQUIRED_LAW_COUNT = 54
REQUIRED_GOVERNED_RUNTIME_SOURCE_COUNT = 137

# Exact SHA-256 attestation of the committed e570cf93 H8/H7 runtime authority
# universe. These repository-relative paths cover the exposed Operation intent
# and invocation contracts, the canonical adapter/coordinator/apply/writer
# boundaries, and the exact direct authority dependencies that can change
# dispatch, base, authorization, result, or canonical-writer semantics.
# EP27A: seven reviewed entries follow the published Identity port, associated
# imports/Javadoc, and domain-local snapshot UUID construction. The census and
# every semantic/negative-control law remain enforced; no blanket hash exemption.
# EP03: published-port extraction keeps the existing H7 implementation and extends
# exact source protection to the moved command/result contracts. Zero laws remain unchanged.
# N67-F1: the same writer and command contract now pin and serialize first Apply
# against the saved shot-label version. Exact hashes and boundary laws still apply.
# Creative control extends eight process pins and protects the closed validator,
# snapshot worker, handoff, evidence and package adapters under the same laws.
# Ordered creative workflows retain the same Operation writer. Pin the port
# and review-order validator alongside the existing v1 and v2 entry points.
# G-ARCHITECTURE-R2 keeps the moved owners pinned, including split mapping and digest inputs.
# The retired asset label cannot select a source. Attest preflight alongside the
# exact Artifact, digest, stream, clip, restore and invocation boundaries. Creative
# runs keep the same writer and reject retired targets in historical null slots.
GOVERNED_RUNTIME_SOURCE_SHA256 = {
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TimelineSourcePreflight.java": "10867c35e77adf3a8e0e40077cb3c9faa0e1d3ca1ed8443f931f1319bb1b966b",
    "applications/platform-app/src/main/java/com/example/platform/creative/ReviewedContent.java": "27ac44eba4d3c1f1de535321df4d9f72d9e131a6126b64f86159cabd77bbdda2",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/Generation.java": "5de10da816c46573dd0f73b3acc9263509f2ab87af481df4a136ed037b95f6d7",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/definition/api/dto/DefinitionMapping.java": "ea36b57d19998e8e34e9afd2de680a0914f20b35037dcadc23ed74230f17cb02",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/CreativeProfile.java": "442dca925b5a2310385d5d8f7a1a356cfcd3672da362cd1a2794144b89a849da",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/CreativeInputs.java": "18f44cb2e1215f3a537b8c395060dc238a6ab411952f2b89bfa1e4a0a576bf74",
    "applications/platform-app/src/main/java/com/example/platform/creative/ProjectCreativeVersions.java": "f1cdc5acfac13c281cb192f0db41d77cd6170391ec12839c1647247dcbe06130",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/UserWorkflowDefinitionDto.java": "c256edd18eceb779c7cc1d1e6de3922893759377b2dee6732b3fb4355bb70584",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/CreativePorts.java": "c826c944700752c86419c35333b8a4ca46c7e36a1a2e32481843f91f5090344b",
    "applications/platform-app/src/main/java/com/example/platform/creative/CreativeProcess.java": "53e7c57ee2250ffe36225cb2b3e852d40d3a6acf75867a0afdc3ccec3cc7686c",
    "applications/platform-app/src/main/java/com/example/platform/web/render/CreativeProcessController.java": "4c87db345090fea08b4f793448af867dabe274fabcf84a17a3fef6cc04fcdbee",
    "applications/platform-app/src/main/java/com/example/platform/creative/CreativeWorkflowCatalog.java": "6ae438dcb314ac7562c7724b72bad7316cb0c77748c99f0a7c8cef9abd0a7872",
    "applications/platform-app/src/main/java/com/example/platform/web/render/CreativeWorkflowController.java": "7fcf483217db2bb2d5bdde65026904c10b033945aab4076c49bce0ff7db9edc7",
    "applications/platform-app/src/main/java/com/example/platform/creative/WorkflowEvidence.java": "ac3539dc0dc8c54f596d6f0c17b1081384da9084aec9a4b1e4a54927337335d9",
    "applications/platform-app/src/main/java/com/example/platform/web/render/WorkflowPackageController.java": "29b73cf18104d80f19e0c16bc5143205404f97f679de6b80df6d60cfdb05922d",
    "applications/platform-app/src/main/java/com/example/platform/creative/WorkflowPackages.java": "631cd3b22f86f8d0c38908d178d974b91bb07ca29d601671da7a49d835275eb2",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/CreativePlan.java": "a3f689e119b4d5617a1bdd785e6479f00522add509354177ecdaed1911b27266",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/CreativeResults.java": "4f673e5ebc9589b558d2b39d20d1539995491630485fa00d576a2b18413db13e",
    "modules/assets/artifact-module/src/main/java/com/example/platform/artifact/app/ArtifactSourceFactsQuery.java": "57b8e873c6aa3793812769cfc32007795923b3f9979352f49934cdc46e56f63a",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/SourcePlacementGeometry.java": "0066fa0fa8f779c838f41980318860a6b4a0843e84af6e7809d0f17cbbeeefc0",
    "modules/assets/artifact-module/src/main/java/com/example/platform/artifact/app/ArtifactPinService.java": "47d72af0d8ed215dcb54e1b0164b12ed665ef93a5256364ae77767a452ca4e58",
    "modules/access/identity-access-module/src/main/java/com/example/platform/identity/api/authorization/AuthorizationDecisionPort.java": "410bab27d6eada22316af5e9bf60b357db2f4adebb56c74c8687c995d822cc48",
    "modules/assets/media-module/src/main/java/com/example/platform/media/domain/stream/MediaStreamId.java": "3b5ee2acae0e44de0a3e464ef89255bf39cc6e998efbae0cb1de06af9e846488",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationContext.java": "a31da87ee2d1251acf4f22d4574f212f2dba00755ebea92913495d211d712445",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationException.java": "5762eae13a5cf2f4ffb557896f13ae894dfd2e717206a75c1f0db3d02edb1e89",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationFailureCode.java": "bfd5bb23139b8b8d98bd6db3617faa981834bbd2aad703cc853e07ca735dd744",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationPort.java": "49bf945dd14511bae5c4e227c8e188ec759ca4c21c6b5169633183dc876be388",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationResult.java": "fafc52a4cf555fdf5380fefcd1b7c51e52a71a11550f19a8bd00c926ee917ff4",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinition.java": "151e8097e94a0e8577688cb738d876f67378b6ea334a7e7ae1d6d883ebbd85d3",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionId.java": "2b8f1b6fb269f4008b056fbbf399bcd98b5826b8d670cfa77fa71be842b028eb",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionVersion.java": "4fd8c29fcb4ab015b32d83f7b364fa527e1ff2936ad3be71a5ce244c76e197ce",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationErrorCode.java": "3c87cc67c56966a0fa50032f405c56d89ec7659ef5c49e21e14239206404b13b",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationInstance.java": "edb0498ebe979829a449c71dc9c90d5c16575b9cd41a42f731e7e5231913d2eb",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationParameters.java": "29d16e31322049c5a2aa68cac1dcd1f24fa175947b5a1b7f5d35cc99ad440b71",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationRequest.java": "ddda77c0e58bacd6de5d5e58aa93e5f690a10c1d110cc1d70540142a31def649",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationRequestResolver.java": "886b83ca3ca6dea62bb166ef5323f8357fd3c3aea3456a1c81bb5fca6b2674c7",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationResolutionException.java": "c7d7992a674eadd2a839fb8117a68e3a97fcc7d8a8969cd141f97696142902b6",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationTargetRequest.java": "7dca0e19d7fea7dad49f7cedbf9ad663a7f6c2600fe66e3ef3850219423b1bc6",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/ApplyContext.java": "47b9505d83a9979cde5f92023a9a7dcbd4a2aeb8d51745c68b2e26bdf689ca65",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/ApplyResult.java": "c4ce033072c3df8fea05750928ef6c0faeb9a8eb23edb7365a8022113fa0120c",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/AuthorizationDecision.java": "c62672415600104ac13e4eefe05d5ca013f31566db395063bb754dde5fbec18c",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlan.java": "0886dbdcb705e90b1f6dae782cc77c7397c19e3f5fc3a623f6f3b68afea8694f",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanDigest.java": "aeb75df76a5427977c0f6a3d8d14511da6c140771a2ce44615c80d18df59e9c0",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanPreview.java": "12475f907cd003853ca5cd054812c2f60a6702bcceb5b5968a68d18b79908b1d",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/OperationPlanner.java": "c01e319a5dfd71a54fb05ee572f7d51e229b85d20e7787db999394e33a610277",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/PlanErrorCode.java": "65767188af0add681d1a7b1baf4a3fc36a60f6e943f18eeecfd3e72bdd9864fd",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/PlanException.java": "7ac7420787a16623891f8cab2bbff2e269fc9f8ebbfc67e6696fa067286fe5af",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/SubtitleCuePlanner.java": "ecc9a3b4026d51c3048ccd732bae69bcc67f7a9b041b5d45eba57a7e2f1648a6",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/TargetRevisionRef.java": "830ddf30c78343bb185b8cde6c9e446cc3569a376b5299600eda537e6a405b00",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/AddMediaClipCommand.java": "d1c80fa1321d724fdfbfce8b3ebf3fb403748cc48ee70d80ff38ab1abf70c423",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/AddMediaClipPreview.java": "ea81c64c9c9409e56c851bc32a145451ee3ff05f6519e49a5b127811cab8487c",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/AddMediaClipResult.java": "1c95bc74d00783fdfbbb404b0229d6c77f61661379fe0a9aef9df8395304a730",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/CanonicalOperationInvocationService.java": "dff6b2a3eff58d6ee7ddb8f8f39c6ec12aece625ad5e926d07b9fb173ef48709",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TimelineMediaClipOperationService.java": "3445e8a63b3dffe2bbda379475e900bc508051f84fac66e21625f5dc6252dff3",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/TimelineOperationException.java": "a95327f79b06256dbd5964d9a6288035b2f22f1e9e2a48d3f57ce3817ec3cf72",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/OperationPlanApplyService.java": "44d6dfb7fe81bf465145d0deff2f5f821df94bcb5311e2849a877f5b19bbae00",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/AuthorizableResourceRef.java": "0d5480a73113dad46a460df734c8f78e2af85f0a29a105dc6bde729dc94a4dfd",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/AuthorizationAction.java": "d81d141a81d6ee48df1c8a8d07bcbfd6fb0091f15a35d7ffd74e9540fb1c2b06",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/AuthorizationContext.java": "4e203c97e264ab93d6d88e955a4a73212837d53ef6e4e5af128172c7b8e3538a",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/AuthorizationDecision.java": "f91212d6ab675f6b79630066a5fb2c4b835fce5d4e2aeee5c3555e46f8617b6a",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/AuthorizationRequest.java": "073cea2503ab79e5a43fd40d0a7fd56105d47457c818a0e79ee81ece49b2a743",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/AuthorizationResourceType.java": "93507e3282ba2e3bb3129912f233ef6528bcf58014cf0b916f8dc3df3f0324b9",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/authorization/CanonicalActor.java": "e7cadaaa8325bb67dc5110e99cf68be9b05c810b72acc4e6e10c72ea87b7b81d",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/digest/CanonicalCommandFingerprint.java": "2806a006f7f840ffdcc9b3fe7d7545f5455534646e52aef759247c79f240707c",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/digest/ContentDigest.java": "9b909f58acf190e50ff2ac1c47a9c305e8780173f1d8db8e5e96d34fc0fd9d14",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/identity/ArtifactId.java": "84ba3f0930448050e7bb462999f0c6c0c2733d756a323c887c2b9edbfa6d5f97",
    "foundation/shared-kernel/src/main/java/com/example/platform/shared/time/MediaTime.java": "205d2a3abb31c6505517a57daa8cf50eb22b33e4561c1f6e8154b2b1a39f5e86",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/adapter/TimelineSnapshotService.java": "bacbe076e679ee1fbc516b71bc2ef2720014b23f2a69a0ce334de4c8968eb966",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/composition/TimelineCanonicalRejectionException.java": "a7b274409c017c0c0aaeda47f3630886e5ab6e2db0efc0210e23aaaacafc5c2c",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/composition/TimelineSourceValidation.java": "40b8cced5d35fb4e341a1ad768a9d51074a34461335dfdc6112dbf0efe203a81",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/composition/TimelineValidation.java": "6c92cf87a9c49979cc96a25d967372de10fae9b98fee5d1538059e20c355c704",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineMutationContext.java": "857dfaeb1cabe05700fddd04007a7d60b3b0c05dec3112de7ed13bf2dc60b4f2",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineRevisionCommandConflictException.java": "154e50f8c772ae3fdb11851035b4d520710819e8b12d92974302c127ddb90ae5",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineRevisionCommands.java": "cc9582dfe265410a72e3f580c1b08397c7350678beae10b62d74d6b459d7cd49",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/RevisionProvenance.java": "6fa96fefb96c8242f23e2d11e631106b3b25544b546b6c7a5f6c4e06c94b42c2",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineSnapshotQueries.java": "800a0e3a92d9b5d251616e26cae35bbb44683fda6e663164c1e618872dd4c953",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/api/revision/TimelineSnapshotView.java": "befa0d4fb1ff0d98ac64bfa1fa65d9de73f11be4d41784fb420a26670b0289f7",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/HeadUpdatePort.java": "97a4ef46cb8c7aaf87d421ee40f1bf638d53573f40e2ea3a7e1873c49641f911",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/HistoricalRevisionRestoreVerifier.java": "4e1db04235d1c5226723cd988f7de2fd1a4d40d44224e4912ae70e97aac5c4a9",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/InternalTimelineValidationService.java": "05aca962cd9191038c05a7ae1c6a88d6bcd5b9ff414fa39d3004bf3157a54152",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/ProjectRevisionNumberAllocator.java": "6a73b6fcf036dee4436e8a252b46217fe2bc9edc30f962e20cbe8b2e5397ddc8",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineArtifactPinExtractor.java": "c9145480210ab02f3c1c142f662819239db5bed87dd4e61bd7c11e94286295bf",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineArtifactPinValidator.java": "e250c3bd8e2476f8d8b5794c386d4dde6431d613081e6f69df6fe83863668059",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineDocumentCandidateMapper.java": "b8cfffcef4455d2712270d2ddd8c2bd0d616e64dccf52c711ae5a0b2ec0c10a4",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineDocumentJsonSerializer.java": "94f7ceaa396f0e853725fe6aeb04ba160b3f2b8a1a3885d03ab26281dd8bf84f",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionPersistencePort.java": "c59c4ba1bd607903ca8b8328789e3fc11f460f11c6638a3cc7e148bca78bc8f9",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionRefHeadUpdateAdapter.java": "6aaac36d7e5dbc73100d04c1ab6c6b8adceeb9c1c801cedcd1f440f6db54ea9b",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionRefMutation.java": "0b587f2305ae4fcce1cee5305a311433582a652c528c9023fd3278b198a54559",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineRevisionSaveService.java": "5e028704202086792ff37166c63c1ac1d46275b9d125a45a129b987f2c153923",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineClip.java": "0064789101a709e37bad0495d37e6ab101075cd3c6ef55dbcf31423f7b244cd2",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineClipId.java": "fbbe75799ec35aedd0fa7c98024185bb7b49a76dee73ee1b16f6711b90a7dd1a",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineContentDigester.java": "87add6b8e12abff7975700ded1b33a5e8befaee2cc00c2d7767b0902c06beab9",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineDocument.java": "89b8fe47d622c31f6be006e697140dca108181b8912a1fbfbe6f95cb788f211f",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonical/TimelineTrack.java": "6d3910b282248acf48f3d80af8a9748c1c591de3d8a01837a8b673fcccafa961",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonicalmodel/TimelineCandidate.java": "4039473937cce481057cadd58a34a917eefd2dba11e367267081c39f19b65699",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonicalmodel/TimelineCanonicalNormalizer.java": "010ca5883b0c2bed72eaef109bfa112dc5af46ba903a90c9c4833c42b27cf339",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonicalmodel/TimelineCanonicalValidator.java": "6483a9b08412d85e26f9b23c8b6df7be16a088874e38e14a418fc3f3757f316a",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonicalmodel/TimelineDiagnostic.java": "66f8c3163571ac4226f62ba55eb64cec0ffe743330a603f08dd504779c2a0a1a",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonicalmodel/TimelineModelPath.java": "f02daf20d7c4d927dcd0ae6ad740ef9d4073b707f0e5ec4628293d5ad762236c",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/canonicalmodel/TimelineValidationResult.java": "52fc87b77567e1bb4abf8f836aa0b7315e2ece4069f14e68357a482b5fa469df",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/revisioncommand/RevisionRef.java": "58a4322f58c9f7f8610ce65f47298858b7dc2b822fae382096dfeb952e1ba5d6",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaClip.java": "175949b2089f05c75bcdba390eb4aeaa3d0ed3fdb13778bb7eab3c2042b24cf0",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/clip/MediaStreamSourceBinding.java": "898180aa069c326d9f88b85cec4568091cc5b1d1df6108b91ae271d49472e391",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectInstance.java": "2cd3000310ae06efd56358c00c10584f77ff85f85ee2e478c60c453401d0e804",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectSemanticSnapshot.java": "559794ceb2764daf4161d7989897c7819883d90520a7c2b1564dd8834d6b5d62",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectSemanticSnapshotAuthority.java": "a3ee4985ad498cc887529b51d327fbf7371bf9e2f5836ad89327de60ce12c6a4",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/EffectSemanticSnapshotReference.java": "dbdbb15835d1a2d23c4da8776f9c7a6b6b1df2155bc29d7e57c36b04f6b06b61",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/effect/TimelineRevisionEffectSemanticCommitment.java": "277661895f1a5473807dcbee8d5ad7a672ce21bac761b56ddfcc88cc4acded23",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/ConstantRateTemporalMapping.java": "a26da6bfe5cd5f43ff860dd02ba91b5acb99111f25540297736c5ec493efeb47",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/semantics/temporal/PlaybackDirection.java": "24493f091aed65b4f6d491528c21652d5c202fc4cb05bdf045660b38d9ab692e",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/version/TimelineConflictException.java": "f8cabdf06fb444ec09a2d45977a84b062768170d8ee5d38964296f6a1e4703b4",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/version/TimelineRevision.java": "07584f20a4173746f0b5697950ee50289b4943bb996049a7d5142887f0afa2ed",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/version/TimelineRevisionSemanticContext.java": "ceb562976747d21c827e9c12d81beb2c0bd51d44dd75d2ebf4e9b32b736ef2ca",
    "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/version/TimelineRevisionSemanticContextStore.java": "704b4a78ddde04bb155d8f6a187dd23eb3d0221603c1197700e23881ca7e38db",
    "foundation/typed-schema-module/src/main/java/com/example/platform/typedschema/jooq/generated/timeline/tables/TimelineRevision.java": "fe5909c6c15f1248050ce0f50c9c0a246c3ea118e578aabd67a18f1100001dd1",
    "foundation/typed-schema-module/src/main/java/com/example/platform/typedschema/jooq/generated/timeline/tables/TimelineRevisionParent.java": "c045ebace2131fe5200d600f9afec6cda470408a2a4cf97c0b66cdf9f907c0a2",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowCursor.java": "24f820fc9e77feee66a6a24a7fd7902ed03a7be27b12641c8a5b66c30618986b",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowDataValidation.java": "253a6a56cb76f16518cdebd81751919585b31a786edc0e53336fe522939263f8",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowOperationValueJson.java": "fae3e1a2e9fb1e95955e21a564e2f6b00cb3ef753999d76ea5aa35d548b92066",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowPlan.java": "bbc2531082760243e67577bd52ab79198192c26e46ff01758d2a4835510f3117",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowPlanCodec.java": "ab11eb5123d7a167f318bce523caac4b6a8e1e51dc752b345cd67bd2c61a001a",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowPlanCompiler.java": "e9917a1481aa5ba75e74ce7f74d9d330de7172af0f15c10117bf9fa1663c89be",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowPlanValidator.java": "f361fefa67e94718ba2fc3282bb62d1b8d18353eb4481c4806177cc3c913f32c",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/plan/WorkflowStepIdentity.java": "0bb658bbd6d7ac78ce3efbcc20244f4068d13d8da93dd71d5c8e1293391f0f49",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/RunEvents.java": "907674397958f4b38fcbe83cf75a840818d058b815f8d03d92dd254107bd1f30",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/RunJson.java": "66c0b6c51e2c653a58065c0b57a7c4a213d8087322fd65948ab4ed13cda87a06",
    # The shared wait projection and its process-only registration carry no Operation writer.
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/ShotActivities.java": "7b531eeeca2f7321a59be4ade2a7525173647e8429ec9ee5e3ef53d106d21f99",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowRunProjections.java": "41ad685c7244f82c328fa14b762ecbb9cbe1f6314dd31e71afbfb7dc13f3abd9",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowActivities.java": "98352458de6206006eea6c68ae2a001aa14d42e9298f34e5f1df658395535389",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowAdmission.java": "275b7a072c16a532d0d15c603b36bfc518f18ee01b636b2cd55397938b1bbc15",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowDispatch.java": "2f2e022058fc0fef353179556b8eab76bc5295da2172b330f265ba56e1328cc7",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowRunController.java": "ed992218f3fedcf8465b690df136dc1dd0b31991e13e0d3b0c82af043d0bb031",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowRunService.java": "bc2575abe18637cf4f7f052d7e0596d1eba8d01879dbe92c6d5ce782c26bfafc",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/run/WorkflowRunStore.java": "10ed5caa6e7b548dd159ba037efd7b813ec4b6697e36fa7026bf4b060aaef5d3",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/temporal/PlanWalkActivities.java": "db8b80337946f6be8a34c8acc8cc2d28c13e820ba14ffbb1b22f151047903025",
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/temporal/PlanWalkWorkflow.java": "b13e5687442edfe779607b0c9546214da8632b351d14c6647d9c1f25132e2f96",
    # N93 adds a grant-checked local queue and one attempt for generated pictures.
    "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/temporal/PlanWalkWorkflowImpl.java": "d47f7a47d1c1d520c8974152fbcef9463c16c50ebbdd84faf627c022bfbfad7c",
}

LAW_ORDER = (
    "OPERATION_REQUEST_AUTHORITY_COUNT",
    "NEW_OPERATION_REQUEST_PEER_TYPE_COUNT",
    "OPERATION_INVOCATION_PORT_AUTHORITY_COUNT",
    "OPERATION_INVOCATION_PORT_IMPLEMENTATION_COUNT",
    "WORKFLOW_PEER_INVOCATION_PORT_COUNT",
    "WORKFLOW_PEER_OPERATION_RESULT_AUTHORITY_COUNT",
    "LEGACY_WORKFLOW_INVOCATION_PORT_DEFINITION_COUNT",
    "LEGACY_WORKFLOW_OPERATION_RESULT_DEFINITION_COUNT",
    "WORKFLOW_OPERATION_PLAN_IMPORT_COUNT",
    "WORKFLOW_OPERATION_PLANNER_IMPORT_COUNT",
    "WORKFLOW_TIMELINE_WRITER_IMPORT_COUNT",
    "WORKFLOW_GENERIC_TIMELINE_PATCH_USAGE_COUNT",
    "WORKFLOW_JOOQ_IMPORT_COUNT",
    "WORKFLOW_CANONICAL_MEDIA_WRITER_COUNT",
    "WORKFLOW_OPERATION_RESULT_REAUTHORING_COUNT",
    "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT",
    "WORKFLOW_TO_OPERATION_UNEXPOSED_DEPENDENCY_COUNT",
    "WORKFLOW_OPERATION_INVOCATION_ALLOWED_DEPENDENCY_COUNT",
    "WORKFLOW_BROAD_OPERATION_ALLOWED_DEPENDENCY_COUNT",
    "BROAD_OPERATION_PACKAGE_EXPOSURE_COUNT",
    "FORBIDDEN_INVOCATION_PUBLIC_SIGNATURE_TYPE_COUNT",
    "REQUEST_CONTROLLED_ACTOR_AUTHORITY_COUNT",
    "REQUEST_CONTROLLED_ADMIN_AUTHORITY_COUNT",
    "DUPLICATE_TENANT_AUTHORITY_COUNT",
    "WORKFLOW_PROVENANCE_AS_CANONICAL_AUTHORITY_COUNT",
    "H8_PROVIDER_BINDING_FIELD_COUNT",
    "H8_WORKER_BINDING_FIELD_COUNT",
    "H8_DEVICE_BINDING_FIELD_COUNT",
    "H8_STORAGE_IMPLEMENTATION_IMPORT_COUNT",
    "MUTABLE_LATEST_FALLBACK_COUNT",
    "REFLECTION_OPERATION_EXECUTION_FALLBACK_COUNT",
    "GENERIC_OPERATION_PLANNER_FALLBACK_COUNT",
    "EXECUTABLE_OPERATION_DEFINITION_COUNT",
    "DUPLICATE_OPERATION_INVOCATION_RESULT_AUTHORITY_COUNT",
    "DUPLICATE_OPERATION_INVOCATION_FAILURE_AUTHORITY_COUNT",
    "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT",
    "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT",
    "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT",
    "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT",
    "H8_PUBLIC_HTTP_ROUTE_AUTHORITY_COUNT",
    "H8_SCHEMA_MUTATION_AUTHORITY_COUNT",
    "H8_JOOQ_GENERATED_MUTATION_AUTHORITY_COUNT",
    "CAMELCASE_SCHEMA_MARKER_ESCAPE_COUNT",
    "UNSUPPORTED_OPERATION_FAIL_CLOSED_MISSING_COUNT",
    "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",
    "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT",
    "H8_NEW_TIMELINE_WRITER_COUNT",
    "H8_NEW_HEAD_AUTHORITY_COUNT",
    "H8_NEW_OPERATION_PLAN_AUTHORITY_COUNT",
    "CANONICAL_TIMELINE_HEAD_AUTHORITY_COUNT",
    "CANONICAL_TIMELINE_MUTATION_WRITER_AUTHORITY_COUNT",
    "H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT",
    "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
    "UNCLASSIFIED",
)

ONE_LAWS = {
    "OPERATION_REQUEST_AUTHORITY_COUNT",
    "OPERATION_INVOCATION_PORT_AUTHORITY_COUNT",
    "OPERATION_INVOCATION_PORT_IMPLEMENTATION_COUNT",
    "WORKFLOW_OPERATION_INVOCATION_ALLOWED_DEPENDENCY_COUNT",
    "EXECUTABLE_OPERATION_DEFINITION_COUNT",
    "CANONICAL_TIMELINE_HEAD_AUTHORITY_COUNT",
    "CANONICAL_TIMELINE_MUTATION_WRITER_AUTHORITY_COUNT",
}

CONTRACT_SUFFIXES = (
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationPort.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationContext.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationResult.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationFailureCode.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/OperationInvocationException.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationRequest.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionId.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationDefinitionVersion.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationTargetRequest.java",
    "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/OperationParameters.java",
)

CONTRACT_FQ_TYPES = {
    suffix.rsplit("/", 1)[-1].removesuffix(".java"): (
        "com.example.platform.operation.invocation."
        if "/invocation/" in suffix
        else "com.example.platform.operation.operation.")
    + suffix.rsplit("/", 1)[-1].removesuffix(".java")
    for suffix in CONTRACT_SUFFIXES
}

# Runtime roles are declared by Java type, not directory. This keeps the
# universe location-independent while making every authority-bearing role an
# explicit guard decision. The Timeline writer/ref types are lower canonical
# boundaries: they are classified so traversal cannot mistake them for an H8
# helper, but their existing authority is not transferred to H8.
CLASSIFIED_RUNTIME_FQ_TYPES = {
    # EP07 adds real Workflow consumers of the same invocation contract, not peer invocation authority.
    "com.example.platform.workflow.run.WorkflowActivities": "workflow-operation-consumer",
    "com.example.platform.workflow.run.WorkflowAdmission": "workflow-operation-consumer",
    "com.example.platform.operation.invocation.OperationInvocationPort": "public-contract",
    "com.example.platform.operation.invocation.OperationInvocationContext": "public-contract",
    "com.example.platform.operation.invocation.OperationInvocationResult": "public-result-authority",
    "com.example.platform.operation.invocation.OperationInvocationFailureCode": "public-failure-authority",
    "com.example.platform.operation.invocation.OperationInvocationException": "public-failure-authority",
    "com.example.platform.operation.operation.OperationRequest": "public-contract",
    "com.example.platform.operation.operation.OperationDefinitionId": "public-contract",
    "com.example.platform.operation.operation.OperationDefinitionVersion": "public-contract",
    "com.example.platform.operation.operation.OperationTargetRequest": "public-contract",
    "com.example.platform.operation.operation.OperationParameters": "public-contract",
    "com.example.platform.operation.application.CanonicalOperationInvocationService": "canonical-adapter",
    "com.example.platform.operation.application.SourcePlacementGeometry": "planning-value",
    "com.example.platform.artifact.app.ArtifactSourceFactsQuery": "read-only-dependency",
    "com.example.platform.operation.application.TimelineMediaClipOperationService": "delegated-coordinator",
    "com.example.platform.operation.application.TimelineOperationException": "internal-delegated-failure",
    "com.example.platform.operation.application.TimelineBatchCommandMapper": "operation-mechanic",
    "com.example.platform.operation.application.OperationPlanApplyService": "lower-apply-boundary",
    "com.example.platform.timeline.app.TimelineRevisionSaveService": "canonical-timeline-writer",
    "com.example.platform.timeline.api.revision.TimelineRevisionCommands": "public-contract",
    "com.example.platform.timeline.app.HeadUpdatePort": "canonical-head-port",
    "com.example.platform.timeline.app.TimelineRevisionRefMutation": "canonical-head-authority",
    "com.example.platform.timeline.app.TimelineRevisionRefHeadUpdateAdapter": "canonical-head-adapter",
    # Delegated operation services, their planner/digest helpers, canonical DTOs, and
    # published-port HTTP consumers are runtime mechanics, not H8 invocation authority escapes.
    "com.example.platform.operation.application.TextOperationService": "delegated-operation-service",
    "com.example.platform.operation.application.AlignmentOperationService": "delegated-operation-service",
    "com.example.platform.operation.operation.TextOperationPlanner": "operation-mechanic",
    "com.example.platform.operation.operation.ParameterDigest": "operation-mechanic",
    "com.example.platform.operation.plan.SubtitleCuePlanner": "operation-mechanic",
    "com.example.platform.observability.context.TraceKeys": "observability-vocabulary",
    "com.example.platform.timeline.canonical.TimelineMetadata": "canonical-dto",
    "com.example.platform.timeline.canonical.TrackType": "canonical-dto",
    "com.example.platform.web.render.TimelineMediaClipOperationController": "public-http-consumer",
    "com.example.platform.web.render.TimelineClipEditOperationController": "public-http-consumer",
    "com.example.platform.web.render.TimelineInitializeOperationController": "public-http-consumer",
    "com.example.platform.web.media.McpMediaToolsController": "public-http-consumer",
    "com.example.platform.timeline.semantics.selection.TimelineSelectionException": "canonical-selection-failure",
}

# These are the existing operation mechanics reached by the delegated H7
# coordinator. They are classified dependencies, never public H8 authority.
CLASSIFIED_OPERATION_MECHANICS_FQ_TYPES = {
    "com.example.platform.operation.operation.OperationErrorCode",
    "com.example.platform.operation.operation.OperationInstance",
    "com.example.platform.operation.operation.OperationRequestResolver",
    "com.example.platform.operation.plan.ApplyResult",
    "com.example.platform.operation.plan.OperationPlan",
    "com.example.platform.operation.plan.OperationPlanDigest",
    "com.example.platform.operation.plan.OperationPlanPreview",
    "com.example.platform.operation.plan.OperationPlanner",
}

# Exact direct production dependencies of the canonical adapter, delegated H7
# coordinator, and lower apply boundary. A newly called production helper has
# to be classified here deliberately; otherwise UNCLASSIFIED fails closed.
KNOWN_RUNTIME_DIRECT_DEPENDENCY_FQ_TYPES = {
    "com.example.platform.timeline.api.revision.TimelineRevisionCommands",
    "com.example.platform.timeline.api.composition.TimelineValidation",
    "com.example.platform.timeline.api.composition.TimelineSourceValidation",
    "com.example.platform.media.domain.stream.MediaStreamId",
    "com.example.platform.operation.invocation.OperationInvocationContext",
    "com.example.platform.operation.invocation.OperationInvocationException",
    "com.example.platform.operation.invocation.OperationInvocationFailureCode",
    "com.example.platform.operation.invocation.OperationInvocationPort",
    "com.example.platform.operation.invocation.OperationInvocationResult",
    "com.example.platform.operation.operation.OperationDefinition",
    "com.example.platform.operation.operation.OperationErrorCode",
    "com.example.platform.operation.operation.OperationInstance",
    "com.example.platform.operation.operation.OperationParameters",
    "com.example.platform.operation.operation.OperationRequest",
    "com.example.platform.operation.operation.OperationRequestResolver",
    "com.example.platform.operation.operation.OperationResolutionException",
    "com.example.platform.operation.operation.OperationTargetRequest",
    "com.example.platform.operation.plan.ApplyContext",
    "com.example.platform.operation.plan.ApplyResult",
    "com.example.platform.operation.plan.AuthorizationDecision",
    "com.example.platform.operation.plan.OperationPlan",
    "com.example.platform.operation.plan.OperationPlanPreview",
    "com.example.platform.operation.plan.OperationPlanner",
    "com.example.platform.operation.plan.PlanErrorCode",
    "com.example.platform.operation.plan.PlanException",
    "com.example.platform.operation.plan.TargetRevisionRef",
    "com.example.platform.operation.application.AddMediaClipCommand",
    "com.example.platform.operation.application.AddMediaClipPreview",
    "com.example.platform.operation.application.AddMediaClipResult",
    "com.example.platform.operation.application.CanonicalOperationInvocationService",
    "com.example.platform.operation.application.TimelineMediaClipOperationService",
    "com.example.platform.operation.application.TimelineOperationException",
    "com.example.platform.operation.application.OperationPlanApplyService",
    "com.example.platform.shared.authorization.AuthorizableResourceRef",
    "com.example.platform.shared.authorization.AuthorizationAction",
    "com.example.platform.shared.authorization.AuthorizationContext",
    "com.example.platform.shared.authorization.AuthorizationDecision",
    "com.example.platform.identity.api.authorization.AuthorizationDecisionPort",
    "com.example.platform.shared.authorization.AuthorizationRequest",
    "com.example.platform.shared.authorization.AuthorizationResourceType",
    "com.example.platform.shared.authorization.CanonicalActor",
    "com.example.platform.shared.digest.CanonicalCommandFingerprint",
    "com.example.platform.shared.digest.ContentDigest",
    "com.example.platform.shared.identity.ArtifactId",
    "com.example.platform.shared.time.MediaTime",
    "com.example.platform.timeline.app.HeadUpdatePort",
    "com.example.platform.timeline.app.InternalTimelineValidationService",
    "com.example.platform.timeline.api.composition.TimelineCanonicalRejectionException",
    "com.example.platform.timeline.api.revision.TimelineMutationContext",
    "com.example.platform.timeline.api.revision.TimelineRevisionCommandConflictException",
    "com.example.platform.timeline.app.TimelineRevisionSaveService",
    "com.example.platform.timeline.app.TimelineSourceReferenceValidator",
    "com.example.platform.timeline.canonical.TimelineClipId",
    "com.example.platform.timeline.canonical.TimelineContentDigester",
    "com.example.platform.timeline.canonical.TimelineDocument",
    "com.example.platform.timeline.canonical.TimelineTrack",
    "com.example.platform.timeline.canonicalmodel.TimelineDiagnostic",
    "com.example.platform.timeline.revisioncommand.RevisionRef",
    "com.example.platform.timeline.semantics.clip.MediaClip",
    "com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding",
    "com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping",
    "com.example.platform.timeline.semantics.temporal.PlaybackDirection",
    "com.example.platform.timeline.version.TimelineConflictException",
    "com.example.platform.timeline.version.TimelineRevision",
}

INTERNAL_RESULT_PROJECTIONS = {
    "com.example.platform.operation.application.SourcePlacementGeometry": "planning-value",
    "com.example.platform.artifact.app.ArtifactSourceFactsQuery": "read-only-dependency",
    "com.example.platform.operation.application.TimelineMediaClipOperationService": {
        "InvocationOutcome", "ExecutionOutcome",
    },
}
INTERNAL_FAILURE_PROJECTIONS = {
    "com.example.platform.operation.application.TimelineOperationException": {
        "TimelineOperationException", "Code",
    },
}

CANONICAL_INVOCATION_RESULT_OWNER = (
    "com.example.platform.operation.invocation.OperationInvocationResult")
CANONICAL_INVOCATION_FAILURE_OWNERS = {
    "com.example.platform.operation.invocation.OperationInvocationFailureCode",
    "com.example.platform.operation.invocation.OperationInvocationException",
}

CENTRAL_FLYWAY_ROOT = "applications/platform-app/src/main/resources/db/migration/"
CENTRAL_SCHEMA_GENERATION_ROOT = "foundation/typed-schema-module/"
CENTRAL_GENERATED_JOOQ_ROOT = (
    "foundation/typed-schema-module/src/main/java/com/example/platform/typedschema/jooq/generated/"
)

FORBIDDEN_SIGNATURE_TYPES = (
    "OperationRequestResolver", "OperationInstance", "OperationDefinition", "OperationRegistry",
    "OperationPlanner", "OperationPlan", "OperationPlanPreview", "PlannedChange", "ApplyContext",
    "AuthorizationDecision", "ApplyResult", "OperationPlanApplyService", "TimelineRevisionSaveService",
    "TimelineRevisionCommands", "TimelinePatch", "TimelineRevisionPersistence", "TimelineRevisionRepository", "HeadUpdatePort",
    "TimelineRevisionRefMutation", "DSLContext", "org.jooq", "Provider", "Worker", "Runtime",
)

WORKFLOW_ALLOWED_OPERATION_IMPORTS = {
    "com.example.platform.operation.invocation.OperationInvocationPort",
    "com.example.platform.operation.invocation.OperationInvocationContext",
    "com.example.platform.operation.invocation.OperationInvocationResult",
    "com.example.platform.operation.invocation.OperationInvocationFailureCode",
    "com.example.platform.operation.invocation.OperationInvocationException",
    "com.example.platform.operation.operation.OperationRequest",
    "com.example.platform.operation.operation.OperationDefinitionId",
    "com.example.platform.operation.operation.OperationDefinitionVersion",
    "com.example.platform.operation.operation.OperationTargetRequest",
    "com.example.platform.operation.operation.OperationParameters",
}

TYPE_DECLARATION = re.compile(
    r"\b(?:public\s+)?(?:final\s+|sealed\s+|non-sealed\s+|abstract\s+)*"
    r"(?:class|interface|record|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)")
TYPE_DECLARATION_WITH_MODIFIERS = re.compile(
    r"\b(?P<modifiers>(?:(?:public|protected|private|static|final|sealed|"
    r"non-sealed|abstract)\s+)*)"
    r"(?:class|interface|record|enum)\s+(?P<name>[A-Za-z_$][A-Za-z0-9_$]*)")
PUBLIC_TYPE_DECLARATION = re.compile(
    r"\bpublic\s+(?:final\s+|sealed\s+|non-sealed\s+|abstract\s+)*"
    r"(?:class|interface|record|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)")
ANNOTATED_PUBLIC_TYPE = re.compile(
    r"@(?:org\.springframework\.modulith\.)?NamedInterface\(\s*\"invocation\"\s*\)\s*"
    r"public\s+(?:final\s+|sealed\s+|non-sealed\s+|abstract\s+)*"
    r"(?:class|interface|record|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)")
IMPORT = re.compile(r"(?m)^\s*import\s+([^;]+);")
PACKAGE = re.compile(r"(?m)^\s*package\s+([A-Za-z_$][\w.$]*)\s*;")
JAVA_WORD = re.compile(r"\b[A-Za-z_$][A-Za-z0-9_$]*\b")
JAVA_QUALIFIED_NAME = re.compile(
    r"\b(?:[a-z_$][A-Za-z0-9_$]*\.)+[A-Z_$][A-Za-z0-9_$]*"
    r"(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*")
JAVA_COMMENT_OR_LITERAL = re.compile(
    r'(\"\"\".*?\"\"\")|(\"(?:\\.|[^\"\\])*\")|'
    r"('(?:\\.|[^'\\])*')|(/\*.*?\*/|//[^\n]*)",
    flags=re.DOTALL)

DIRECT_PREPARATION_AUTHORIZATION = re.compile(
    r"requirePreparationAuthorization\s*\(\s*tenantId\s*,\s*projectId\s*,\s*"
    r"actor\s*,\s*TIMELINE_READ\s*\)\s*;",
    flags=re.DOTALL)
JAVA_CALL = re.compile(
    r"\b([A-Za-z_$][A-Za-z0-9_$]*"
    r"(?:\s*\.\s*[A-Za-z_$][A-Za-z0-9_$]*)*)\s*\(")
AUTHORIZATION_HELPER_ALLOWED_CALLS = {
    "Objects.requireNonNull",
    "Objects.equals",
    "actor.tenantId",
    "TimelineOperationException",
    "List.of",
    "authorizationPort.decide",
    "AuthorizationRequest",
    "AuthorizableResourceRef",
    "AuthorizationContext",
    "Map.of",
    "decision.allowed",
}
PREPARATION_MECHANIC = re.compile(
    r"\b(?:prepare|prepareInternal|toOperationRequest|findById|findPayloadDocument|"
    r"timelineContentDigest|resolve|validate|plan|apply|findLatest|loadLatest|"
    r"resolveLatest|findCurrent|loadCurrent|readRef|writeRef|saveRevision|"
    r"saveRevisionForCommand|insertRevision|advanceHead|updateHead|moveRef|setHead)\s*\(|"
    r"\b(?:revisionSaveService|sourceValidator|timelineValidator|planner|applyService|"
    r"OperationRequestResolver|OperationPlanner|OperationPlanApplyService|"
    r"TimelineRevisionSaveService|TimelineRevisionCommands|TimelineSourceReferenceValidator|TimelineSourceValidation|"
    r"InternalTimelineValidationService|TimelineValidation|TimelineRevisionRepository|"
    r"TimelineRevisionPersistence|TimelineRevisionRefMutation|HeadUpdatePort)\b")


@dataclass(frozen=True)
class Evaluation:
    counts: dict[str, int]
    details: tuple[str, ...]

    @property
    def passed(self) -> bool:
        return evaluation_passes(self.counts, LAW_ORDER)


def law_definition_errors(law_order: tuple[str, ...]) -> tuple[str, ...]:
    """Validate the executable law census independently of an evaluation."""
    errors: list[str] = []
    if len(law_order) != REQUIRED_LAW_COUNT:
        errors.append(
            f"law census size {len(law_order)} does not equal {REQUIRED_LAW_COUNT}")
    if len(set(law_order)) != len(law_order):
        errors.append("law census contains duplicate names")
    missing_expectations = ONE_LAWS - set(law_order)
    if missing_expectations:
        errors.append("one-valued laws missing: " + ",".join(sorted(missing_expectations)))
    return tuple(errors)


def evaluation_passes(counts: dict[str, int], law_order: tuple[str, ...]) -> bool:
    return not law_definition_errors(law_order) and all(
        counts.get(name, -1) == (1 if name in ONE_LAWS else 0)
        for name in law_order)


def translate_java_unicode_escapes(source: str) -> tuple[str, tuple[str, ...]]:
    """Apply Java's raw-input Unicode translation before lexical analysis.

    A raw backslash is eligible only after an even-length translated backslash
    run. This preserves ordinary Java spellings such as ``"\\\\u001f"`` while
    still decoding the repeated-u form (``\\uuuu0041``). An eligible ``\\u``
    prefix without exactly four hexadecimal digits is an invalid Java Unicode
    escape and therefore a fail-closed input error.
    """
    translated: list[str] = []
    errors: list[str] = []
    index = 0
    while index < len(source):
        char = source[index]
        if char != "\\":
            translated.append(char)
            index += 1
            continue
        preceding_backslashes = 0
        for previous in reversed(translated):
            if previous != "\\":
                break
            preceding_backslashes += 1
        eligible = preceding_backslashes % 2 == 0
        if not eligible or index + 1 >= len(source) or source[index + 1] != "u":
            translated.append(char)
            index += 1
            continue
        marker_end = index + 1
        while marker_end < len(source) and source[marker_end] == "u":
            marker_end += 1
        digits = source[marker_end:marker_end + 4]
        if len(digits) != 4 or not re.fullmatch(r"[0-9a-fA-F]{4}", digits):
            errors.append(f"invalid Java Unicode escape at offset {index}")
            translated.append(" ")
            index = marker_end
            continue
        translated.append(chr(int(digits, 16)))
        index = marker_end + 4
    return "".join(translated), tuple(errors)


def strip_java_comments(source: str) -> str:
    """Strip comments while retaining strings, text blocks, and line positions."""
    def retain_literal(match: re.Match[str]) -> str:
        if match.group(1) or match.group(2) or match.group(3):
            return match.group()
        return "".join("\n" if char == "\n" else " " for char in match.group())

    return JAVA_COMMENT_OR_LITERAL.sub(retain_literal, source)


@lru_cache(maxsize=None)
def normalized_java_source(source: str) -> tuple[str, tuple[str, ...]]:
    translated, errors = translate_java_unicode_escapes(source)
    return strip_java_comments(translated), errors


def strip_sql_comments(source: str) -> str:
    return re.sub(r"--[^\n]*", " ", re.sub(r"/\*.*?\*/", " ", source, flags=re.DOTALL))


def mask_literals(source: str) -> str:
    return re.sub(r'\"(?:\\.|[^\"\\])*\"|\'(?:\\.|[^\'\\])*\'',
                  lambda match: " " * len(match.group()), source, flags=re.DOTALL)


def method_body(source: str, method_name: str) -> str:
    structural = mask_literals(source)
    declaration = re.compile(
        r"(?m)^[ \t]*(?:(?:public|protected|private)\s+(?:static\s+)?[\w<>.?]+|"
        r"(?:static\s+)?(?:[A-Z_$][\w<>.?]*|void))\s+"
        + re.escape(method_name) + r"\s*\(")
    matches = list(declaration.finditer(structural))
    if len(matches) != 1:
        return ""
    opening = structural.find("{", matches[0].end())
    if opening < 0:
        return ""
    depth = 0
    for index in range(opening, len(structural)):
        if structural[index] == "{":
            depth += 1
        elif structural[index] == "}":
            depth -= 1
            if depth == 0:
                return source[opening + 1:index]
    return ""


def first_executable_top_level_statement(body: str) -> str:
    """Return the first non-empty top-level Java statement.

    A leading control-flow block, lambda, conditional, or local declaration is
    deliberately returned together with its terminating semicolon. It therefore
    cannot masquerade as the required direct authorization call.
    """
    structural = mask_literals(body)
    start = 0
    while start < len(structural):
        if structural[start].isspace() or structural[start] == ";":
            start += 1
            continue
        break
    parentheses = 0
    brackets = 0
    braces = 0
    for index in range(start, len(structural)):
        char = structural[index]
        if char == "(":
            parentheses += 1
        elif char == ")":
            parentheses -= 1
        elif char == "[":
            brackets += 1
        elif char == "]":
            brackets -= 1
        elif char == "{":
            braces += 1
        elif char == "}":
            braces -= 1
        elif char == ";" and parentheses == brackets == braces == 0:
            return body[start:index + 1].strip()
    return body[start:].strip()


def has_required_preparation_authorization_first(body: str) -> bool:
    statement = first_executable_top_level_statement(body)
    return bool(DIRECT_PREPARATION_AUTHORIZATION.fullmatch(mask_literals(statement)))


def brace_depth_at(source: str, position: int) -> int:
    structural = mask_literals(source[:position])
    return structural.count("{") - structural.count("}")


def matching_delimiter(source: str, opening: int, opener: str, closer: str) -> int:
    """Return the matching delimiter position in already masked Java source."""
    if opening < 0 or opening >= len(source) or source[opening] != opener:
        return -1
    depth = 0
    for index in range(opening, len(source)):
        if source[index] == opener:
            depth += 1
        elif source[index] == closer:
            depth -= 1
            if depth == 0:
                return index
    return -1


def top_level_if_blocks(source: str) -> tuple[tuple[str, str, int], ...]:
    """Extract direct if blocks; nested/dead/try-wrapped checks are excluded."""
    structural = mask_literals(source)
    blocks: list[tuple[str, str, int]] = []
    search_from = 0
    while (match := re.search(r"\bif\s*\(", structural[search_from:])) is not None:
        start = search_from + match.start()
        opening_condition = structural.find("(", start)
        closing_condition = matching_delimiter(
            structural, opening_condition, "(", ")")
        if closing_condition < 0:
            break
        opening_body = closing_condition + 1
        while opening_body < len(structural) and structural[opening_body].isspace():
            opening_body += 1
        if opening_body >= len(structural) or structural[opening_body] != "{":
            search_from = closing_condition + 1
            continue
        closing_body = matching_delimiter(structural, opening_body, "{", "}")
        if closing_body < 0:
            break
        if brace_depth_at(structural, start) == 0:
            blocks.append((
                source[opening_condition + 1:closing_condition],
                source[opening_body + 1:closing_body],
                start))
        search_from = closing_body + 1
    return tuple(blocks)


def named_direct_block(source: str, declaration: str) -> str:
    """Return a uniquely named direct block, such as a compact constructor."""
    structural = mask_literals(source)
    matches = list(re.finditer(declaration + r"\s*\{", structural))
    if len(matches) != 1:
        return ""
    opening = structural.find("{", matches[0].start())
    closing = matching_delimiter(structural, opening, "{", "}")
    return source[opening + 1:closing] if closing >= 0 else ""


def exact_throw_statement(body: str, required_expression: str | None = None) -> bool:
    """Prove that a branch consists of one unconditional throw statement."""
    structural = mask_literals(body).strip()
    if not re.fullmatch(r"throw\s+[^;]+;", structural, flags=re.DOTALL):
        return False
    return required_expression is None or bool(re.search(
        required_expression, body, flags=re.MULTILINE | re.DOTALL))


def normalized_expression(expression: str) -> str:
    return re.sub(r"\s+", "", mask_literals(expression))


def exact_base_hash_fail_closed(operation_request: str) -> bool:
    """Require null and blank base hashes to reach a direct rejection."""
    constructor = named_direct_block(
        operation_request, r"\bpublic\s+OperationRequest")
    if not constructor or re.search(
            r"\bbaseContentHash\s*(?<![=!<>])=(?!=)|"
            r"\b(?:default|fallback)[A-Za-z0-9_$]*\s*\(",
            mask_literals(constructor), flags=re.IGNORECASE):
        return False
    null_predicates = {
        "baseContentHash==null", "null==baseContentHash",
        "Objects.isNull(baseContentHash)",
    }
    blank_predicates = {
        "baseContentHash.isBlank()", "baseContentHash.trim().isEmpty()",
    }
    null_rejected = False
    blank_rejected = False
    for condition, body, _ in top_level_if_blocks(constructor):
        if not exact_throw_statement(body):
            continue
        normalized = normalized_expression(condition)
        if normalized in null_predicates:
            null_rejected = True
        if normalized in blank_predicates:
            blank_rejected = True
        for null_predicate in null_predicates:
            for blank_predicate in blank_predicates:
                if normalized in {
                        null_predicate + "||" + blank_predicate,
                        blank_predicate + "||" + null_predicate}:
                    null_rejected = True
                    blank_rejected = True
    # Objects.requireNonNull is a mechanically known null rejection and may be
    # paired with a separate direct blank rejection.
    if re.search(
            r"(?m)^\s*Objects\s*\.\s*requireNonNull\s*\(\s*baseContentHash\b[^;]*;",
            mask_literals(constructor)):
        null_rejected = True
    return null_rejected and blank_rejected


def exact_unsupported_operation_guard(invoke_body: str, delegate: str) -> bool:
    """Bind the typed unsupported rejection and the frozen definition check to dispatch."""
    delegate_position = invoke_body.find(delegate)
    if delegate_position < 0:
        return False
    typed_throw = (
        r"throw\s+failure\s*\(\s*OperationInvocationFailureCode\s*\.\s*"
        r"UNSUPPORTED_OPERATION\s*,\s*\"unsupported-operation\"\s*\)\s*;")
    head = invoke_body[:delegate_position]
    gated = any(
        exact_throw_statement(body, typed_throw)
        for _, body, position in top_level_if_blocks(invoke_body)
        if position < delegate_position)
    exact_version = ("OperationDefinition.V1.ADD_MEDIA_CLIP.version()"
                     ".equals(request.version())")
    exact_id = ("OperationDefinition.V1.ADD_MEDIA_CLIP.definitionId()"
                ".equals(request.definitionId())")
    exact_definition = bool(
        re.search(r"!\s*" + re.escape(exact_version), head)
        or re.search(r"!\s*" + re.escape(exact_id), head))
    return gated and exact_definition


def exact_authorization_decision_binding(execute_body: str) -> bool:
    """Prove securityDecision.allowed() selects allow vs deny before apply."""
    structural = mask_literals(execute_body)
    # The one declaration assignment must remain the only binding. Replacing
    # the port result through a later reassignment invalidates authorization.
    if occurrences(r"\bsecurityDecision\s*=(?!=)", structural) != 1:
        return False
    ternary = re.search(
        r"\bAuthorizationDecision\s+(?P<name>[A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*"
        r"securityDecision\s*\.\s*allowed\s*\(\s*\)\s*\?\s*"
        r"AuthorizationDecision\s*\.\s*allow\s*\([^;]*\)\s*:\s*"
        r"AuthorizationDecision\s*\.\s*deny\s*\([^;]*\)\s*;",
        structural, flags=re.DOTALL)
    if ternary and brace_depth_at(structural, ternary.start()) != 0:
        ternary = None
    bound_name = ternary.group("name") if ternary else ""
    binding_end = ternary.end() if ternary else -1
    if not ternary:
        if_binding = re.search(
            r"\bAuthorizationDecision\s+(?P<if_name>[A-Za-z_$][A-Za-z0-9_$]*)\s*;\s*"
            r"if\s*\(\s*securityDecision\s*\.\s*allowed\s*\(\s*\)\s*\)\s*\{\s*"
            r"(?P=if_name)\s*=\s*AuthorizationDecision\s*\.\s*allow\s*\([^;]*\)\s*;\s*"
            r"\}\s*else\s*\{\s*(?P=if_name)\s*=\s*"
            r"AuthorizationDecision\s*\.\s*deny\s*\([^;]*\)\s*;\s*\}",
            structural, flags=re.DOTALL)
        if if_binding and brace_depth_at(structural, if_binding.start()) == 0:
            bound_name = if_binding.group("if_name")
            binding_end = if_binding.end()
    if not bound_name:
        return False
    apply_context = re.search(
        r"\bApplyContext\s+[A-Za-z_$][A-Za-z0-9_$]*\s*=\s*new\s+ApplyContext\s*"
        r"\([^;]*\b" + re.escape(bound_name) + r"\b[^;]*\)\s*;",
        structural[binding_end:], flags=re.DOTALL)
    apply_call = structural.find("applyService.apply", binding_end)
    return apply_context is not None and apply_call > binding_end + apply_context.end()


def authorization_helper_is_narrow(body: str) -> bool:
    """Keep the pre-hydration helper limited to identity checks and auth I/O."""
    structural = mask_literals(body)
    if not structural.strip() or PREPARATION_MECHANIC.search(structural):
        return False
    calls = {
        re.sub(r"\s+", "", match.group(1))
        for match in JAVA_CALL.finditer(structural)
        if match.group(1) not in {"if", "for", "while", "switch", "catch", "synchronized"}
    }
    if not calls.issubset(AUTHORIZATION_HELPER_ALLOWED_CALLS):
        return False
    direct_decision = re.search(
        r"\bvar\s+decision\s*=\s*authorizationPort\s*\.\s*decide\s*\(",
        structural)
    return (
        direct_decision is not None
        and brace_depth_at(structural, direct_decision.start()) == 0
        and occurrences(r"\bauthorizationPort\s*\.\s*decide\s*\(", structural) == 1
        and occurrences(r"\bdecision\s*\.\s*allowed\s*\(", structural) == 1)


def ordered(source: str, tokens: tuple[str, ...]) -> bool:
    position = -1
    for token in tokens:
        position = source.find(token, position + 1)
        if position < 0:
            return False
    return True


def is_exact_plan_changed_throw(body: str) -> bool:
    """Require one typed throw statement and no fall-through statement."""
    structural = mask_literals(body).strip()
    prefix = re.match(
        r"throw\s+new\s+TimelineOperationException\s*\(\s*"
        r"TimelineOperationException\s*\.\s*Code\s*\.\s*PLAN_CHANGED\s*,",
        structural)
    if prefix is None:
        return False
    opening = structural.find("(")
    depth = 0
    for index in range(opening, len(structural)):
        if structural[index] == "(":
            depth += 1
        elif structural[index] == ")":
            depth -= 1
            if depth == 0:
                return structural[index + 1:].strip() == ";"
    return False


def is_exact_timeline_throw(body: str, code: str) -> bool:
    """Require one unconditional typed TimelineOperationException throw."""
    structural = mask_literals(body).strip()
    prefix = re.match(
        r"throw\s+new\s+TimelineOperationException\s*\(\s*"
        r"TimelineOperationException\s*\.\s*Code\s*\.\s*"
        + re.escape(code) + r"\s*,",
        structural)
    if prefix is None:
        return False
    opening = structural.find("(")
    depth = 0
    for index in range(opening, len(structural)):
        if structural[index] == "(":
            depth += 1
        elif structural[index] == ")":
            depth -= 1
            if depth == 0:
                return structural[index + 1:].strip() == ";"
    return False


def has_exact_leading_digest_guard(body: str) -> bool:
    """Bind the digest mismatch throw to the first post-actor control."""
    structural = mask_literals(body)
    leading = re.match(
        r"\s*Objects\s*\.\s*requireNonNull\s*\(\s*actor\s*,[^;]*\)\s*;\s*"
        r"if\s*\(\s*!\s*prepared\s*\.\s*plan\s*\(\s*\)\s*\.\s*planDigest\s*"
        r"\(\s*\)\s*\.\s*equals\s*\(\s*expectedPlanDigest\s*\)\s*\)\s*"
        r"\{(?P<throw>[^{}]*)\}",
        structural, flags=re.DOTALL)
    if leading is None or not is_exact_plan_changed_throw(leading.group("throw")):
        return False
    if occurrences(r"TimelineOperationException\s*\.\s*Code\s*\.\s*PLAN_CHANGED\b",
                   structural) != 1:
        return False
    # A broad catch is never a permitted PLAN_CHANGED recovery mechanism.
    return not re.search(
        r"\bcatch\s*\(\s*(?:final\s+)?(?:java\s*\.\s*lang\s*\.\s*)?"
        r"(?:Throwable|Exception|RuntimeException|TimelineOperationException)\b",
        structural)


def authorization_helper_fails_closed(body: str) -> bool:
    """Require the exact identity-check -> decision -> denial-throw shape."""
    structural = mask_literals(body)
    if (not authorization_helper_is_narrow(body)
            or re.search(r"\b(?:try|catch|finally|return)\b", structural)):
        return False
    shape = re.fullmatch(
        r"\s*Objects\s*\.\s*requireNonNull\s*\(\s*actor\s*,[^;]*\)\s*;\s*"
        r"if\s*\(\s*!\s*Objects\s*\.\s*equals\s*\(\s*tenantId\s*,\s*"
        r"actor\s*\.\s*tenantId\s*\(\s*\)\s*\)\s*\)\s*"
        r"\{(?P<tenant>[^{}]*)\}\s*"
        r"var\s+decision\s*=\s*authorizationPort\s*\.\s*decide\s*\(.*?\)\s*;\s*"
        r"if\s*\(\s*!\s*decision\s*\.\s*allowed\s*\(\s*\)\s*\)\s*"
        r"\{(?P<denied>[^{}]*)\}\s*",
        structural, flags=re.DOTALL)
    return bool(
        shape
        and is_exact_timeline_throw(shape.group("tenant"), "TENANT_CONTEXT_MISMATCH")
        and is_exact_timeline_throw(shape.group("denied"), "AUTHORIZATION_DENIED"))


def raw_failure_inference_occurrences(source: str) -> int:
    """Count message/text-derived classification from every throwable catch type."""
    count = occurrences(
        r"(?:getMessage\s*\(\s*\)|\b(?:message|reason|detail)\b)\s*"
        r"\.\s*(?:contains|startsWith|endsWith|matches|equalsIgnoreCase)\s*\(|"
        r"switch\s*\([^)]*(?:getMessage\s*\(\s*\)|\bmessage\b)[^)]*\)|"
        r"OperationInvocationFailureCode\s*\.\s*valueOf\s*\(",
        source)
    caught: set[str] = set()
    catch_declaration = re.compile(
        r"\bcatch\s*\(\s*(?:final\s+)?(?P<types>"
        r"[A-Za-z_$][A-Za-z0-9_$.]*(?:\s*\|\s*"
        r"[A-Za-z_$][A-Za-z0-9_$.]*)*)\s+"
        r"(?P<name>[A-Za-z_$][A-Za-z0-9_$]*)\s*\)")
    for catch in catch_declaration.finditer(source):
        types = re.split(r"\s*\|\s*", catch.group("types"))
        if any(re.search(r"(?:Exception|Throwable|Error)$", item) for item in types):
            caught.add(catch.group("name"))

    assignments = tuple(re.finditer(
        r"\b(?:String|var)\s+(?P<name>[A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*"
        r"(?P<expression>[^;]+)\s*;", source, flags=re.DOTALL))
    for failure in caught:
        name = re.escape(failure)
        conversion = (
            rf"(?:{name}\s*\.\s*toString\s*\(\s*\)|"
            rf"String\s*\.\s*valueOf\s*\(\s*{name}\s*\)|"
            rf"(?:String|MessageFormat)\s*\.\s*format\s*\([^;]*\b{name}\b[^;]*\)|"
            rf"[^;]*\.\s*formatted\s*\([^;]*\b{name}\b[^;]*\)|"
            rf"(?:\"[^\"]*\"\s*\+\s*{name}|{name}\s*\+\s*\"[^\"]*\")|"
            rf"(?:STR\s*\.\s*)?\"[^\"]*(?:\\\{{|\$\{{)\s*{name}\b[^\"]*\")")
        count += occurrences(
            conversion
            + r"\s*\.\s*(?:contains|startsWith|endsWith|matches|equals|"
              r"equalsIgnoreCase)\s*\(",
            source)
        count += occurrences(
            r"(?:\"[^\"]*\"|[A-Za-z_$][A-Za-z0-9_$.]*)\s*\.\s*"
            r"(?:contains|startsWith|endsWith|matches|equals|equalsIgnoreCase)\s*"
            r"\([^;)]*" + conversion,
            source)
        count += occurrences(r"switch\s*\(\s*" + conversion, source)
        count += occurrences(
            r"\b[A-Za-z_$][A-Za-z0-9_$.]*(?:Code|Failure|Error|Enum)\s*\.\s*"
            r"valueOf\s*\([^;]*" + conversion,
            source)
        tainted: set[str] = set()
        changed = True
        while changed:
            changed = False
            for assignment in assignments:
                variable = assignment.group("name")
                expression = assignment.group("expression")
                carries_failure_text = bool(re.search(conversion, expression, flags=re.DOTALL))
                carries_existing_taint = any(re.search(
                    r"\b" + re.escape(value) + r"\b", expression)
                    for value in tainted)
                if (carries_failure_text or carries_existing_taint) and variable not in tainted:
                    tainted.add(variable)
                    changed = True
        for variable in tainted:
            value = re.escape(variable)
            count += occurrences(
                rf"\b{value}\s*\.\s*(?:contains|startsWith|endsWith|matches|equals|"
                rf"equalsIgnoreCase)\s*\(|switch\s*\(\s*{value}\s*\)|"
                rf"(?:[A-Za-z_$][A-Za-z0-9_$.]*(?:Code|Failure|Error)|Enum)\s*"
                rf"\.\s*valueOf\s*"
                rf"\([^;)]*\b{value}\b",
                source)
    return count


def occurrences(pattern: str, source: str) -> int:
    return len(re.findall(pattern, source, flags=re.MULTILINE | re.DOTALL))


def governed_runtime_hash_mismatches(
        sources: dict[str, str]) -> tuple[int, tuple[str, ...]]:
    """Attest the exact frozen runtime universe before semantic decoding."""
    mismatch_count = abs(
        len(GOVERNED_RUNTIME_SOURCE_SHA256)
        - REQUIRED_GOVERNED_RUNTIME_SOURCE_COUNT)
    details: list[str] = []
    if mismatch_count:
        details.append(
            "governed runtime hash census expected "
            f"{REQUIRED_GOVERNED_RUNTIME_SOURCE_COUNT}, found "
            f"{len(GOVERNED_RUNTIME_SOURCE_SHA256)}")
    for path, expected_hash in GOVERNED_RUNTIME_SOURCE_SHA256.items():
        if (Path(path).is_absolute() or Path(path).as_posix() != path
                or ".." in Path(path).parts
                or re.fullmatch(r"[0-9a-f]{64}", expected_hash) is None):
            mismatch_count += 1
            details.append(f"invalid governed runtime hash manifest entry: {path}")
            continue
        source = sources.get(path)
        if source is None:
            mismatch_count += 1
            details.append(f"governed runtime source missing: {path}")
            continue
        actual_hash = hashlib.sha256(source.encode("utf-8")).hexdigest()
        if actual_hash != expected_hash:
            mismatch_count += 1
            details.append(
                f"governed runtime source hash mismatch: {path}: {actual_hash}")
    return mismatch_count, tuple(details)


def historical_h8_changed_paths(
        root: Path,
        pre_canonical_base_sha: str = H8_PRE_CANONICAL_BASE_SHA,
        accepted_canonical_sha: str = H8_ACCEPTED_CANONICAL_SHA,
        current_head: str = "HEAD") -> tuple[set[str], list[str], bool]:
    """Attest the immutable accepted H8 delta and the current checkout lineage."""
    errors: list[str] = []
    changed: set[str] = set()
    commits_exist = True
    for label, commit in (
            ("pre-canonical base", pre_canonical_base_sha),
            ("accepted canonical", accepted_canonical_sha)):
        command = ("git", "cat-file", "-e", f"{commit}^{{commit}}")
        try:
            completed = subprocess.run(
                command, cwd=root, check=False, capture_output=True, timeout=30)
        except (OSError, subprocess.SubprocessError) as failure:
            errors.append(f"cannot verify H8 {label} commit {commit}: {failure}")
            commits_exist = False
            continue
        if completed.returncode != 0:
            errors.append(f"H8 {label} commit does not exist: {commit}")
            commits_exist = False
    if not commits_exist:
        return changed, errors, False

    ancestry_checks = (
        (pre_canonical_base_sha, accepted_canonical_sha,
         "H8 pre-canonical base is not an ancestor of accepted canonical checkpoint"),
        (accepted_canonical_sha, current_head,
         "current HEAD is not descended from accepted H8 canonical checkpoint"),
    )
    current_head_descendant = False
    for ancestor, descendant, not_ancestor_error in ancestry_checks:
        command = ("git", "merge-base", "--is-ancestor", ancestor, descendant)
        try:
            completed = subprocess.run(
                command, cwd=root, check=False, capture_output=True, timeout=30)
        except (OSError, subprocess.SubprocessError) as failure:
            errors.append(
                f"cannot verify H8 ancestry with {' '.join(command)}: {failure}")
            continue
        if completed.returncode == 0:
            if ancestor == accepted_canonical_sha and descendant == current_head:
                current_head_descendant = True
        elif completed.returncode == 1:
            errors.append(
                f"{not_ancestor_error}: {ancestor} !<= {descendant}")
        else:
            errors.append(
                f"cannot verify H8 ancestry with {' '.join(command)}: "
                f"exit {completed.returncode}")

    command = (
        "git", "diff", "--name-only", "--no-renames", "-z",
        pre_canonical_base_sha, accepted_canonical_sha, "--")
    try:
        completed = subprocess.run(
            command, cwd=root, check=False, capture_output=True, timeout=30)
    except (OSError, subprocess.SubprocessError) as failure:
        errors.append(
            f"cannot inspect historical H8 changes with {' '.join(command)}: {failure}")
        return changed, errors, current_head_descendant
    if completed.returncode != 0:
        errors.append(
            f"cannot inspect historical H8 changes with {' '.join(command)}: "
            f"exit {completed.returncode}")
        return changed, errors, current_head_descendant
    for encoded_path in completed.stdout.split(b"\0"):
        if not encoded_path:
            continue
        try:
            changed.add(encoded_path.decode("utf-8"))
        except UnicodeDecodeError as failure:
            errors.append(f"cannot decode historical H8 Git path as UTF-8: {failure}")
    return changed, errors, current_head_descendant


def sources_at(root: Path) -> tuple[dict[str, str], list[str], set[str], bool]:
    errors: list[str] = []
    if not root.is_dir():
        return {}, [f"repository root is missing: {root}"], set(), False
    sources: dict[str, str] = {}
    candidates: list[tuple[Path, str]] = []
    for path in candidate_files(root, "*.java"):
        relative = path.relative_to(root).as_posix()
        lowered = relative.lower()
        if "/src/main/java/" in f"/{relative}" or (
                "jooq" in lowered and "generated" in lowered):
            candidates.append((path, "java"))
    for path in candidate_files(root, "*.sql"):
        relative = path.relative_to(root).as_posix()
        lowered = relative.lower()
        if "migration" in lowered or "schema" in lowered:
            candidates.append((path, "sql"))
    for path, source_type in candidates:
        relative = path.relative_to(root).as_posix()
        try:
            # Decode explicit bytes without universal-newline translation so
            # SHA-256 attestation observes the exact repository file bytes.
            raw = path.read_bytes().decode("utf-8")
            # Java must remain raw until evaluate(), where Unicode translation
            # precedes comment/literal analysis for both repository and mutated
            # self-test sources.
            sources[relative] = raw if source_type == "java" else strip_sql_comments(raw)
        except (OSError, UnicodeError) as failure:
            errors.append(f"cannot read {relative}: {failure}")
    governed_roots = ("modules/editing/operation-module/", "modules/rendering/render-module/", "modules/execution/workflow-module/", "modules/editing/timeline-module/")
    for governed in governed_roots:
        if not any(path.startswith(governed) for path in sources):
            errors.append(f"empty governed production scope: {governed}")
    if not sources:
        errors.append("production Java census is empty")
    changed_paths, change_errors, current_head_descendant = (
        historical_h8_changed_paths(root))
    errors.extend(change_errors)
    return sources, errors, changed_paths, current_head_descendant


def source_ending(sources: dict[str, str], suffix: str, details: list[str]) -> str:
    matches = [(path, source) for path, source in sources.items() if path.endswith(suffix)]
    if len(matches) != 1:
        details.append(f"expected one {suffix}, found {len(matches)}")
        return ""
    return matches[0][1]


def declarations(
        sources: dict[str, str], pattern: str, hint: str, path_prefix: str = "") -> int:
    compiled = re.compile(pattern, flags=re.MULTILINE | re.DOTALL)
    return sum(len(compiled.findall(source)) for path, source in sources.items()
               if path.startswith(path_prefix) and hint in source)


@lru_cache(maxsize=None)
def source_metadata(source: str) -> tuple[str, tuple[str, ...], frozenset[str], frozenset[str]]:
    package_match = PACKAGE.search(source)
    package_name = package_match.group(1) if package_match else ""
    names = tuple(TYPE_DECLARATION.findall(source))
    imports = frozenset(
        item.removeprefix("static ").strip()
        for item in IMPORT.findall(source)
    )
    words = frozenset(JAVA_WORD.findall(source))
    return package_name, names, imports, words


@lru_cache(maxsize=None)
def qualified_names(source: str) -> tuple[str, ...]:
    return tuple(JAVA_QUALIFIED_NAME.findall(source))


def primary_type(source: str) -> str:
    names = source_metadata(source)[1]
    return names[0] if names else ""


def declared_data_identifiers(source: str) -> set[str]:
    """Collect record components, fields, parameters, and interface accessors."""
    structural = mask_literals(source)
    identifiers = set(re.findall(
        r"\b[A-Za-z_$][A-Za-z0-9_$.<>?\[\],]*\s+"
        r"([A-Za-z_$][A-Za-z0-9_$]*)\s*(?=[,;)=])",
        structural))
    identifiers.update(re.findall(
        r"\b[A-Za-z_$][A-Za-z0-9_$.<>?\[\],]*\s+"
        r"([A-Za-z_$][A-Za-z0-9_$]*)\s*\(\s*\)\s*;",
        structural))
    return {re.sub(r"[^a-z0-9]", "", item.lower()) for item in identifiers}


def duplicates_operation_request_semantics(path: str, source: str) -> bool:
    """Identify a structural invocation-request peer without banning other DTOs."""
    if path.endswith("operation/operation/OperationRequest.java"):
        return False
    names = source_metadata(source)[1]
    workflow_owned = path.startswith("modules/execution/workflow-module/src/main/java/")
    # Operation's own same-named peer is an explicit forbidden shadow. A
    # Workflow DTO called OperationRequest is not: Workflow ownership requires
    # either a known peer name or the complete semantic intent field set.
    if (path.startswith("modules/editing/operation-module/src/main/java/")
            and "OperationRequest" in names):
        return True
    if workflow_owned and any(name in {
            "WorkflowOperationRequest", "CanonicalOperationRequest",
            "OperationInvocationRequest",
    } for name in names):
        return True
    peer_named = any(re.search(
        r"(?i)(?:workflow|invocation|request|intent|carrier|envelope|command)",
        name) for name in names)
    if not names or not (workflow_owned or peer_named):
        return False
    identifiers = declared_data_identifiers(source)

    def has(pattern: str) -> bool:
        return any(re.fullmatch(pattern, identifier) for identifier in identifiers)

    return all((
        has(r".*definitionid"),
        has(r"(?:definition)?version|.*definitionversion"),
        has(r".*target(?:request|ref|id)?"),
        has(r".*(?:parameters|params)"),
        has(r"base.*revision(?:id|ref)?"),
        has(r"base.*(?:content)?hash"),
    ))


def declaration_data_identifiers(
        source: str, declaration: re.Match[str]) -> set[str]:
    """Collect one type's header and direct field/accessor surface only."""
    structural = mask_literals(source)
    opening = structural.find("{", declaration.end())
    if opening < 0:
        return set()
    try:
        closing = matching_delimiter(structural, opening, "{", "}")
    except ValueError:
        closing = len(structural)
    direct_body: list[str] = []
    depth = 0
    for index in range(opening + 1, closing):
        source_char = source[index]
        structural_char = structural[index]
        if structural_char == "{":
            depth += 1
            direct_body.append(" ")
        elif structural_char == "}":
            depth = max(0, depth - 1)
            direct_body.append(" ")
        else:
            direct_body.append(source_char if depth == 0 else " ")
    return declared_data_identifiers(
        source[declaration.start():opening] + "\n" + "".join(direct_body))


def request_controlled_actor_identifiers(source: str) -> int:
    """Detect normalized actor identity fields in request semantic intent only."""
    identifiers = declared_data_identifiers(source)
    return sum(
        identifier in {"actor", "principal", "useridentity", "subject"}
        or bool(re.fullmatch(
            r"(?:.*(?:actor|principal|user|subject).*(?:id|ref)|"
            r"(?:actor|principal|user|subject)(?:id|ref).*)",
            identifier))
        for identifier in identifiers)


@lru_cache(maxsize=None)
def invocation_semantic_authorities(
        path: str, source: str, workflow_owned: bool,
        called_runtime_helper: bool) -> tuple[set[str], set[str]]:
    """Detect named or structural peer result/failure contract authority."""
    package_name, names, _, _ = source_metadata(source)
    owner = names[0] if names else ""
    owner_fq = f"{package_name}.{owner}" if package_name and owner else ""
    result_authorities: set[str] = set()
    failure_authorities: set[str] = set()
    if (owner_fq == CANONICAL_INVOCATION_RESULT_OWNER
            or owner_fq in CANONICAL_INVOCATION_FAILURE_OWNERS):
        return result_authorities, failure_authorities
    structural = mask_literals(source)
    for declaration in TYPE_DECLARATION_WITH_MODIFIERS.finditer(structural):
        name = declaration.group("name")
        modifiers = set(declaration.group("modifiers").split())
        nesting_depth = (
            structural.count("{", 0, declaration.start())
            - structural.count("}", 0, declaration.start()))
        package_visible = not modifiers.intersection({"private", "protected"})
        workflow_contract = workflow_owned and package_visible
        runtime_authority = called_runtime_helper and (
            "public" in modifiers or nesting_depth > 0)
        allowed_internal_outcome = (
            owner_fq in {
                "com.example.platform.operation.application.TimelineMediaClipOperationService",
                "com.example.platform.operation.application.TextOperationService",
                "com.example.platform.operation.application.AlignmentOperationService",
            }
            and name == "InvocationOutcome"
            and nesting_depth > 0
            and not modifiers.intersection({"public", "protected", "private"}))
        if not (workflow_contract or runtime_authority) or allowed_internal_outcome:
            continue
        identifiers = declaration_data_identifiers(source, declaration)

        def has(pattern: str) -> bool:
            return any(re.fullmatch(pattern, identifier) for identifier in identifiers)

        definition_identity = (
            has(r"(?:operation)?definitionid|.*operationdefinitionid")
            and has(r"(?:operation)?definitionversion|definitionversion|version"))
        invocation_identity = has(
            r"(?:operation)?invocationid|workflowcallid|callid|invocationidentity")
        structural_result = all((
            definition_identity,
            has(r"(?:operation)?plandigest|plandigest"),
            has(r"(?:base|new)?revision(?:id)?|(?:new)?contenthash|status|success|successful"),
        ))
        structural_failure = all((
            definition_identity or invocation_identity,
            has(r"failurecode|errorcode|denialcode|code"),
            has(r"reason|message|explanation"),
            has(r"retry(?:able|after|delay|millis|seconds)?|backoff(?:millis|seconds)?"),
        ))
        authority = f"{path}:{name}"
        if name.startswith("Invocation"):
            # Invocation-prefixed peers remain conservatively bound to both
            # polarities even if they invent new result/failure vocabulary.
            result_authorities.add(authority)
            failure_authorities.add(authority)
        else:
            if structural_result:
                result_authorities.add(authority)
            if structural_failure:
                failure_authorities.add(authority)
    return result_authorities, failure_authorities


def sources_declaring_type(
        sources: dict[str, str], type_name: str) -> list[tuple[str, str]]:
    declaration = re.compile(
        r"\b(?:public\s+)?(?:final\s+|sealed\s+|non-sealed\s+|abstract\s+)*"
        r"(?:class|interface|record|enum)\s+" + re.escape(type_name) + r"\b")
    return [(path, source) for path, source in sources.items()
            if path.endswith(".java") and declaration.search(source)]


def sources_declaring_fq_type(
        sources: dict[str, str], fq_type_name: str) -> list[tuple[str, str]]:
    package_name, type_name = fq_type_name.rsplit(".", 1)
    return [
        (path, source) for path, source in sources_declaring_type(sources, type_name)
        if (match := PACKAGE.search(source)) and match.group(1) == package_name
    ]


def one_source_declaring_type(
        sources: dict[str, str], type_name: str, details: list[str]) -> tuple[str, str]:
    matches = sources_declaring_type(sources, type_name)
    if len(matches) != 1:
        details.append(f"expected one production type {type_name}, found {len(matches)}")
        return "", ""
    return matches[0]


def production_type_graph(
        java_sources: dict[str, str], start_paths: set[str]
        ) -> tuple[dict[str, str], dict[str, set[str]], dict[str, set[str]]]:
    """Resolve exact, wildcard, same-package, and fully-qualified type references."""
    fq_type_paths: dict[str, str] = {}
    metadata: dict[str, tuple[str, set[str], set[str]]] = {}
    for path, source in java_sources.items():
        package_name, names, imports, words = source_metadata(source)
        declared = names[0] if names else ""
        if not package_name or not declared:
            continue
        fq_type_paths[f"{package_name}.{declared}"] = path
        metadata[path] = (package_name, set(imports), set(words))

    def resolve_qualified_name(name: str) -> str | None:
        candidate = name
        while "." in candidate:
            dependency = fq_type_paths.get(candidate)
            if dependency:
                return dependency
            candidate = candidate.rsplit(".", 1)[0]
        return None

    explicit_fq_references: dict[str, set[str]] = {
        path: {
            dependency
            for name in qualified_names(source)
            if (dependency := resolve_qualified_name(name)) is not None
        }
        for path, source in java_sources.items()
    }

    @lru_cache(maxsize=None)
    def resolve_references(path: str) -> frozenset[str]:
        if path not in metadata:
            return frozenset()
        package_name, imports, words = metadata[path]
        resolved: set[str] = set()
        for imported in imports:
            dependency = fq_type_paths.get(imported)
            if dependency:
                resolved.add(dependency)
            if imported.endswith(".*"):
                imported_package = imported[:-2]
                for word in words:
                    dependency = fq_type_paths.get(f"{imported_package}.{word}")
                    if dependency:
                        resolved.add(dependency)
            imported_dependency = resolve_qualified_name(imported)
            if imported_dependency:
                resolved.add(imported_dependency)
        for word in words:
            dependency = fq_type_paths.get(f"{package_name}.{word}")
            if dependency:
                resolved.add(dependency)
        resolved.update(explicit_fq_references.get(path, set()))
        return frozenset(resolved)

    dependencies: dict[str, set[str]] = {}
    pending = list(start_paths)
    visited: set[str] = set()
    while pending:
        path = pending.pop()
        if path in visited:
            continue
        visited.add(path)
        resolved = set(resolve_references(path))
        dependencies[path] = resolved
        pending.extend(resolved - visited)

    cross_package_references: dict[str, set[str]] = {}
    reference_paths = visited | {
        path for path in java_sources
        if path.startswith("modules/execution/workflow-module/src/main/java/")
    }
    for path in reference_paths:
        source = java_sources.get(path, "")
        package_name = source_metadata(source)[0]
        cross_package_references[path] = {
            dependency_path
            for dependency_path in resolve_references(path)
            if not source_metadata(java_sources[dependency_path])[0] == package_name
        }
    return fq_type_paths, dependencies, cross_package_references


def reachable_paths(start_paths: set[str], dependencies: dict[str, set[str]]) -> set[str]:
    reached = set(start_paths)
    pending = list(start_paths)
    while pending:
        current = pending.pop()
        for dependency in dependencies.get(current, set()):
            if dependency not in reached:
                reached.add(dependency)
                pending.append(dependency)
    return reached


def evaluate(
        sources: dict[str, str], input_errors: list[str] | None = None,
        changed_paths: set[str] | None = None) -> Evaluation:
    details = list(input_errors or [])
    changed_paths = set(changed_paths or ())
    changed_path_scope_violations = len(
        changed_paths.symmetric_difference(H8_AUTHORIZED_CHANGED_PATHS))
    governed_hash_mismatches, governed_hash_details = (
        governed_runtime_hash_mismatches(sources))
    details.extend(governed_hash_details)
    normalized_sources: dict[str, str] = {}
    for path, source in sources.items():
        if not path.endswith(".java"):
            normalized_sources[path] = source
            continue
        normalized_sources[path], unicode_errors = normalized_java_source(source)
        details.extend(f"{path}: {error}" for error in unicode_errors)
    sources = normalized_sources
    java_sources = {
        path: source for path, source in sources.items() if path.endswith(".java")
    }
    declared_type_sources: dict[str, list[tuple[str, str]]] = {}
    declared_fq_type_sources: dict[str, list[tuple[str, str]]] = {}
    for path, source in java_sources.items():
        package_name, type_names, _, _ = source_metadata(source)
        for type_name in type_names:
            declared_type_sources.setdefault(type_name, []).append((path, source))
            if package_name:
                declared_fq_type_sources.setdefault(
                    f"{package_name}.{type_name}", []).append((path, source))

    def typed(type_name: str) -> list[tuple[str, str]]:
        return declared_type_sources.get(type_name, [])

    def fq_typed(fq_type_name: str) -> list[tuple[str, str]]:
        return declared_fq_type_sources.get(fq_type_name, [])

    def required_type(type_name: str) -> tuple[str, str]:
        matches = typed(type_name)
        if len(matches) != 1:
            details.append(f"expected one production type {type_name}, found {len(matches)}")
            return "", ""
        return matches[0]

    operation_request = source_ending(
        sources, "operation/operation/OperationRequest.java", details)
    source_ending(
        sources, "operation/invocation/OperationInvocationPort.java", details)
    invocation_context = source_ending(
        sources, "operation/invocation/OperationInvocationContext.java", details)
    generic_path, generic_service = required_type("CanonicalOperationInvocationService")
    h7_path, h7_service = required_type("TimelineMediaClipOperationService")
    apply_path, apply_service = required_type("OperationPlanApplyService")
    writer_path, timeline_writer = required_type("TimelineRevisionSaveService")
    internal_failure_path, internal_failure_source = required_type("TimelineOperationException")
    workflow_package = source_ending(
        sources, "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/package-info.java", details)

    workflow_sources = {
        path: source for path, source in sources.items()
        if path.startswith("modules/execution/workflow-module/src/main/java/")
    }
    classified_paths: dict[str, str] = {}
    for fq_type_name, role in CLASSIFIED_RUNTIME_FQ_TYPES.items():
        matches = fq_typed(fq_type_name)
        if len(matches) != 1:
            details.append(
                f"runtime role {role} expected one {fq_type_name}, found {len(matches)}")
            continue
        classified_paths[matches[0][0]] = role

    classified_mechanics_paths = {
        matches[0][0]
        for fq_type_name in CLASSIFIED_OPERATION_MECHANICS_FQ_TYPES
        if len(matches := fq_typed(fq_type_name)) == 1
    }
    allowed_reachable_dangerous_paths = (
        set(classified_paths) | classified_mechanics_paths)

    coordination_paths = {path for path in (generic_path, h7_path) if path}
    lower_boundary_paths = {path for path in (apply_path, writer_path) if path}
    _, dependencies, cross_package_references = production_type_graph(
        java_sources, coordination_paths | lower_boundary_paths)
    traversed_paths = reachable_paths(coordination_paths | lower_boundary_paths, dependencies)

    legitimate_direct_dependency_paths: set[str] = set()
    for root_path in coordination_paths | ({apply_path} if apply_path else set()):
        root_source = java_sources.get(root_path, "")
        root_package, _, root_imports, root_words = source_metadata(root_source)
        for dependency_path in dependencies.get(root_path, set()):
            dependency_source = java_sources.get(dependency_path, "")
            dependency_package, dependency_names, _, _ = source_metadata(dependency_source)
            dependency_type = dependency_names[0] if dependency_names else ""
            dependency_fq_type = (
                f"{dependency_package}.{dependency_type}"
                if dependency_package and dependency_type else "")
            imported = any(
                item == dependency_fq_type
                or item.startswith(dependency_fq_type + ".")
                or (item.endswith(".*") and item[:-2] == dependency_package)
                for item in root_imports)
            same_package_reference = (
                dependency_package == root_package and dependency_type in root_words)
            if (dependency_fq_type in KNOWN_RUNTIME_DIRECT_DEPENDENCY_FQ_TYPES
                    and (imported or same_package_reference
                         or dependency_path not in changed_paths)):
                legitimate_direct_dependency_paths.add(dependency_path)

    unclassified_paths: set[str] = set()
    dangerous_runtime_pattern = re.compile(
        r"\b(?:OperationInvocation(?:Port|Context|Result|FailureCode|Exception)|"
        r"CanonicalOperationInvocationService|TimelineMediaClipOperationService|"
        r"TimelineRevisionSaveService|TimelineRevisionCommands|TimelineRevisionRefMutation|"
        r"TimelineRevisionRefHeadUpdateAdapter|HeadUpdatePort|"
        r"OperationRequestResolver|OperationInstance|OperationPlanApplyService|"
        r"OperationPlanner|TextOperationPlanner|OperationPlan|ApplyResult|"
        r"saveRevision(?:ForCommand)?|insertRevision|advanceHead|updateHead|"
        r"moveRef|writeRef|setHead|findLatest|loadLatest|resolveLatest|"
        r"findCurrent|loadCurrent|currentHead|readRef)\b|"
        r"(?:getMessage\s*\(\s*\)|\b(?:message|reason|detail)\b)\s*"
        r"\.\s*(?:contains|startsWith|endsWith|matches|equalsIgnoreCase)\s*\(")

    # A direct new helper is unclassified even before it acquires a forbidden
    # mechanic. This is the fail-closed call-boundary census.
    for root_path in coordination_paths | ({apply_path} if apply_path else set()):
        for dependency_path in dependencies.get(root_path, set()):
            dependency_type = primary_type(java_sources.get(dependency_path, ""))
            if (dependency_type
                    and dependency_path not in legitimate_direct_dependency_paths
                    and dependency_path not in classified_paths
                    and dependency_path not in classified_mechanics_paths):
                unclassified_paths.add(dependency_path)

    for path in traversed_paths:
        source = java_sources.get(path, "")
        if (dangerous_runtime_pattern.search(source)
                and path not in allowed_reachable_dangerous_paths):
            unclassified_paths.add(path)

    invocation_reference = re.compile(
        r"\b(?:OperationInvocation[A-Za-z0-9_$]*|[A-Za-z0-9_$]*OperationInvocation[A-Za-z0-9_$]*|"
        r"CanonicalOperationInvocationService|TimelineMediaClipOperationService)\b")
    h8_runtime_ownership = re.compile(
        r"(?i)(?:\bh8[A-Za-z0-9_$]*\b.{0,80}\b(?:operation|invocation|runtime)\b|"
        r"\b(?:operation|invocation|runtime)[A-Za-z0-9_$]*\b.{0,80}\bh8\b)")
    for path, source in java_sources.items():
        if path in classified_paths:
            continue
        package_match = PACKAGE.search(source)
        invocation_package_owner = bool(
            package_match and package_match.group(1).endswith(".operation.invocation"))
        if (invocation_reference.search(source) or invocation_package_owner
                or h8_runtime_ownership.search(
                    path + "\n" + source)):
            unclassified_paths.add(path)

    # The H7 transport projection is classified semantically below; it binds the
    # delegated service for preview and is not an OperationInvocation route. Its
    # apply half was migrated onto the published port, so preview alone identifies it.
    legacy_h7_http_paths = {
        path for path, source in java_sources.items()
        if re.search(r"@(?:[\w.]+\.)?RestController\b", source)
        and "TimelineMediaClipOperationService" in source
        and re.search(r"\.\s*preview\s*\(", source)
    }
    unclassified_paths -= legacy_h7_http_paths

    fully_qualified_escape_edges: set[tuple[str, str]] = set()
    public_workflow_roles = {
        "public-contract", "public-result-authority", "public-failure-authority",
    }
    for source_path, target_paths in cross_package_references.items():
        for target_path in target_paths:
            target_source = java_sources.get(target_path, "")
            target_package, _, _, _ = source_metadata(target_source)
            target_role = classified_paths.get(target_path)
            if source_path in workflow_sources and (
                    (target_package.startswith("com.example.platform.operation")
                     and target_role not in public_workflow_roles)
                    or target_role in {
                        "canonical-timeline-writer", "canonical-head-port",
                        "canonical-head-authority", "canonical-head-adapter",
                        "canonical-adapter", "delegated-coordinator", "lower-apply-boundary",
                    }):
                fully_qualified_escape_edges.add((source_path, target_path))
            if source_path in traversed_paths and target_path in unclassified_paths:
                fully_qualified_escape_edges.add((source_path, target_path))

    for path in sorted(unclassified_paths):
        details.append(f"unclassified H8 invocation runtime source: {path}")

    runtime_extension_sources = {
        path: java_sources[path] for path in unclassified_paths if path in java_sources
    }
    extension_text = "\n".join(runtime_extension_sources.values())
    adapter_and_extensions = generic_service + "\n" + extension_text
    delegated_and_extensions = h7_service + "\n" + extension_text
    invocation_runtime = (
        generic_service + "\n" + h7_service + "\n" + internal_failure_source
        + "\n" + extension_text)
    workflow = "\n".join(workflow_sources.values())
    workflow_imports = [item.strip() for source in workflow_sources.values()
                        for item in IMPORT.findall(source)]

    request_authorities = 0
    request_peers = 0
    for path, source in sources.items():
        if path.endswith("operation/operation/OperationRequest.java"):
            request_authorities += occurrences(
                r"\brecord\s+OperationRequest\b", source)
        elif duplicates_operation_request_semantics(path, source):
            request_peers += 1

    port_authorities = declarations(
        sources, r"\binterface\s+(?:[A-Za-z_$][A-Za-z0-9_$]*)?OperationInvocationPort\b",
        "OperationInvocationPort")
    implementations = declarations(
        sources, r"\b(?:class|record)\s+[A-Za-z_$][A-Za-z0-9_$]*[^\{]*"
                 r"\bimplements\s+[^\{;]*\bOperationInvocationPort\b",
        "OperationInvocationPort")

    workflow_names = [name for source in workflow_sources.values()
                      for name in TYPE_DECLARATION.findall(source)]
    peer_port_names = {
        "CanonicalOperationInvocationPort", "OperationInvocationPort",
        "WorkflowOperationInvocation", "WorkflowOperationNodeExecutor",
    }
    workflow_peer_ports = sum(
        name in peer_port_names
        or bool(re.fullmatch(r"(?i)(?=.*operation)(?=.*invocation).*(port|gateway|authority|executor)", name))
        for name in workflow_names)
    result_names = {
        "CanonicalOperationResult", "CanonicalOperationException", "OperationInvocationResult",
        "OperationInvocationException", "OperationInvocationFailureCode",
    }
    workflow_peer_results = sum(
        name in result_names
        or bool(re.fullmatch(r"(?i)(?=.*operation).*(result|exception|failure|failurecode|error)", name))
        for name in workflow_names)

    workflow_plan_usage = occurrences(r"\bOperationPlan\b", workflow)
    workflow_planner_usage = occurrences(
        r"\b(?:OperationRequestResolver|OperationInstance|OperationPlanner|"
        r"TextOperationPlanner)\b", workflow)
    workflow_writer_usage = occurrences(
        r"\b(?:TimelineRevisionSaveService|TimelineRevisionCommands|TimelineRevisionRefMutation|"
        r"TimelineRevisionRepository|TimelineRevisionPersistencePort|"
        r"TimelineRevisionRefHeadUpdateAdapter|HeadUpdatePort|Timeline[A-Za-z0-9_$]*Writer|"
        r"Timeline[A-Za-z0-9_$]*(?:Repository|Persistence))\b", workflow)
    generic_patch = r"\b(?:TimelinePatchApplicationService|TimelinePatchEngine|TimelinePatch)\b"
    workflow_jooq_usage = occurrences(
        r"\borg\.jooq(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*\b|\bDSLContext\b|"
        r"\b(?:Tables|Keys|Indexes|Sequences)\s*\.|"
        r"\bcom\.example\.platform\.[A-Za-z0-9_$.]*jooq[A-Za-z0-9_$.]*\b",
        workflow)
    canonical_writer = (
        r"\b(?:saveRevision|advanceHead|advanceTimelineHead|updateHead|OperationPlanApplyService|"
        r"TimelineRevisionSaveService|TimelineRevisionCommands|TimelineRevisionRefMutation|TimelineRevisionRefHeadUpdateAdapter|"
        r"TimelinePatchApplicationService|TimelinePatchEngine|TimelinePatch)\b")

    unexposed_imports = sum(
        imported.startswith("com.example.platform.operation.")
        and imported != "com.example.platform.operation.invocation.*"
        and imported not in WORKFLOW_ALLOWED_OPERATION_IMPORTS
        for imported in workflow_imports)
    invocation_dependency = occurrences(r'"operation\s*::\s*invocation"', workflow_package)
    broad_dependency = occurrences(r'"operation"', workflow_package)

    broad_exposure = 0
    for path, source in sources.items():
        if path.endswith((
                "operation/operation/package-info.java",
                "operation/plan/package-info.java",
                "operation/invocation/package-info.java")):
            broad_exposure += occurrences(
                r"@(?:org\.springframework\.modulith\.)?NamedInterface\(\s*\"invocation\"\s*\)",
                source)

    contract_sources: list[str] = []
    contract_paths: set[str] = set()
    annotation_graph_errors = 0
    for suffix in CONTRACT_SUFFIXES:
        type_name = Path(suffix).stem
        matches = fq_typed(CONTRACT_FQ_TYPES[type_name])
        if len(matches) != 1:
            details.append(
                f"invocation contract role {type_name} expected one source, found {len(matches)}")
            annotation_graph_errors += 1
            continue
        path, source = matches[0]
        contract_paths.add(path)
        contract_sources.append(source)
        public_names = PUBLIC_TYPE_DECLARATION.findall(source)
        annotated_names = ANNOTATED_PUBLIC_TYPE.findall(source)
        if public_names != annotated_names:
            annotation_graph_errors += max(1, len(set(public_names) ^ set(annotated_names)))
            details.append(f"invocation annotation graph mismatch: {path}")
    contract_text = "\n".join(contract_sources)
    forbidden_signatures = sum(
        occurrences(r"\b" + re.escape(name) + r"\b", contract_text)
        for name in FORBIDDEN_SIGNATURE_TYPES)
    for path, source in sources.items():
        if path in contract_paths:
            continue
        for match in ANNOTATED_PUBLIC_TYPE.finditer(source):
            forbidden_signatures += 1

    request_header = operation_request[:operation_request.find("{")] if "{" in operation_request else operation_request
    context_header_end = invocation_context.find("{")
    context_header = invocation_context[:context_header_end] if context_header_end >= 0 else invocation_context
    authority_headers = request_header + "\n" + context_header
    request_actor = request_controlled_actor_identifiers(request_header)
    request_actor += sum(
        request_controlled_actor_identifiers(source)
        for path, source in java_sources.items()
        if duplicates_operation_request_semantics(path, source))
    request_admin = occurrences(
        r"\b(?:admin|isAdmin|administrator|roles?|permissions?)\b", authority_headers)
    duplicate_tenant = occurrences(r"\b(?:String|TenantId)\s+tenantId\b", authority_headers)

    workflow_provenance = occurrences(
        r"\bOperationInvocationContext\s*\.\s*Provenance\b|"
        r"\bProvenance\s+[A-Za-z_$][A-Za-z0-9_$]*", workflow)
    h8_surface = contract_text + "\n" + generic_service
    provider_fields = occurrences(
        r"(?i)\b[A-Za-z_$][\w.$<>]*[ \t]+provider[A-Za-z0-9_$]*[ \t]*[;,)]",
        h8_surface)
    worker_fields = occurrences(
        r"(?i)\b[A-Za-z_$][\w.$<>]*[ \t]+worker[A-Za-z0-9_$]*[ \t]*[;,)]",
        h8_surface)
    device_fields = occurrences(
        r"(?i)\b[A-Za-z_$][\w.$<>]*[ \t]+device[A-Za-z0-9_$]*[ \t]*[;,)]",
        h8_surface)
    storage_imports = sum(
        imported.startswith(("com.example.platform.storage.", "org.apache.opendal."))
        for imported in IMPORT.findall(generic_service))

    mutable_latest = occurrences(
        r"(?i)\b(?:find|load|get|read|resolve|select)[A-Za-z0-9_$]*"
        r"(?:latest|newest|current|head|recent|last)(?![A-Za-z0-9_$]*Actor)"
        r"[A-Za-z0-9_$]*\s*\(|"
        r"\b(?:latestRevision|currentRevision|currentHead|readRef)\s*\(",
        invocation_runtime)
    mutable_latest += occurrences(
        r"(?i)\b(?:max|maximum|highest|greatest)[A-Za-z0-9_$]*"
        r"(?:revision|ref)[A-Za-z0-9_$]*\s*\(|"
        r"\b(?:revision|ref)[A-Za-z0-9_$]*\s*\.\s*"
        r"(?:stream\s*\(\s*\)\s*\.\s*)?max\s*\(|"
        r"\b(?:revision|ref)[A-Za-z0-9_$]*.{0,160}\.\s*desc\s*\(\s*\)"
        r".{0,160}(?:findFirst|limit\s*\(\s*1\s*\)|fetchOne)\s*\(",
        invocation_runtime)
    mutable_latest += occurrences(
        r"(?i)\b(?:revision|ref)[A-Za-z0-9_$]*.{0,160}\.\s*max\s*\(|"
        r"\b(?:Collections|Stream)\s*\.\s*max\s*\([^;)]*"
        r"(?:revision|ref)[A-Za-z0-9_$]*",
        invocation_runtime)
    # Endpoint selection after revision ordering is mutable-head inference even
    # when it is spelled without latest/head vocabulary.
    mutable_latest += occurrences(
        r"(?i)\.\s*sorted\s*\([^;]{0,900}(?:revision|revisionid|revisionnumber|ref)"
        r"[^;]{0,900}\)\s*(?:\.\s*(?:toList|collect)\s*\([^;]*\)\s*)?\.\s*"
        r"(?:(?:findFirst|findLast|first|last)\s*\(\s*\)|get\s*\(\s*0\s*\))",
        invocation_runtime)
    mutable_latest += occurrences(
        r"(?i)\b([A-Za-z_$][A-Za-z0-9_$]*)\s*\.\s*sort\s*\("
        r"[^;]{0,700}(?:revision|revisionid|revisionnumber|ref)[^;]*;"
        r".{0,500}\b\1\s*\.\s*(?:get\s*\(\s*0\s*\)|first\s*\(\s*\)|"
        r"last\s*\(\s*\)|getFirst\s*\(\s*\)|getLast\s*\(\s*\))",
        invocation_runtime)
    mutable_latest += occurrences(
        r"(?i)\b(?:Comparator(?:\s*<[^;=]+>)?|var)\s+"
        r"([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*"
        r"[^;]{0,700}(?:revision|revisionid|revisionnumber|ref)[^;]{0,700}"
        r"(?:reversed|reverseOrder|desc)\s*\([^;]*;.{0,500}"
        r"\b([A-Za-z_$][A-Za-z0-9_$]*)\s*\.\s*sort\s*\(\s*\1\s*\)\s*;"
        r".{0,500}\b\2\s*\.\s*(?:get\s*\(\s*0\s*\)|getFirst\s*\(\s*\))",
        invocation_runtime)
    mutable_latest += occurrences(
        r"(?i)\.\s*(?:max|min)\s*\([^;]{0,700}"
        r"(?:revision|revisionid|revisionnumber|ref)[^;]{0,700}\)",
        invocation_runtime)
    reflection = occurrences(
        r"\b(?:Class\s*\.\s*forName|java\.lang\.reflect|MethodHandles|"
        r"getDeclaredMethod|getMethod\s*\()", invocation_runtime)
    generic_planner = occurrences(
        r"\b(?:OperationPlanner|OperationRequestResolver|OperationRegistry|"
        r"OperationDefinitions|TextOperationPlanner)\b", adapter_and_extensions)

    # OPERATION-OBSERVABILITY-BASELINE (434c2df2) wrapped the port method with an
    # MDC boundary and moved the dispatch pipeline into invokeInternal.
    generic_invoke = method_body(generic_service, "invokeInternal")
    exact_definition_id_check = re.compile(
        r"OperationDefinition\s*\.\s*V1\s*\.\s*ADD_MEDIA_CLIP\s*\.\s*"
        r"definitionId\s*\(\s*\)\s*\.\s*equals\s*\(\s*request\s*\.\s*"
        r"definitionId\s*\(\s*\)\s*\)")
    exact_definition_version_check = re.compile(
        r"OperationDefinition\s*\.\s*V1\s*\.\s*ADD_MEDIA_CLIP\s*\.\s*"
        r"version\s*\(\s*\)\s*\.\s*equals\s*\(\s*request\s*\.\s*"
        r"version\s*\(\s*\)\s*\)")
    exact_definition_checks = (
        len(exact_definition_id_check.findall(generic_invoke)) == 1
        and len(exact_definition_version_check.findall(generic_invoke)) == 1)
    definition_dispatch_surface = generic_invoke + "\n" + extension_text
    definition_remainder = exact_definition_id_check.sub("", definition_dispatch_surface)
    definition_remainder = exact_definition_version_check.sub("", definition_remainder)
    alternate_definition_reference = bool(re.search(
        r"\bOperationDefinitions\b|\b[A-Za-z_$][A-Za-z0-9_$]*Definition\s*\.\s*"
        r"(?:ALL|VALUES|entries|registry)\b",
        definition_remainder))
    executable_identities = set(re.findall(
        r"OperationDefinition\s*\.\s*V1\s*\.\s*([A-Z][A-Z0-9_]*)\s*"
        r"\.\s*definitionId\s*\(\s*\)", generic_invoke))
    executable_versions = set(re.findall(
        r"OperationDefinition\s*\.\s*V1\s*\.\s*([A-Z][A-Z0-9_]*)\s*"
        r"\.\s*version\s*\(\s*\)", generic_invoke))
    executable_definitions = executable_identities & executable_versions
    unbounded_dispatch = occurrences(
        r"(?i)\b(?:operation|definition|capability)[A-Za-z0-9_$]*"
        r"(?:registry|list|all|stream|finder|resolver|handlers?|dispatch|capabilities)\b|"
        r"\b(?:registry|list|all|stream|find|resolve|select|lookup|capability)"
        r"[A-Za-z0-9_$]*(?:operation|definition|handler|executor)[A-Za-z0-9_$]*\b|"
        r"\b(?:registeredDefinitions?|definitionHandlers?|dispatchTable|capabilities)\b|"
        r"\.\s*(?:stream|findFirst|findAny|resolve|select|lookup)\s*\(|"
        r"\b(?:switch)\s*\([^)]*request\s*\.\s*(?:definitionId|version)\s*\(|"
        r"\.\s*(?:get|compute|computeIfAbsent|computeIfPresent|lookup)\s*\(\s*"
        r"request\s*\.\s*(?:definitionId|version)\s*\(\s*\)",
        definition_dispatch_surface)
    unbounded_dispatch += occurrences(
        r"\b(?:Map(?:\s*<[^;=]+>)?|var)\s+"
        r"([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*(?:Map\s*\.\s*of|new\s+"
        r"[A-Za-z_$][A-Za-z0-9_$.]*Map)\b[^;]*;.{0,700}"
        r"\b\1\s*\.\s*(?:get|compute|computeIfAbsent|computeIfPresent)\s*\(",
        definition_dispatch_surface)
    if (reflection or generic_planner or unbounded_dispatch
            or alternate_definition_reference or not exact_definition_checks):
        executable_definition_count = 0
    elif executable_definitions == set(FROZEN_EXECUTABLE_DEFINITIONS):
        # OperationDefinition.V1.ADD_MEDIA_CLIP is the frozen
        # timeline.media-clip.add@1.0 definition. Both identity and version
        # accessors must participate in the bounded dispatch check above.
        executable_definition_count = 1
    elif set(FROZEN_EXECUTABLE_DEFINITIONS).issubset(executable_definitions):
        executable_definition_count = len(executable_definitions)
    else:
        executable_definition_count = 0

    result_definition_count = declarations(
        java_sources,
        r"\b(?:class|interface|record|enum)\s+OperationInvocationResult\b",
        "OperationInvocationResult")
    duplicate_result_authorities = max(0, result_definition_count - 1)

    duplicate_failure_authorities = 0
    runtime_authority_sources = {
        path: source for path, source in java_sources.items()
        if path in contract_paths
        or path in {generic_path, h7_path, internal_failure_path}
        or path in runtime_extension_sources
    }
    for path, source in runtime_authority_sources.items():
        package_name, owner_names, _, _ = source_metadata(source)
        owner = owner_names[0] if owner_names else ""
        owner_fq = f"{package_name}.{owner}" if package_name and owner else ""
        allowed_results = INTERNAL_RESULT_PROJECTIONS.get(owner_fq, set())
        allowed_failures = INTERNAL_FAILURE_PROJECTIONS.get(owner_fq, set())
        for name in TYPE_DECLARATION.findall(source):
            if re.search(r"(?:Result|Outcome)$", name):
                if name != "OperationInvocationResult" and name not in allowed_results:
                    duplicate_result_authorities += 1
            if re.search(r"(?:Exception|Failure|FailureCode|Error|Fault|Code)$", name):
                if name not in {
                        "OperationInvocationFailureCode", "OperationInvocationException"
                } and name not in allowed_failures:
                    duplicate_failure_authorities += 1

    alternate_result_authorities: set[str] = set()
    alternate_failure_authorities: set[str] = set()
    invocation_authority_context_paths = set(workflow_sources) | traversed_paths
    for path in invocation_authority_context_paths:
        source = java_sources.get(path, "")
        results, failures = invocation_semantic_authorities(
            path, source,
            workflow_owned=path in workflow_sources,
            called_runtime_helper=path in traversed_paths)
        alternate_result_authorities.update(results)
        alternate_failure_authorities.update(failures)
    alternate_result_authority_escapes = len(alternate_result_authorities)
    alternate_failure_authority_escapes = len(alternate_failure_authorities)

    for canonical_name in (
            "OperationInvocationFailureCode", "OperationInvocationException"):
        duplicate_failure_authorities += max(
            0, len(typed(canonical_name)) - 1)

    raw_string_failure_inference = raw_failure_inference_occurrences(invocation_runtime)

    base_hash_fallback = occurrences(
        r"baseContentHash\s*(?:\(\s*\))?\s*"
        r"(?:==\s*null|\.\s*isBlank\s*\(\s*\))"
        r".{0,240}\b(?:findLatest|loadLatest|resolveLatest|findCurrent|loadCurrent|"
        r"currentHead|latestRevision|readRef)\s*\(",
        invocation_runtime)
    missing_exact_base_hash_fail_closed = (
        int(not exact_base_hash_fail_closed(operation_request))
        + base_hash_fallback)

    public_route_sources = {
        path: source for path, source in java_sources.items()
        if ("/web/" in f"/{path}"
             or any(name.endswith("Controller") for name in TYPE_DECLARATION.findall(source))
             or re.search(
                 r"@(?:[\w.]+\.)?(?:RestController|Controller|RequestMapping|GetMapping|"
                 r"PostMapping|PutMapping|PatchMapping|DeleteMapping)\b", source))
    }
    # A public HTTP route is an H8 invocation authority when it reaches a service directly
    # instead of the published OperationInvocationPort, or when it is a NEW port consumer
    # that has not been sanctioned here. The allowlist is the deliberate decision point.
    authorized_port_consumer_http = {
        "applications/platform-app/src/main/java/com/example/platform/web/media/McpMediaToolsController.java",
        "applications/platform-app/src/main/java/com/example/platform/web/render/TimelineClipEditOperationController.java",
        "applications/platform-app/src/main/java/com/example/platform/web/render/TimelineInitializeOperationController.java",
        "applications/platform-app/src/main/java/com/example/platform/web/render/TimelineMediaClipOperationController.java",
    }
    port_consumer_http = {
        path for path, source in public_route_sources.items()
        if re.search(r"\bOperationInvocationPort\b", source)
    }
    unauthorized_port_http = len(port_consumer_http - authorized_port_consumer_http)
    direct_service_http = {
        path for path, source in public_route_sources.items()
        if re.search(
            r"\b(?:CanonicalOperationInvocationService|TimelineMediaClipOperationService)\b",
            source)
        and not re.search(r"\bOperationInvocationPort\b", source)
    }
    legacy_h7_http_census_drift = abs(len(legacy_h7_http_paths) - 1)
    public_http_route_authorities = (
        len(direct_service_http)
        + unauthorized_port_http
        + legacy_h7_http_census_drift)

    normalized_schema_markers = (
        "operationinvocation", "operationrequest", "basecontenthash", "h8runtimejob",
    )

    def has_normalized_schema_marker(path: str, source: str) -> bool:
        normalized = re.sub(r"[^A-Za-z0-9]", "", path + "\n" + source).lower()
        return any(marker in normalized for marker in normalized_schema_markers)

    central_flyway_changes = {
        path for path in changed_paths if path.startswith(CENTRAL_FLYWAY_ROOT)
    }
    central_generated_jooq_changes = {
        path for path in changed_paths if path.startswith(CENTRAL_GENERATED_JOOQ_ROOT)
    }
    central_schema_generation_changes = {
        path for path in changed_paths
        if path.startswith(CENTRAL_SCHEMA_GENERATION_ROOT)
        and not path.startswith(CENTRAL_GENERATED_JOOQ_ROOT)
    }
    schema_mutation_authorities = sum(
        1 for path, source in sources.items()
        if path.endswith(".sql")
        and (has_normalized_schema_marker(path, source)
             or "timeline.media-clip.add" in (path + "\n" + source).lower()))
    schema_mutation_authorities += (
        len(central_flyway_changes) + len(central_schema_generation_changes))
    jooq_generated_mutation_authorities = sum(
        1 for path, source in java_sources.items()
        if "jooq" in path.lower() and "generated" in path.lower()
        and (has_normalized_schema_marker(path, source)
             or re.search(
                 r"(?i)(?:timeline\.media-clip\.add|CanonicalOperationInvocationService|"
                 r"TimelineMediaClipOperationService)", path + "\n" + source)))
    jooq_generated_mutation_authorities += len(central_generated_jooq_changes)
    camelcase_schema_marker_escapes = sum(
        1 for path, source in sources.items()
        if (path.endswith(".sql") or ("jooq" in path.lower() and "generated" in path.lower()))
        and has_normalized_schema_marker(path, source))
    delegate = "mediaClipService.invoke(request, context)"
    unsupported_missing = int(not exact_unsupported_operation_guard(
        generic_invoke, delegate))

    pipeline_violations = 0
    generic_sequence = (
        "OperationInvocationFailureCode.INVALID_REQUEST",
        "OperationDefinition.V1.ADD_MEDIA_CLIP.definitionId()",
        "OperationTargetRequest.TimelineTargetRequest",
        "OperationParameters.AddMediaClipParameters",
        "context.actor()",
        delegate,
    )
    pipeline_violations += int(not ordered(generic_invoke, generic_sequence))
    pipeline_violations += int(generic_invoke.count(delegate) != 1)
    public_apply_body = method_body(h7_service, "authorizeAndApply")
    public_preview_body = method_body(h7_service, "preview")
    internal_invoke_body = method_body(h7_service, "invoke")
    internal_prepare_body = method_body(h7_service, "prepareInternal")
    execute_body = method_body(h7_service, "executePrepared")
    prepare_body = method_body(h7_service, "prepare")
    preparation_authorization_body = method_body(
        h7_service, "requirePreparationAuthorization")
    pipeline_violations += int(not ordered(execute_body, (
        "prepared.plan().planDigest().equals(expectedPlanDigest)",
        "authorizationPort.decide", "operationPlanDigest", "AuthorizationDecision",
        "ApplyContext", "applyService.apply")))
    pipeline_violations += int(not exact_authorization_decision_binding(execute_body))
    pipeline_violations += int(
        not has_required_preparation_authorization_first(public_apply_body)
        or not ordered(public_apply_body, (
            "requirePreparationAuthorization", "PreparedOperation prepared = prepare",
            "executePrepared")))
    pipeline_violations += int(
        not has_required_preparation_authorization_first(public_preview_body)
        or not ordered(public_preview_body, (
            "requirePreparationAuthorization",
            "prepare(tenantId, projectId, toOperationRequest")))
    pipeline_violations += int(
        not has_required_preparation_authorization_first(internal_prepare_body)
        or not ordered(internal_prepare_body, (
            "requirePreparationAuthorization", "prepare(tenantId, projectId, request)")))
    pipeline_violations += int(
        not authorization_helper_fails_closed(preparation_authorization_body))
    # 7585beba renamed the entry point to prepareForInvocation; it still funnels
    # into prepareInternal/prepareClipEdit before executePrepared.
    pipeline_violations += int(not ordered(internal_invoke_body, (
        "prepareForInvocation", "executePrepared", "prepared.plan().planDigest()")))
    pipeline_violations += int(not ordered(prepare_body, (
        "findById", "timelineContentDigest", "findPayloadDocument",
        "OperationRequestResolver.resolve", "sourceValidator.validate", "planner.plan",
        "timelineValidator.validateDocument", "OperationPlanPreview.of")))

    exact_digest_mismatch_branch = re.compile(
        r"if\s*\(\s*!\s*prepared\s*\.\s*plan\s*\(\s*\)\s*\.\s*planDigest\s*"
        r"\(\s*\)\s*\.\s*equals\s*\(\s*expectedPlanDigest\s*\)\s*\)\s*"
        r"\{(?P<body>[^{}]*)\}", flags=re.DOTALL)
    digest_mismatch_branches = list(exact_digest_mismatch_branch.finditer(execute_body))
    exact_fail_closed_digest_branch = (
        len(digest_mismatch_branches) == 1
        and is_exact_plan_changed_throw(digest_mismatch_branches[0].group("body"))
        and has_exact_leading_digest_guard(execute_body))
    nullable_digest_gate = re.compile(
        r"(?:expectedPlanDigest\s*!=\s*null|Objects\s*\.\s*nonNull\s*"
        r"\(\s*expectedPlanDigest\s*\))\s*(?:&&|\?).{0,240}"
        r"prepared\s*\.\s*plan\s*\(\s*\)\s*\.\s*planDigest",
        flags=re.DOTALL)
    internal_digest_argument = re.compile(
        r"executePrepared\s*\(\s*tenantId\s*,\s*(?:target\s*\.\s*timelineId\s*\(\s*\)|projectId)\s*,\s*"
        r"prepared\s*,\s*prepared\s*\.\s*plan\s*\(\s*\)\s*\.\s*planDigest\s*\(\s*\)\s*,\s*"
        r"context\s*\.\s*invocationId\s*\(\s*\)",
        flags=re.DOTALL)
    null_expected_plan_digest_bypass = (
        int(not exact_fail_closed_digest_branch)
        + int(occurrences(r"\bexpectedPlanDigest\b", execute_body) != 1)
        + len(nullable_digest_gate.findall(execute_body))
        + int(not internal_digest_argument.search(internal_invoke_body))
        + occurrences(r"executePrepared\s*\([^;]{0,500},\s*null\s*,", internal_invoke_body)
    )

    writer_definitions = declarations(
        sources, r"\bclass\s+TimelineRevisionSaveService\b", "TimelineRevisionSaveService")
    head_definitions = declarations(
        sources, r"\bclass\s+TimelineRevisionRefMutation\b", "TimelineRevisionRefMutation")
    h8_writer_authority = occurrences(
        r"\b(?:TimelineRevisionSaveService|TimelineRevisionRepository|"
        r"TimelineRevisionPersistence|TimelineRevisionRefMutation|HeadUpdatePort|"
        r"saveRevision|insertRevision|advanceHead|updateHead)\b", adapter_and_extensions)
    h8_head_authority = occurrences(
        r"\b(?:TimelineRevisionRefMutation|TimelineRevisionRefHeadUpdateAdapter|HeadUpdatePort|"
        r"advanceHead|updateHead|moveRef|writeRef|setHead)\b",
        delegated_and_extensions + "\n" + generic_service)
    h8_plan_authority = occurrences(
        r"\b(?:OperationPlan|OperationPlanner|OperationPlanApplyService|PlannedChange)\b",
        adapter_and_extensions)

    counts = {
        "OPERATION_REQUEST_AUTHORITY_COUNT": request_authorities,
        "NEW_OPERATION_REQUEST_PEER_TYPE_COUNT": request_peers,
        "OPERATION_INVOCATION_PORT_AUTHORITY_COUNT": port_authorities,
        "OPERATION_INVOCATION_PORT_IMPLEMENTATION_COUNT": implementations,
        "WORKFLOW_PEER_INVOCATION_PORT_COUNT": workflow_peer_ports,
        "WORKFLOW_PEER_OPERATION_RESULT_AUTHORITY_COUNT": workflow_peer_results,
        "LEGACY_WORKFLOW_INVOCATION_PORT_DEFINITION_COUNT": sum(
            name in {"CanonicalOperationInvocationPort", "OperationInvocationPort"}
            for name in workflow_names),
        "LEGACY_WORKFLOW_OPERATION_RESULT_DEFINITION_COUNT": sum(
            name in {"CanonicalOperationResult", "CanonicalOperationException"}
            for name in workflow_names),
        "WORKFLOW_OPERATION_PLAN_IMPORT_COUNT": workflow_plan_usage,
        "WORKFLOW_OPERATION_PLANNER_IMPORT_COUNT": workflow_planner_usage,
        "WORKFLOW_TIMELINE_WRITER_IMPORT_COUNT": workflow_writer_usage,
        "WORKFLOW_GENERIC_TIMELINE_PATCH_USAGE_COUNT": occurrences(generic_patch, workflow),
        "WORKFLOW_JOOQ_IMPORT_COUNT": workflow_jooq_usage,
        "WORKFLOW_CANONICAL_MEDIA_WRITER_COUNT": occurrences(canonical_writer, workflow),
        "WORKFLOW_OPERATION_RESULT_REAUTHORING_COUNT": workflow_peer_results,
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT": len(fully_qualified_escape_edges),
        "WORKFLOW_TO_OPERATION_UNEXPOSED_DEPENDENCY_COUNT": unexposed_imports,
        "WORKFLOW_OPERATION_INVOCATION_ALLOWED_DEPENDENCY_COUNT": invocation_dependency,
        "WORKFLOW_BROAD_OPERATION_ALLOWED_DEPENDENCY_COUNT": broad_dependency,
        "BROAD_OPERATION_PACKAGE_EXPOSURE_COUNT": broad_exposure,
        "FORBIDDEN_INVOCATION_PUBLIC_SIGNATURE_TYPE_COUNT": forbidden_signatures,
        "REQUEST_CONTROLLED_ACTOR_AUTHORITY_COUNT": request_actor,
        "REQUEST_CONTROLLED_ADMIN_AUTHORITY_COUNT": request_admin,
        "DUPLICATE_TENANT_AUTHORITY_COUNT": duplicate_tenant,
        "WORKFLOW_PROVENANCE_AS_CANONICAL_AUTHORITY_COUNT": workflow_provenance,
        "H8_PROVIDER_BINDING_FIELD_COUNT": provider_fields,
        "H8_WORKER_BINDING_FIELD_COUNT": worker_fields,
        "H8_DEVICE_BINDING_FIELD_COUNT": device_fields,
        "H8_STORAGE_IMPLEMENTATION_IMPORT_COUNT": storage_imports,
        "MUTABLE_LATEST_FALLBACK_COUNT": mutable_latest,
        "REFLECTION_OPERATION_EXECUTION_FALLBACK_COUNT": reflection,
        "GENERIC_OPERATION_PLANNER_FALLBACK_COUNT": generic_planner,
        "EXECUTABLE_OPERATION_DEFINITION_COUNT": executable_definition_count,
        "DUPLICATE_OPERATION_INVOCATION_RESULT_AUTHORITY_COUNT": duplicate_result_authorities,
        "DUPLICATE_OPERATION_INVOCATION_FAILURE_AUTHORITY_COUNT": duplicate_failure_authorities,
        "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT": (
            alternate_result_authority_escapes),
        "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT": (
            alternate_failure_authority_escapes),
        "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT": raw_string_failure_inference,
        "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT": (
            missing_exact_base_hash_fail_closed),
        "H8_PUBLIC_HTTP_ROUTE_AUTHORITY_COUNT": public_http_route_authorities,
        "H8_SCHEMA_MUTATION_AUTHORITY_COUNT": schema_mutation_authorities,
        "H8_JOOQ_GENERATED_MUTATION_AUTHORITY_COUNT": jooq_generated_mutation_authorities,
        "CAMELCASE_SCHEMA_MARKER_ESCAPE_COUNT": camelcase_schema_marker_escapes,
        "UNSUPPORTED_OPERATION_FAIL_CLOSED_MISSING_COUNT": unsupported_missing,
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT": pipeline_violations,
        "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT": null_expected_plan_digest_bypass,
        "H8_NEW_TIMELINE_WRITER_COUNT": abs(writer_definitions - 1) + h8_writer_authority,
        "H8_NEW_HEAD_AUTHORITY_COUNT": h8_head_authority,
        "H8_NEW_OPERATION_PLAN_AUTHORITY_COUNT": h8_plan_authority,
        "CANONICAL_TIMELINE_HEAD_AUTHORITY_COUNT": head_definitions,
        "CANONICAL_TIMELINE_MUTATION_WRITER_AUTHORITY_COUNT": writer_definitions,
        "H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT": changed_path_scope_violations,
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT": (
            governed_hash_mismatches),
        "UNCLASSIFIED": len(details) + annotation_graph_errors,
    }
    return Evaluation(counts, tuple(details))


def replace_once(sources: dict[str, str], suffix: str, old: str, new: str) -> dict[str, str]:
    changed = dict(sources)
    matches = [path for path in changed if path.endswith(suffix)]
    if len(matches) != 1 or old not in changed[matches[0]]:
        raise RuntimeError(f"self-test mutation anchor missing: {suffix}: {old}")
    changed[matches[0]] = changed[matches[0]].replace(old, new, 1)
    return changed


def with_source(sources: dict[str, str], path: str, source: str) -> dict[str, str]:
    changed = dict(sources)
    changed[path] = source
    return changed


def replace_source(sources: dict[str, str], suffix: str, source: str) -> dict[str, str]:
    changed = dict(sources)
    matches = [path for path in changed if path.endswith(suffix)]
    if len(matches) != 1:
        raise RuntimeError(f"self-test source anchor missing: {suffix}")
    changed[matches[0]] = source
    return changed


def with_called_helper(
        sources: dict[str, str], helper_name: str, helper_source: str,
        call: str = "run(request)") -> dict[str, str]:
    changed = with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/"
        f"{helper_name}.java",
        "package com.example.platform.operation.application; " + helper_source)
    return replace_once(
        changed, "CanonicalOperationInvocationService.java",
        "mediaClipService.invoke(request, context).result()",
        f"new {helper_name}().{call};\n"
        "            mediaClipService.invoke(request, context).result()")


def with_fully_qualified_called_helper(
        sources: dict[str, str], helper_name: str, helper_source: str) -> dict[str, str]:
    package_name = "com.example.platform.operation.application.escape"
    changed = with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/escape/"
        f"{helper_name}.java",
        f"package {package_name}; " + helper_source)
    return replace_once(
        changed, "CanonicalOperationInvocationService.java",
        "mediaClipService.invoke(request, context).result()",
        f"{package_name}.{helper_name}.run(request);\n"
        "            mediaClipService.invoke(request, context).result()")


def with_imported_called_helper(
        sources: dict[str, str], helper_name: str, helper_source: str) -> dict[str, str]:
    package_name = "com.example.platform.operation.application.escape"
    changed = with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/escape/"
        f"{helper_name}.java",
        f"package {package_name}; " + helper_source)
    changed = replace_once(
        changed, "CanonicalOperationInvocationService.java",
        "package com.example.platform.operation.application;\n",
        "package com.example.platform.operation.application;\n\n"
        f"import {package_name}.{helper_name};\n")
    return replace_once(
        changed, "CanonicalOperationInvocationService.java",
        "mediaClipService.invoke(request, context).result()",
        f"{helper_name}.run(request);\n"
        "            mediaClipService.invoke(request, context).result()")


def mutated_source_paths(
        original: dict[str, str], mutated: dict[str, str]) -> set[str]:
    return {
        path for path in set(original) | set(mutated)
        if original.get(path) != mutated.get(path)
    }


def append_to_existing_source(
        sources: dict[str, str], path: str, addition: str) -> dict[str, str]:
    if path not in sources:
        raise RuntimeError(f"self-test source anchor missing: {path}")
    return with_source(sources, path, sources[path] + addition)


def run_scope_lifecycle_controls(
        root: Path, sources: dict[str, str],
        changed_paths: set[str]) -> tuple[int, int]:
    """Exercise immutable checkpoint and descendant lifecycle invariants."""
    controls: list[tuple[str, bool, str]] = []

    current_paths, current_errors, current_descendant = (
        historical_h8_changed_paths(root))
    current_evaluation = evaluate(
        sources, current_errors, changed_paths=current_paths)
    controls.append((
        "current_frontend_descendant_head",
        current_descendant and not current_errors and current_evaluation.passed,
        "H8_ACCEPTED_CANONICAL_SHA_ANCESTOR_OF_HEAD"))
    controls.append((
        "historical_h8_delta_exact_authorized_22_paths",
        current_paths == H8_AUTHORIZED_CHANGED_PATHS
        and len(current_paths) == 22,
        "H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT"))

    invalid_checkpoint_detected = True
    for invalid_checkpoint in ("0" * 40, "not-a-commit"):
        invalid_paths, invalid_errors, invalid_descendant = (
            historical_h8_changed_paths(
                root, accepted_canonical_sha=invalid_checkpoint))
        invalid_evaluation = evaluate(
            sources, invalid_errors, changed_paths=invalid_paths)
        invalid_checkpoint_detected = invalid_checkpoint_detected and (
            bool(invalid_errors)
            and not invalid_descendant
            and invalid_evaluation.counts["UNCLASSIFIED"] > 0
            and not invalid_evaluation.passed)
    controls.append((
        "missing_and_invalid_accepted_checkpoint_fail_closed",
        invalid_checkpoint_detected,
        "UNCLASSIFIED"))

    non_descendant_paths, non_descendant_errors, non_descendant = (
        historical_h8_changed_paths(
            root, current_head=H8_PRE_CANONICAL_BASE_SHA))
    non_descendant_evaluation = evaluate(
        sources, non_descendant_errors, changed_paths=non_descendant_paths)
    controls.append((
        "checkout_not_descended_from_accepted_fails_closed",
        not non_descendant
        and bool(non_descendant_errors)
        and non_descendant_evaluation.counts["UNCLASSIFIED"] > 0
        and not non_descendant_evaluation.passed,
        "UNCLASSIFIED"))

    checkpoint_paths, checkpoint_errors, checkpoint_descendant = (
        historical_h8_changed_paths(
            root, current_head=H8_ACCEPTED_CANONICAL_SHA))
    descendant_delta_present = False
    command = (
        "git", "diff", "--quiet", H8_ACCEPTED_CANONICAL_SHA, "HEAD", "--")
    try:
        completed = subprocess.run(
            command, cwd=root, check=False, capture_output=True, timeout=30)
        descendant_delta_present = completed.returncode == 1
    except (OSError, subprocess.SubprocessError):
        descendant_delta_present = False
    controls.append((
        "legitimate_descendant_paths_excluded_from_historical_scope",
        descendant_delta_present
        and checkpoint_descendant
        and not checkpoint_errors
        and checkpoint_paths == current_paths == changed_paths
        and evaluate(sources, changed_paths=current_paths).passed,
        "H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT"))

    unauthorized_scope = set(changed_paths)
    unauthorized_scope.add(
        "frontend/src/main/typescript/h8-unauthorized-candidate-scope.ts")
    unauthorized_evaluation = evaluate(
        sources, changed_paths=unauthorized_scope)
    controls.append((
        "unauthorized_h8_candidate_scope_mutation",
        unauthorized_evaluation.counts[
            "H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT"] > 0
        and not unauthorized_evaluation.passed,
        "H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT"))

    failures = 0
    for name, detected, law in controls:
        print(f"H8_MUTATION {name}={'PASS' if detected else 'FAIL'} {law}")
        failures += int(not detected)
    return len(controls), failures


def run_self_test(
        root: Path, sources: dict[str, str], changed_paths: set[str]) -> bool:
    baseline = evaluate(sources, changed_paths=changed_paths)
    if not baseline.passed:
        print("H8_MUTATION baseline=FAIL")
        print("H8_MUTATION_MATRIX_TOTAL=0")
        print("H8_MUTATION_MATRIX_FAILURES=1")
        return False

    cases: list[tuple[str, tuple[str, ...], dict[str, str]]] = []
    cases.append(("duplicate_request_type", ("NEW_OPERATION_REQUEST_PEER_TYPE_COUNT",), with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/peer/OperationRequest.java",
        "package com.example.platform.operation.operation.peer; "
        "public record OperationRequest(String baseRevisionId) {}")))
    cases.append(("second_invocation_port", ("OPERATION_INVOCATION_PORT_AUTHORITY_COUNT",), with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/PeerOperationInvocationPort.java",
        "package com.example.platform.operation.invocation; interface PeerOperationInvocationPort {}")))
    cases.append(("second_port_implementation", ("OPERATION_INVOCATION_PORT_IMPLEMENTATION_COUNT",), with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/PeerInvocationService.java",
        "package com.example.platform.operation.application; class PeerInvocationService implements OperationInvocationPort {}")))
    cases.append(("workflow_peer_shadow", ("WORKFLOW_PEER_INVOCATION_PORT_COUNT",), with_source(
        sources,
        "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/Peer.java",
        "package com.example.platform.workflow; interface WorkflowOperationNodeExecutor {}")))
    cases.append(("workflow_operation_plan_import", ("WORKFLOW_OPERATION_PLAN_IMPORT_COUNT",), with_source(
        sources,
        "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/PlanLeak.java",
        "package com.example.platform.workflow;\n"
        "import com.example.platform.operation.plan.OperationPlan;\nclass PlanLeak {}")))
    cases.append(("workflow_published_timeline_writer_port", (
        "WORKFLOW_TIMELINE_WRITER_IMPORT_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/PortWriterLeak.java",
            "package com.example.platform.workflow; "
            "import com.example.platform.timeline.api.revision.TimelineRevisionCommands; "
            "class PortWriterLeak { TimelineRevisionCommands writer; }")))
    cases.append(("workflow_timeline_writer_patch", (
        "WORKFLOW_TIMELINE_WRITER_IMPORT_COUNT", "WORKFLOW_GENERIC_TIMELINE_PATCH_USAGE_COUNT"), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/WriterLeak.java",
            "package com.example.platform.workflow;\n"
            "import com.example.platform.timeline.app.TimelineRevisionSaveService;\n"
            "import com.example.platform.timeline.patch.TimelinePatch;\nclass WriterLeak {}")))
    cases.append(("broad_package_exposure", ("BROAD_OPERATION_PACKAGE_EXPOSURE_COUNT",), with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/plan/package-info.java",
        "@org.springframework.modulith.NamedInterface(\"invocation\") package com.example.platform.operation.plan;")))
    cases.append(("context_tenant_admin_authority", (
        "REQUEST_CONTROLLED_ADMIN_AUTHORITY_COUNT", "DUPLICATE_TENANT_AUTHORITY_COUNT"), replace_once(
            sources, "OperationInvocationContext.java", "String invocationId,\n        Provenance provenance",
            "String invocationId,\n        String tenantId,\n        boolean admin,\n        Provenance provenance")))
    cases.append(("provider_runtime_field", ("H8_PROVIDER_BINDING_FIELD_COUNT",), replace_once(
        sources, "OperationInvocationContext.java", "String invocationId,\n        Provenance provenance",
        "String invocationId,\n        String providerRuntimeBinding,\n        Provenance provenance")))
    cases.append(("reflection_fallback", ("REFLECTION_OPERATION_EXECUTION_FALLBACK_COUNT",), replace_once(
        sources, "CanonicalOperationInvocationService.java", "mediaClipService.invoke(request, context).result()",
        "Class.forName(request.definitionId().value());\n            mediaClipService.invoke(request, context).result()")))
    cases.append(("generic_planner_fallback", ("GENERIC_OPERATION_PLANNER_FALLBACK_COUNT",), replace_once(
        sources, "CanonicalOperationInvocationService.java", "mediaClipService.invoke(request, context).result()",
        "new OperationPlanner().plan(null, null, null);\n            mediaClipService.invoke(request, context).result()")))
    cases.append(("unsupported_fail_closed_removed", (
        "UNSUPPORTED_OPERATION_FAIL_CLOSED_MISSING_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "OperationInvocationFailureCode.UNSUPPORTED_OPERATION", "OperationInvocationFailureCode.INVALID_REQUEST")))
    cases.append(("delegate_removed", ("OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
        sources, "CanonicalOperationInvocationService.java", "mediaClipService.invoke(request, context)",
        "mediaClipService.toString()")))
    order_break = replace_once(
        sources, "TimelineMediaClipOperationService.java",
        "var sourceValidation = sourceValidator.validate(",
        "var sourceValidation = sourceValidator.check(")
    order_break = replace_once(
        order_break, "TimelineMediaClipOperationService.java",
        "OperationPlanPreview genericPreview = OperationPlanPreview.of(plan);",
        "sourceValidator.validate(null, tenantId, projectId, null);\n"
        "        OperationPlanPreview genericPreview = OperationPlanPreview.of(plan);")
    cases.append(("delegated_pipeline_order_break", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), order_break))
    cases.append(("second_invocation_result_authority", (
        "DUPLICATE_OPERATION_INVOCATION_RESULT_AUTHORITY_COUNT",), with_source(
            sources,
            "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/"
            "PeerOperationInvocationResult.java",
            "package com.example.platform.operation.invocation; "
            "record OperationInvocationResult(String value) {}")))
    cases.append(("second_invocation_failure_authority", (
        "DUPLICATE_OPERATION_INVOCATION_FAILURE_AUTHORITY_COUNT",), with_source(
            sources,
            "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/"
            "PeerOperationInvocationFailure.java",
            "package com.example.platform.operation.invocation; "
            "final class PeerOperationInvocationFailure extends RuntimeException {}")))
    cases.append(("h8_direct_timeline_writer_access", (
        "H8_NEW_TIMELINE_WRITER_COUNT",), with_source(
            sources,
            "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/"
            "DirectWriterOperationInvocationService.java",
            "package com.example.platform.operation.application; "
            "final class DirectWriterOperationInvocationService implements OperationInvocationPort { "
            "TimelineRevisionSaveService writer; }")))
    cases.append(("h8_timeline_head_mutation_authority", (
        "H8_NEW_HEAD_AUTHORITY_COUNT",), with_source(
            sources,
            "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/"
            "HeadMutatingOperationInvocationService.java",
            "package com.example.platform.operation.application; "
            "final class HeadMutatingOperationInvocationService implements OperationInvocationPort { "
            "HeadUpdatePort headUpdatePort; }")))
    cases.append(("h8_operation_plan_shadow", (
        "H8_NEW_OPERATION_PLAN_AUTHORITY_COUNT",), with_source(
            sources,
            "modules/editing/operation-module/src/main/java/com/example/platform/operation/invocation/"
            "InvocationOperationPlanShadow.java",
            "package com.example.platform.operation.invocation; "
            "final class InvocationOperationPlanShadow { OperationPlan plan; }")))
    cases.append(("h8_public_http_route", (
        "H8_PUBLIC_HTTP_ROUTE_AUTHORITY_COUNT",), with_source(
            sources,
            "applications/platform-app/src/main/java/com/example/platform/web/H8OperationInvocationController.java",
            "package com.example.platform.web; @RestController "
            "final class H8OperationInvocationController { OperationInvocationPort port; }")))
    cases.append(("h8_schema_mutation_authority", (
        "H8_SCHEMA_MUTATION_AUTHORITY_COUNT",), with_source(
            sources,
            "applications/platform-app/src/main/resources/db/migration/V999__h8_invocation.sql",
            "create table operation_invocation (base_content_hash varchar(64) not null);")))
    cases.append(("h8_generated_jooq_mutation_authority", (
        "H8_JOOQ_GENERATED_MUTATION_AUTHORITY_COUNT",), with_source(
            sources,
            "applications/platform-app/build/generated-src/jooq/main/com/example/platform/jooq/"
            "tables/OperationInvocation.java",
            "package com.example.platform.jooq.tables; "
            "public final class OperationInvocation { String baseContentHash; }")))
    cases.append(("unbounded_registered_definition_dispatch", (
        "EXECUTABLE_OPERATION_DEFINITION_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "OperationDefinition.V1.ADD_MEDIA_CLIP.definitionId()",
            "registeredDefinition.definitionId()")))
    cases.append(("second_executable_operation_definition", (
        "EXECUTABLE_OPERATION_DEFINITION_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "if (request.definitionId().equals(OperationDefinition.V1.DELETE.definitionId()) "
            "&& request.definitionVersion().equals(OperationDefinition.V1.DELETE.version())) { "
            "throw new IllegalStateException(); }\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("raw_string_failure_inference", (
        "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "if (failure.getMessage().contains(\"missing\")) { throw failure; }\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("missing_base_content_hash_fails_open", (
        "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT",), replace_source(
            sources, "operation/operation/OperationRequest.java",
            "package com.example.platform.operation.operation; "
            "@org.springframework.modulith.NamedInterface(\"invocation\") "
            "public record OperationRequest(String baseContentHash) {}")))
    cases.append(("missing_base_hash_latest_fallback", (
        "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "if (request.baseContentHash() == null) { loadLatest(); }\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("called_helper_direct_timeline_writer", (
        "H8_NEW_TIMELINE_WRITER_COUNT", "UNCLASSIFIED"), with_called_helper(
            sources, "CalledTimelineWriterHelper",
            "final class CalledTimelineWriterHelper { "
            "TimelineRevisionSaveService writer; "
            "void run(OperationRequest request) { writer.saveRevision(null); } }")))
    cases.append(("called_helper_timeline_ref_head_mutation", (
        "H8_NEW_HEAD_AUTHORITY_COUNT", "UNCLASSIFIED"), with_called_helper(
            sources, "CalledTimelineHeadHelper",
            "final class CalledTimelineHeadHelper { HeadUpdatePort head; "
            "void run(OperationRequest request) { head.updateHead(null); } }")))
    cases.append(("called_helper_operation_planner_plan_result_authority", (
        "H8_NEW_OPERATION_PLAN_AUTHORITY_COUNT",
        "DUPLICATE_OPERATION_INVOCATION_RESULT_AUTHORITY_COUNT", "UNCLASSIFIED"),
        with_called_helper(
            sources, "CalledPlanAuthorityHelper",
            "final class CalledPlanAuthorityHelper { OperationPlanner planner; "
            "OperationPlan plan; ApplyResult result; void run(OperationRequest request) {} "
            "record HelperOperationResult(ApplyResult result) {} }")))
    cases.append(("called_helper_registered_definition_dispatch", (
        "EXECUTABLE_OPERATION_DEFINITION_COUNT", "UNCLASSIFIED"), with_called_helper(
            sources, "CalledRegisteredDispatchHelper",
            "final class CalledRegisteredDispatchHelper { "
            "void run(OperationRequest request) { registeredDefinition.dispatch(request); } }")))
    cases.append(("called_helper_raw_message_inference", (
        "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT", "UNCLASSIFIED"), with_called_helper(
            sources, "CalledRawFailureHelper",
            "final class CalledRawFailureHelper { void run(OperationRequest request) { "
            "if (failure.getMessage().contains(\"missing\")) { throw failure; } } }")))
    cases.append(("called_helper_missing_hash_latest_fallback", (
        "MUTABLE_LATEST_FALLBACK_COUNT",
        "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT", "UNCLASSIFIED"),
        with_called_helper(
            sources, "CalledLatestFallbackHelper",
            "final class CalledLatestFallbackHelper { void run(OperationRequest request) { "
            "if (request.baseContentHash() == null) { loadLatest(); } } }")))
    cases.append(("workflow_fully_qualified_operation_plan", (
        "WORKFLOW_OPERATION_PLAN_IMPORT_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/FullyQualifiedPlanLeak.java",
            "package com.example.platform.workflow; final class FullyQualifiedPlanLeak { "
            "com.example.platform.operation.plan.OperationPlan plan; }")))
    cases.append(("workflow_fully_qualified_operation_planner", (
        "WORKFLOW_OPERATION_PLANNER_IMPORT_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/FullyQualifiedPlannerLeak.java",
            "package com.example.platform.workflow; final class FullyQualifiedPlannerLeak { "
            "com.example.platform.operation.plan.OperationPlanner planner; }")))
    cases.append(("workflow_fully_qualified_jooq", (
        "WORKFLOW_JOOQ_IMPORT_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/FullyQualifiedJooqLeak.java",
            "package com.example.platform.workflow; final class FullyQualifiedJooqLeak { "
            "org.jooq.DSLContext context; com.example.platform.jooq.tables.Records records; }")))
    cases.append(("canonical_service_public_controller_injection", (
        "H8_PUBLIC_HTTP_ROUTE_AUTHORITY_COUNT", "UNCLASSIFIED"), with_source(
            sources,
            "applications/platform-app/src/main/java/com/example/platform/web/PublicInvocationController.java",
            "package com.example.platform.web; @RestController public final class "
            "PublicInvocationController { CanonicalOperationInvocationService service; }")))
    cases.append(("timeline_service_public_controller_injection", (
        "H8_PUBLIC_HTTP_ROUTE_AUTHORITY_COUNT", "UNCLASSIFIED"), with_source(
            sources,
            "applications/platform-app/src/main/java/com/example/platform/web/PublicTimelineController.java",
            "package com.example.platform.web; @RestController public final class "
            "PublicTimelineController { TimelineMediaClipOperationService service; }")))
    cases.append(("generic_h8_schema_mutation", (
        "H8_SCHEMA_MUTATION_AUTHORITY_COUNT",), with_source(
            sources,
            "applications/platform-app/src/main/resources/db/migration/V999__h8_runtime.sql",
            "create table h8_runtime_job (id bigint primary key);")))
    cases.append(("generic_h8_generated_jooq_type", (
        "H8_JOOQ_GENERATED_MUTATION_AUTHORITY_COUNT",), with_source(
            sources,
            "applications/platform-app/build/generated-src/jooq/main/com/example/platform/jooq/"
            "tables/H8RuntimeJob.java",
            "package com.example.platform.jooq.tables; public final class H8RuntimeJob {}")))
    cases.append(("new_unclassified_h8_runtime_source", ("UNCLASSIFIED",), with_source(
        sources,
        "modules/rendering/render-module/src/main/java/com/example/platform/render/runtime/H8InvocationRuntime.java",
        "package com.example.platform.render.runtime; final class H8InvocationRuntime { "
        "OperationInvocationContext context; }")))

    old_case_count = len(cases)
    cases.append(("fqcn_workflow_to_operation_internal", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT",
        "WORKFLOW_OPERATION_PLANNER_IMPORT_COUNT"), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/FqOperationInternal.java",
            "package com.example.platform.workflow; public final class FqOperationInternal { "
            "void run() { com.example.platform.operation.operation.OperationRequestResolver"
            ".resolve(null, null); } }")))
    cases.append(("fqcn_workflow_to_timeline_writer", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT",
        "WORKFLOW_TIMELINE_WRITER_IMPORT_COUNT"), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/FqTimelineWriter.java",
            "package com.example.platform.workflow; public final class FqTimelineWriter { "
            "com.example.platform.timeline.app.TimelineRevisionSaveService writer; "
            "void run() { writer.saveRevision(null); } }")))
    cases.append(("fqcn_called_helper_all_mechanics", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT", "H8_NEW_TIMELINE_WRITER_COUNT",
        "H8_NEW_HEAD_AUTHORITY_COUNT", "H8_NEW_OPERATION_PLAN_AUTHORITY_COUNT",
        "EXECUTABLE_OPERATION_DEFINITION_COUNT", "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT",
        "MUTABLE_LATEST_FALLBACK_COUNT", "UNCLASSIFIED"),
        with_fully_qualified_called_helper(
            sources, "FqHostileHelper",
            "public final class FqHostileHelper { TimelineRevisionSaveService writer; "
            "HeadUpdatePort head; OperationPlanner planner; OperationPlan plan; ApplyResult result; "
            "public static void run(OperationRequest request) { writer.saveRevision(null); "
            "head.updateHead(null); registeredDefinition.dispatch(request); "
            "if (failure.getMessage().contains(\"missing\")) { loadLatest(); } } "
            "record HelperOperationResult(ApplyResult result) {} }")))
    cases.append(("fqcn_called_helper_known_name_spoof", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT", "UNCLASSIFIED"),
        with_fully_qualified_called_helper(
            sources, "MediaTime",
            "public final class MediaTime { public static void run(OperationRequest request) {} }")))
    cases.append(("imported_known_name_spoof_helper", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT", "UNCLASSIFIED"),
        with_imported_called_helper(
            sources, "MediaTime",
            "public final class MediaTime { public static void run(OperationRequest request) {} }")))
    cases.append(("imported_known_name_nested_InvocationReceipt", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT", "UNCLASSIFIED",
        "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"),
        with_imported_called_helper(
            sources, "MediaTime",
            "public final class MediaTime { public static void run(OperationRequest request) {} "
            "public record InvocationReceipt(String status, String revision, String digest) {} }")))
    cases.append(("imported_known_name_helper_all_forbidden_mechanics", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT", "H8_NEW_TIMELINE_WRITER_COUNT",
        "H8_NEW_HEAD_AUTHORITY_COUNT", "H8_NEW_OPERATION_PLAN_AUTHORITY_COUNT",
        "EXECUTABLE_OPERATION_DEFINITION_COUNT", "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT",
        "MUTABLE_LATEST_FALLBACK_COUNT", "UNCLASSIFIED"),
        with_imported_called_helper(
            sources, "MediaTime",
            "public final class MediaTime { TimelineRevisionSaveService writer; "
            "HeadUpdatePort head; OperationPlanner planner; OperationPlan plan; ApplyResult result; "
            "public static void run(OperationRequest request) { writer.saveRevision(null); "
            "head.updateHead(null); registeredDefinition.dispatch(request); "
            "if (failure.getMessage().contains(\"missing\")) { loadLatest(); } } "
            "record HelperOperationResult(ApplyResult result) {} }")))
    for authority_name, declaration, law in (
            ("InvocationReceipt", "record", "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationOutcome", "record", "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationResponse", "interface", "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationResult", "record", "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationReply", "record", "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationProblem", "class", "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationError", "class", "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationFailure", "record", "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT"),
            ("InvocationFault", "record", "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT")):
        body = "{}" if declaration != "record" else "(String value) {}"
        cases.append((f"alternate_peer_{authority_name}", (law,), with_source(
            sources,
            f"modules/execution/workflow-module/src/main/java/com/example/platform/workflow/{authority_name}.java",
            f"package com.example.platform.workflow; public {declaration} "
            f"{authority_name}{body}")))
    cases.append(("structural_peer_invocation_result_record", (
        "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/InvocationCompletion.java",
            "package com.example.platform.workflow; public record InvocationCompletion("
            "String status, String revision, String digest) {}")))
    cases.append(("structural_peer_invocation_failure_record", (
        "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/InvocationRejection.java",
            "package com.example.platform.workflow; public record InvocationRejection("
            "String code, String reason, boolean retryable) {}")))
    cases.append(("pascalcase_schema_markers", (
        "H8_SCHEMA_MUTATION_AUTHORITY_COUNT", "CAMELCASE_SCHEMA_MARKER_ESCAPE_COUNT"), with_source(
            sources,
            "feature-module/src/main/resources/schema/OperationInvocation.sql",
            "create table OperationInvocation (id bigint); create table H8RuntimeJob (id bigint);")))
    cases.append(("lowercamel_schema_markers", (
        "H8_SCHEMA_MUTATION_AUTHORITY_COUNT", "CAMELCASE_SCHEMA_MARKER_ESCAPE_COUNT"), with_source(
            sources,
            "feature-module/src/main/resources/schema/operationInvocation.sql",
            "create table operationInvocation (id bigint); create table h8RuntimeJob (id bigint);")))
    cases.append(("marker_independent_central_schema_path_mutation", (
        "H8_SCHEMA_MUTATION_AUTHORITY_COUNT",), with_source(
            sources,
            CENTRAL_FLYWAY_ROOT + "V999__unrelated_control.sql",
            "create table unrelated_control (id bigint primary key);")))
    cases.append(("nullable_expected_plan_digest_bypass", (
        "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "if (!prepared.plan().planDigest().equals(expectedPlanDigest)) {",
            "if (expectedPlanDigest != null "
            "&& !prepared.plan().planDigest().equals(expectedPlanDigest)) {")))
    cases.append(("internal_null_expected_plan_digest", (
        "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "prepared.plan().planDigest(), context.invocationId(), context.actor()",
            "null, context.invocationId(), context.actor()")))
    cases.append(("wrong_digest_absorbed_by_assignment", (
        "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "throw new TimelineOperationException(TimelineOperationException.Code.PLAN_CHANGED,\n"
            "                    List.of(\"expected plan digest does not match freshly validated plan\"));",
            "expectedPlanDigest = prepared.plan().planDigest();")))
    cases.append(("prepare_internal_authorization_after_hydration", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, request);",
            "PreparedOperation prepared = prepare(tenantId, projectId, request);\n"
            "        requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepared;")))
    cases.append(("public_preview_prepare_before_authorization", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, toOperationRequest(projectId, command)).preview();",
            "prepare(tenantId, projectId, toOperationRequest(projectId, command));\n"
            "        requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, toOperationRequest(projectId, command)).preview();")))
    cases.append(("public_apply_prepare_before_authorization", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        PreparedOperation prepared = prepare(",
            "prepare(tenantId, projectId, toOperationRequest(projectId, command));\n"
            "        requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        PreparedOperation prepared = prepare(")))
    cases.append(("internal_findById_before_authorization", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, request);",
            "revisionSaveService.findById(tenantId, request.baseRevisionId());\n"
            "        requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, request);")))
    cases.append(("authorization_helper_contains_hydration", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "Objects.requireNonNull(actor, \"actor\");\n"
            "        if (!Objects.equals(tenantId, actor.tenantId())) {",
            "Objects.requireNonNull(actor, \"actor\");\n"
            "        revisionSaveService.findById(tenantId, projectId);\n"
            "        if (!Objects.equals(tenantId, actor.tenantId())) {")))
    cases.append(("dead_authorization_anchor_before_prepare", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, toOperationRequest(projectId, command)).preview();",
            "if (false) {\n"
            "            requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        }\n"
            "        return prepare(tenantId, projectId, toOperationRequest(projectId, command)).preview();")))
    cases.append(("duplicate_authorization_after_prepare", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, toOperationRequest(projectId, command)).preview();",
            "prepare(tenantId, projectId, toOperationRequest(projectId, command));\n"
            "        requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        requirePreparationAuthorization(tenantId, projectId, actor, TIMELINE_READ);\n"
            "        return prepare(tenantId, projectId, toOperationRequest(projectId, command)).preview();")))
    for authority_name in ("InvocationAcknowledgement", "InvocationDenial"):
        cases.append((f"alternate_peer_{authority_name}", (
            "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT",
            "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT"), with_source(
                sources,
                f"modules/execution/workflow-module/src/main/java/com/example/platform/workflow/"
                f"{authority_name}.java",
                f"package com.example.platform.workflow; public record {authority_name}("
                + ("String state, String version, String checksum) {}"
                   if authority_name == "InvocationAcknowledgement"
                   else "String errno, String explanation, long backoffMillis) {}"))))
    for authority_name in ("InvocationAcknowledgement", "InvocationDenial"):
        cases.append((f"imported_known_helper_nested_{authority_name}", (
            "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT",
            "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT"), replace_once(
                sources, "shared/time/MediaTime.java",
                "    public record MediaTimeSchema(long ticks, long timeScale, "
                "String schemaVersion) {}\n}",
                "    public record MediaTimeSchema(long ticks, long timeScale, "
                "String schemaVersion) {}\n\n"
                f"    public record {authority_name}("
                + ("String state, String version, String checksum) {}\n}"
                   if authority_name == "InvocationAcknowledgement"
                   else "String errno, String explanation, long backoffMillis) {}\n}"))))

    cases.append(("authorization_denial_return_bypass", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "throw new TimelineOperationException(\n"
            "                    TimelineOperationException.Code.AUTHORIZATION_DENIED,\n"
            "                    List.of(\"project operation access denied\"));",
            "return;")))
    cases.append(("authorization_denial_swallowed_catch", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "throw new TimelineOperationException(\n"
            "                    TimelineOperationException.Code.AUTHORIZATION_DENIED,\n"
            "                    List.of(\"project operation access denied\"));",
            "try {\n"
            "                throw new TimelineOperationException(\n"
            "                        TimelineOperationException.Code.AUTHORIZATION_DENIED,\n"
            "                        List.of(\"project operation access denied\"));\n"
            "            } catch (TimelineOperationException ignored) {\n"
            "                // denial swallowed\n"
            "            }")))
    cases.append(("digest_throw_swallowed_catch", (
        "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "throw new TimelineOperationException(TimelineOperationException.Code.PLAN_CHANGED,\n"
            "                    List.of(\"expected plan digest does not match freshly validated plan\"));",
            "try {\n"
            "                throw new TimelineOperationException(\n"
            "                        TimelineOperationException.Code.PLAN_CHANGED,\n"
            "                        List.of(\"expected plan digest does not match freshly validated plan\"));\n"
            "            } catch (TimelineOperationException ignored) {\n"
            "                // mismatch swallowed\n"
            "            }")))
    cases.append(("dead_digest_check", (
        "NULL_EXPECTED_PLAN_DIGEST_BYPASS_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "if (!prepared.plan().planDigest().equals(expectedPlanDigest)) {\n"
            "            throw new TimelineOperationException(TimelineOperationException.Code.PLAN_CHANGED,\n"
            "                    List.of(\"expected plan digest does not match freshly validated plan\"));\n"
            "        }",
            "if (false) {\n"
            "            if (!prepared.plan().planDigest().equals(expectedPlanDigest)) {\n"
            "                throw new TimelineOperationException(\n"
            "                        TimelineOperationException.Code.PLAN_CHANGED,\n"
            "                        List.of(\"expected plan digest does not match freshly validated plan\"));\n"
            "            }\n"
            "        }")))
    cases.append(("unicode_fqcn_and_invocation_authority_escape", (
        "FULLY_QUALIFIED_CROSS_PACKAGE_ESCAPE_COUNT",
        "WORKFLOW_OPERATION_PLANNER_IMPORT_COUNT",
        "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT"), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/UnicodeEscape.java",
            "pa\\u0063kage com.example.platform.workflow; public final class UnicodeEscape { "
            "void run() { com.example.platform.operation.\\uuuu006fperation."
            "OperationRequestResolver.resolve(null, null); } "
            "public record Invoc\\u0061tionReceipt(String state, String digest) {} }")))
    cases.append(("alternate_registry_dispatch", (
        "EXECUTABLE_OPERATION_DEFINITION_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "var executable = OperationDefinition.V1.ALL.stream()\n"
            "                    .filter(definition -> definition.capabilities()\n"
            "                            .contains(request.definitionId()))\n"
            "                    .findFirst().orElseThrow();\n"
            "            executable.dispatch(request);\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("throwable_toString_failure_inference", (
        "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "try { inspectFailureSource(); } catch (Throwable failure) {\n"
            "                String inferred = failure.toString();\n"
            "                if (inferred.contains(\"missing\")) { throw new RuntimeException(); }\n"
            "            }\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("findNewest_mutable_latest_fallback", (
        "MUTABLE_LATEST_FALLBACK_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "findNewestTimelineRevision();\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("invalid_unicode_escape_fails_closed", ("UNCLASSIFIED",), with_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/application/"
        "InvalidUnicodeEscape.java",
        "package com.example.platform.operation.application; "
        "final class InvalidUnicodeEscape { \\u12G4 }")))
    cases.append(("workflow_operation_request_structural_peer", (
        "NEW_OPERATION_REQUEST_PEER_TYPE_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/"
            "WorkflowOperationRequest.java",
            "package com.example.platform.workflow; public final class "
            "WorkflowOperationRequest { Object definitionId; Object version; "
            "Object target; Object parameters; String baseRevisionId; "
            "String baseContentHash; }")))
    cases.append(("compound_request_actor_identifier", (
        "REQUEST_CONTROLLED_ACTOR_AUTHORITY_COUNT",), replace_once(
            sources, "operation/operation/OperationRequest.java",
            "String baseContentHash,\n        String requestMetadata",
            "String baseContentHash,\n        String effectiveActorId,\n"
            "        String requestMetadata")))
    cases.append(("base_hash_null_and_blank_bug", (
        "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT",), replace_once(
            sources, "operation/operation/OperationRequest.java",
            "if (baseContentHash == null || baseContentHash.isBlank()) {",
            "if (baseContentHash == null && baseContentHash.isBlank()) {")))
    cases.append(("id_version_and_bug", (
        "UNSUPPORTED_OPERATION_FAIL_CLOSED_MISSING_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "if (!OperationDefinition.V1.ADD_MEDIA_CLIP.version().equals(request.version())) {",
            "if (OperationDefinition.V1.ADD_MEDIA_CLIP.version().equals(request.version())) {")))
    cases.append(("map_definition_dispatch", (
        "EXECUTABLE_OPERATION_DEFINITION_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "Map<String, Runnable> routes = Map.of();\n"
            "            routes.get(request.definitionId().value()).run();\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("constant_true_authorization_binding", (
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "AuthorizationDecision boundDecision = securityDecision.allowed()",
            "AuthorizationDecision boundDecision = true")))
    cases.append(("subtype_exception_toString", (
        "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT",), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "try { inspectFailureSource(); } catch (IllegalStateException problem) {\n"
            "                String inferred = problem.toString();\n"
            "                if (inferred.contains(\"missing\")) { "
            "throw new RuntimeException(); }\n"
            "            }\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("descending_sort_findFirst_latest", (
        "MUTABLE_LATEST_FALLBACK_COUNT",), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "var securityDecision = authorizationPort.decide(new AuthorizationRequest(",
            "List<TimelineRevision> candidates = List.of(\n"
            "                revisionSaveService.findById(\n"
            "                        tenantId, prepared.plan().baseRevisionId()));\n"
            "        candidates.stream()\n"
            "                .sorted(java.util.Comparator\n"
            "                        .comparing(TimelineRevision::revisionId)\n"
            "                        .reversed())\n"
            "                .findFirst();\n\n"
            "        var securityDecision = authorizationPort.decide(new AuthorizationRequest(")))

    # V6 hostile-review shapes are independently reintroduced against the
    # frozen source map. Hash attestation is mandatory for every shape; the
    # existing semantic law remains a defense-in-depth expectation where the
    # mutation has an existing semantic classification.
    cases.append(("v6_canonical_actor_authority_field", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",), replace_once(
            sources, "shared/authorization/CanonicalActor.java",
            "Set<String> roles,\n        String authSource,\n        String accountId)",
            "Set<String> roles,\n        boolean platformAdmin,\n        String authSource,\n        String accountId)")))
    cases.append(("v6_aliased_map_definition_dispatch", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "EXECUTABLE_OPERATION_DEFINITION_COUNT"), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "Map<String, Runnable> dispatchers = Map.of();\n"
            "            String dispatchKey = request.definitionId().value();\n"
            "            Runnable selected = dispatchers.get(dispatchKey);\n"
            "            selected.run();\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("v6_security_decision_reassignment", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT"), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "AuthorizationDecision boundDecision = securityDecision.allowed()",
            "securityDecision = securityDecision.allowed() ? securityDecision : securityDecision;\n"
            "        AuthorizationDecision boundDecision = securityDecision.allowed()")))
    cases.append(("v6_symmetric_exception_string_comparison", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT"), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "mediaClipService.invoke(request, context).result()",
            "try { inspectFailureSource(); } catch (IllegalStateException problem) {\n"
            "                if (\"missing\".equals(problem.toString())) { "
            "throw new RuntimeException(); }\n"
            "            }\n"
            "            mediaClipService.invoke(request, context).result()")))
    cases.append(("v6_split_descending_sort_get_zero", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "MUTABLE_LATEST_FALLBACK_COUNT"), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "var securityDecision = authorizationPort.decide(new AuthorizationRequest(",
            "List<TimelineRevision> candidates = List.of(\n"
            "                revisionSaveService.findById(\n"
            "                        tenantId, prepared.plan().baseRevisionId()));\n"
            "        java.util.Comparator<TimelineRevision> descendingRevision =\n"
            "                java.util.Comparator.comparing(TimelineRevision::revisionId)\n"
            "                        .reversed();\n"
            "        candidates.sort(descendingRevision);\n"
            "        TimelineRevision inferredHead = candidates.get(0);\n\n"
            "        var securityDecision = authorizationPort.decide(new AuthorizationRequest(")))
    cases.append(("v6_null_and_blank_base_hash", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "MISSING_EXACT_BASE_CONTENT_HASH_FAILS_CLOSED_MISSING_COUNT"), replace_once(
            sources, "operation/operation/OperationRequest.java",
            "if (baseContentHash == null || baseContentHash.isBlank()) {",
            "if (baseContentHash == null && baseContentHash.isBlank()) {")))
    cases.append(("v6_definition_id_and_version", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "UNSUPPORTED_OPERATION_FAIL_CLOSED_MISSING_COUNT"), replace_once(
            sources, "CanonicalOperationInvocationService.java",
            "if (!OperationDefinition.V1.ADD_MEDIA_CLIP.version().equals(request.version())) {",
            "if (OperationDefinition.V1.ADD_MEDIA_CLIP.version().equals(request.version())) {")))
    cases.append(("v6_constant_true_authorization", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",
        "OPERATION_INVOCATION_PIPELINE_ORDER_VIOLATION_COUNT"), replace_once(
            sources, "TimelineMediaClipOperationService.java",
            "AuthorizationDecision boundDecision = securityDecision.allowed()",
            "AuthorizationDecision boundDecision = true")))

    cases.append(("workflow_call_receipt_structural_result", (
        "ALTERNATE_PEER_INVOCATION_RESULT_AUTHORITY_ESCAPE_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/WorkflowCallReceipt.java",
            "package com.example.platform.workflow; public record WorkflowCallReceipt("
            "String definitionId, String definitionVersion, String planDigest, "
            "String revisionId, String status) {}")))
    cases.append(("workflow_call_denial_structural_failure", (
        "ALTERNATE_PEER_INVOCATION_FAILURE_AUTHORITY_ESCAPE_COUNT",), with_source(
            sources,
            "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/WorkflowCallDenial.java",
            "package com.example.platform.workflow; public record WorkflowCallDenial("
            "String definitionId, String version, String failureCode, "
            "String explanation, long backoffMillis) {}")))

    # V7 candidate-boundary controls: these preexisting transitive authorities
    # are intentionally outside the authorized H8 change universe. Their
    # contents need not be hashed to make changing them fail closed.
    scope_law = ("H8_CHANGED_PATH_SCOPE_VIOLATION_COUNT",)
    cases.append(("changed_parameter_digest", scope_law, append_to_existing_source(
        sources,
        "modules/editing/operation-module/src/main/java/com/example/platform/operation/operation/ParameterDigest.java",
        "\n// hostile changed-path control\n")))
    cases.append(("changed_rbac_authorization_decision_port", scope_law,
                  append_to_existing_source(
                      sources,
                      "modules/access/identity-access-module/src/main/java/com/example/platform/identity/app/"
                      "RbacAuthorizationDecisionPort.java",
                      "\n// hostile changed-path control\n")))
    cases.append(("changed_default_timeline_revision_persistence", scope_law,
                  append_to_existing_source(
                      sources,
                      "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/"
                      "DefaultTimelineRevisionPersistence.java",
                      "\n// hostile changed-path control\n")))
    cases.append(("changed_timeline_revision_semantic_context_json_codec", scope_law,
                  append_to_existing_source(
                      sources,
                      "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/version/"
                      "TimelineRevisionSemanticContextJsonCodec.java",
                      "\n// hostile changed-path control\n")))
    cases.append(("new_primary_permit_all_decision_port", scope_law, with_source(
        sources,
        "modules/access/identity-access-module/src/main/java/com/example/platform/identity/app/"
        "PermitAllDecisionPort.java",
        "package com.example.platform.identity.app; "
        "import com.example.platform.shared.authorization.AuthorizationDecision; "
        "import com.example.platform.identity.api.authorization.AuthorizationDecisionPort; "
        "import com.example.platform.shared.authorization.AuthorizationRequest; "
        "import org.springframework.context.annotation.Primary; "
        "@Primary final class PermitAllDecisionPort implements AuthorizationDecisionPort { "
        "public AuthorizationDecision decide(AuthorizationRequest request) { "
        "return AuthorizationDecision.allow(\"permit-all\"); } }")))
    cases.append(("changed_unrelated_production_source", scope_law,
                  append_to_existing_source(
                      sources,
                      "foundation/shared-kernel/src/main/java/com/example/platform/shared/web/TenantContext.java",
                      "\n// hostile changed-path control\n")))

    passing_controls: list[tuple[str, dict[str, str]]] = []
    passing_controls.append(("workflow_unrelated_operation_request_dto", with_source(
        sources,
        "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/OperationRequest.java",
        "package com.example.platform.workflow; "
        "public record OperationRequest(String displayLabel) {}")))
    passing_controls.append(("workflow_unrelated_process_receipt_dto", with_source(
        sources,
        "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/WorkflowProcessReceipt.java",
        "package com.example.platform.workflow; public record WorkflowProcessReceipt("
        "String definitionId, String version, String processDigest, String status) {}")))
    passing_controls.append(("workflow_unrelated_process_denial_dto", with_source(
        sources,
        "modules/execution/workflow-module/src/main/java/com/example/platform/workflow/WorkflowProcessDenial.java",
        "package com.example.platform.workflow; public record WorkflowProcessDenial("
        "String processId, String code, String message, boolean retryable) {}")))
    passing_controls.append(("unrelated_unchanged_source_absent_from_changed_paths", with_source(
        sources,
        "catalog-module/src/main/java/com/example/platform/catalog/UnchangedCatalogProjection.java",
        "package com.example.platform.catalog; "
        "final class UnchangedCatalogProjection { String displayLabel; }")))

    cases.append(("revision_pin_must_use_caller_transaction", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",), replace_once(
            sources, "artifact/app/ArtifactPinService.java",
            "pinRepository.insertTx(tx,", "pinRepository.insertTx(null,")))

    cases.append(("source_preflight_stream_cannot_substitute_for_artifact", (
        "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT",), replace_once(
            sources, "operation/application/TimelineSourcePreflight.java",
            "new ArtifactId(clip.getArtifactId())", "new ArtifactId(clip.getMediaStreamId())")))

    old_failures = 0
    new_failures = 0
    for index, (name, laws, mutated) in enumerate(cases):
        result = evaluate(
            mutated,
            changed_paths=changed_paths | mutated_source_paths(sources, mutated))
        detected = all(
            result.counts[law] != (1 if law in ONE_LAWS else 0)
            for law in laws)
        print(f"H8_MUTATION {name}={'PASS' if detected else 'FAIL'} {'/'.join(laws)}")
        if index < old_case_count:
            old_failures += int(not detected)
        else:
            new_failures += int(not detected)
    for name, control_sources in passing_controls:
        # These controls model preexisting, unchanged source: source presence
        # alone is not a candidate change and must not be over-banned.
        result = evaluate(control_sources, changed_paths=changed_paths)
        detected = result.passed
        print(f"H8_MUTATION {name}={'PASS' if detected else 'FAIL'} BASELINE_PASS")
        new_failures += int(not detected)

    lifecycle_total, lifecycle_failures = run_scope_lifecycle_controls(
        root, sources, changed_paths)
    new_failures += lifecycle_failures

    governed_hash_failures = 0
    for index, path in enumerate(sorted(GOVERNED_RUNTIME_SOURCE_SHA256), start=1):
        mutated = dict(sources)
        mutated[path] = mutated.get(path, "") + "\n// governed-runtime-hash-mutation\n"
        mismatch_count, _ = governed_runtime_hash_mismatches(mutated)
        detected = mismatch_count == 1
        print("H8_MUTATION governed_runtime_source_hash_"
              f"{index:03d}={'PASS' if detected else 'FAIL'} "
              "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT")
        governed_hash_failures += int(not detected)
    all_governed_hashes_detected = governed_hash_failures == 0
    print("H8_MUTATION governed_runtime_source_hash_all_files="
          f"{'PASS' if all_governed_hashes_detected else 'FAIL'} "
          "H8_GOVERNED_RUNTIME_SOURCE_HASH_MISMATCH_COUNT")
    new_failures += governed_hash_failures
    removed_rule_order = tuple(
        law for law in LAW_ORDER if law != "RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT")
    mutation_counts = dict(baseline.counts)
    mutation_counts["RAW_STRING_INVOCATION_FAILURE_INFERENCE_COUNT"] = 1
    remaining_laws_would_miss_mutation = all(
        mutation_counts[law] == (1 if law in ONE_LAWS else 0)
        for law in removed_rule_order)
    runtime_validation_detected = (
        remaining_laws_would_miss_mutation
        and bool(law_definition_errors(removed_rule_order))
        and not evaluation_passes(mutation_counts, removed_rule_order))
    print("H8_MUTATION guard_rule_removed_runtime_validation="
          f"{'PASS' if runtime_validation_detected else 'FAIL'} LAW_DEFINITION_VALIDATION")
    old_failures += int(not runtime_validation_detected)
    failures = old_failures + new_failures
    mutation_matrix_total = (
        len(cases) + len(passing_controls)
        + len(GOVERNED_RUNTIME_SOURCE_SHA256) + lifecycle_total + 2)
    print(f"OLD_H8_MUTATION_REGRESSION_COUNT={old_failures}")
    print(f"NEW_H8_HOSTILE_MUTATION_FAILURES={new_failures}")
    print(f"H8_MUTATION_MATRIX_TOTAL={mutation_matrix_total}")
    print(f"H8_MUTATION_MATRIX_FAILURES={failures}")
    return failures == 0


def print_evaluation(result: Evaluation) -> None:
    for name in LAW_ORDER:
        print(f"{name}={result.counts.get(name, -1)}")
    for detail in result.details:
        print(f"H8_GUARD_DETAIL={detail}", file=sys.stderr)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    root = args.root.resolve()
    sources, errors, changed_paths, current_head_descendant = sources_at(root)
    print(f"H8_SCOPE_ATTESTATION_BASE_SHA={H8_PRE_CANONICAL_BASE_SHA}")
    print(f"H8_SCOPE_ATTESTATION_ACCEPTED_SHA={H8_ACCEPTED_CANONICAL_SHA}")
    print("H8_SCOPE_ATTESTATION_CURRENT_HEAD_DESCENDANT="
          f"{'PASS' if current_head_descendant else 'FAIL'}")
    print(f"H8_HISTORICAL_CHANGED_PATH_COUNT={len(changed_paths)}")
    result = evaluate(sources, errors, changed_paths)
    print_evaluation(result)
    self_test_passed = True
    if args.self_test:
        try:
            self_test_passed = run_self_test(root, sources, changed_paths)
        except (RuntimeError, ValueError) as failure:
            print("H8_MUTATION_MATRIX_TOTAL=0")
            print("H8_MUTATION_MATRIX_FAILURES=1")
            print(f"H8_SELF_TEST_ERROR={failure}", file=sys.stderr)
            self_test_passed = False
    if result.passed and self_test_passed:
        print("H8_OPERATION_INVOCATION_BOUNDARY_GUARD=PASS")
        return 0
    print("H8_OPERATION_INVOCATION_BOUNDARY_GUARD=FAIL", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
