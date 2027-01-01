package com.example.platform.operation.application;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.timeline.api.composition.TimelineSourceValidation;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.operation.invocation.OperationInvocationContext;
import com.example.platform.operation.invocation.OperationInvocationException;
import com.example.platform.operation.invocation.OperationInvocationFailureCode;
import com.example.platform.operation.invocation.OperationInvocationPort;
import com.example.platform.operation.invocation.OperationInvocationResult;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.operation.operation.OperationDefinitionId;
import com.example.platform.operation.operation.OperationDefinitionVersion;
import com.example.platform.operation.operation.OperationParameters;
import com.example.platform.operation.operation.OperationRequest;
import com.example.platform.operation.operation.OperationTargetRequest;
import com.example.platform.operation.plan.ApplyResult;
import com.example.platform.operation.application.OperationPlanApplyService;
import com.example.platform.render.testsupport.TestSourceBindings;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.app.InternalTimelineValidationService;
import com.example.platform.timeline.api.revision.TimelineMutationContext;
import com.example.platform.timeline.app.TimelineRevisionSaveService;
import com.example.platform.timeline.canonical.TimelineClipId;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.revisioncommand.RevisionRef;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.effect.EffectSemanticContractVersion;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotId;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotReference;
import com.example.platform.timeline.semantics.effect.TimelineRevisionEffectSemanticCommitment;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.version.TimelineRevision;
import com.example.platform.timeline.version.TimelineRevisionSemanticContext;
import java.time.Instant;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CanonicalOperationInvocationServiceTest {
    private static final ArtifactSourceFactsQuery NO_GEOMETRY =
            (tenant, project, id, digest) -> java.util.Optional.empty();

    private static final String TENANT = "tenant-A";
    private static final String PROJECT = "timeline-T";
    private static final String BASE_REVISION = "revision-R0";
    private static final TimelineContentDigester DIGESTER = new TimelineContentDigester();

    @Test
    void preflightUsesCanonicalOwnerWithoutApplyingAnEffect() {
        var owner=mock(TimelineMediaClipOperationService.class);
        var service=new CanonicalOperationInvocationService(owner, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        var request=validRequest("base-hash");var context=context(TENANT);
        service.validate(request,context,PROJECT);
        verify(owner).validateInvocation(request,context);
        verifyNoMoreInteractions(owner);
        assertThrows(OperationInvocationException.class,()->service.validate(request,context,"foreign-project"));
    }

    @Test
    void trimPreflightAndInvocationUseTheSameDefinitionAndTypedParameters() {
        var owner = mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(owner, mock(TextOperationService.class),
                mock(AlignmentOperationService.class));
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new com.example.platform.timeline.semantics.selection.SelectionSpec.ExplicitObjectSelection(
                        List.of(TimelineClipId.of("clip"))),
                com.example.platform.timeline.semantics.selection.SelectionSpec.ExpansionPolicy.EXACT);
        var context = context(TENANT);
        var trim = OperationDefinition.V1.TRIM;
        var parameters = new OperationParameters.TrimParameters(
                OperationParameters.TrimParameters.TrimEdge.END, MediaTime.ofRational(1, 2));
        var request = new OperationRequest(trim.definitionId(), trim.version(), target, parameters,
                BASE_REVISION, "hash", null);
        service.validate(request, context, PROJECT);
        verify(owner).validateInvocation(request, context);
        when(owner.invoke(request, context)).thenReturn(new TimelineMediaClipOperationService.InvocationOutcome(
                ApplyResult.applied("plan", context.invocationId(), BASE_REVISION, "next", "digest", BASE_REVISION, "main")));
        assertInstanceOf(OperationInvocationResult.Applied.class, service.invoke(request, context));
        verify(owner).invoke(request, context);
        for (var rejected : List.of(
                new OperationRequest(trim.definitionId(), trim.version(), target,
                        new OperationParameters.NoParameters(), BASE_REVISION, "hash", null),
                new OperationRequest(trim.definitionId(), OperationDefinitionVersion.of(2, 0), target,
                        parameters, BASE_REVISION, "hash", null))) {
            assertEquals(OperationInvocationFailureCode.UNSUPPORTED_OPERATION, assertThrows(
                    OperationInvocationException.class, () -> service.validate(rejected, context, PROJECT)).code());
            assertEquals(OperationInvocationFailureCode.INVALID_PARAMETER, assertThrows(
                    OperationInvocationException.class, () -> service.invoke(rejected, context)).code());
        }
        verifyNoMoreInteractions(owner);
    }

    @Test
    void unsupportedDefinitionFailsBeforeAnyOperationMechanics() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        OperationRequest request = new OperationRequest(
                OperationDefinition.V1.SET_TEMPORAL_RATE.definitionId(),
                OperationDefinition.V1.SET_TEMPORAL_RATE.version(),
                new OperationTargetRequest.TimelineTargetRequest("timeline-T"),
                new OperationParameters.SetTemporalRateParameters(
                        new com.example.platform.timeline.semantics.clip.MediaClip.Rational(1, 1)),
                "revision-R0", "base-hash", null);

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(request, context("tenant-A")));

        assertEquals(OperationInvocationFailureCode.UNSUPPORTED_OPERATION, failure.code());
        assertEquals("unsupported-operation", failure.diagnostics().get("failure"));
        verifyNoInteractions(mediaClipService);
    }

    @Test
    void unknownDefinitionAndVersionFailBeforeAnyOperationMechanics() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        OperationRequest request = new OperationRequest(
                OperationDefinitionId.of("timeline.unknown"),
                OperationDefinitionVersion.of(99, 7),
                new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                new OperationParameters.NoParameters(),
                BASE_REVISION, "base-hash", null);

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(request, context(TENANT)));

        assertEquals(OperationInvocationFailureCode.UNSUPPORTED_OPERATION, failure.code());
        verifyNoInteractions(mediaClipService);
    }

    @Test
    void supportedDefinitionWithInvalidTargetFailsBeforeAnyOperationMechanics() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        OperationRequest request = new OperationRequest(
                OperationDefinition.V1.ADD_MEDIA_CLIP.definitionId(),
                OperationDefinition.V1.ADD_MEDIA_CLIP.version(),
                new OperationTargetRequest.SyncTargetRequest("sync-1"),
                new OperationParameters.NoParameters(),
                "revision-R0", "base-hash", null);

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(request, context("tenant-A")));

        assertEquals(OperationInvocationFailureCode.INVALID_SCOPE, failure.code());
        verifyNoInteractions(mediaClipService);
    }

    @Test
    void supportedDefinitionWithInvalidParametersFailsBeforeAnyOperationMechanics() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        OperationRequest request = new OperationRequest(
                OperationDefinition.V1.ADD_MEDIA_CLIP.definitionId(),
                OperationDefinition.V1.ADD_MEDIA_CLIP.version(),
                new OperationTargetRequest.TimelineTargetRequest("timeline-T"),
                new OperationParameters.NoParameters(),
                "revision-R0", "base-hash", null);

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(request, context("tenant-A")));

        assertEquals(OperationInvocationFailureCode.INVALID_PARAMETER, failure.code());
        verifyNoInteractions(mediaClipService);
    }

    @Test
    void validRequestRunsCanonicalH7PipelineAndPreservesExactBindings() {
        TimelineDocument base = baseTimeline();
        String baseHash = DIGESTER.digest(base);
        CanonicalActor actor = actor("editor-1", TENANT);
        TimelineRevisionSaveService writer = mock(TimelineRevisionSaveService.class);
        when(writer.findById(TENANT, BASE_REVISION))
                .thenReturn(revision(BASE_REVISION, null, base, "base-author"));
        when(writer.findPayloadDocument(TENANT, BASE_REVISION)).thenReturn(Optional.of(base));
        when(writer.saveRevisionForCommand(
                any(TimelineMutationContext.class),
                eq(RevisionRef.main(TENANT, PROJECT)), eq(BASE_REVISION),
                any(TimelineDocument.class),
                any(TimelineRevisionCommands.RevisionWriteCommand.class)))
                .thenAnswer(invocation -> {
                    TimelineDocument candidate = invocation.getArgument(3, TimelineDocument.class);
                    return new TimelineRevisionCommands.RevisionWriteResult(
                            "revision-R1", BASE_REVISION, DIGESTER.digest(candidate), false);
                });
        TimelineSourceValidation sources = mock(TimelineSourceValidation.class);
        when(sources.validate(any(MediaStreamSourceBinding.class), eq(TENANT), eq(PROJECT),
                eq(TrackType.VIDEO)))
                .thenReturn(new TimelineSourceValidation.ValidationResult(true, List.of()));
        List<com.example.platform.shared.authorization.AuthorizationRequest> decisions =
                new ArrayList<>();
        AuthorizationDecisionPort authorization = authorizationRequest -> {
            decisions.add(authorizationRequest);
            assertEquals(actor, authorizationRequest.actor());
            assertEquals(TENANT, authorizationRequest.resource().tenantId());
            assertEquals(PROJECT, authorizationRequest.resource().projectId());
            if ("READ".equals(authorizationRequest.action().permissionKey())) {
                verify(writer, never()).findById(any(), any());
            }
            return com.example.platform.shared.authorization.AuthorizationDecision.allow("rbac-v1");
        };
        var h7Service = new TimelineMediaClipOperationService(
                writer, sources, new InternalTimelineValidationService(), authorization,
                new OperationPlanApplyService(writer, NO_GEOMETRY), NO_GEOMETRY);
        OperationInvocationPort port = new CanonicalOperationInvocationService(h7Service, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        OperationRequest request = validRequest(baseHash);
        OperationInvocationContext context = new OperationInvocationContext(
                actor, "invocation-apply-1",
                new OperationInvocationContext.Provenance("correlation-1", "workflow"));

        OperationInvocationResult.Applied result = assertInstanceOf(
                OperationInvocationResult.Applied.class, port.invoke(request, context));

        assertEquals(request.definitionId(), result.definitionId());
        assertEquals(request.version(), result.definitionVersion());
        assertEquals(BASE_REVISION, result.baseRevisionId());
        assertEquals("revision-R1", result.newRevisionId());
        assertEquals("invocation-apply-1", result.invocationId());
        assertEquals("correlation-1", result.correlationId());
        assertNotEquals(baseHash, result.resultContentHash());
        assertEquals(List.of("READ", "WRITE"), decisions.stream()
                .map(decision -> decision.action().permissionKey()).toList());
        assertEquals(result.planDigest(), decisions.get(1).context()
                .additionalReadOnlySignals().get("operationPlanDigest"));
        ArgumentCaptor<TimelineMutationContext> mutation =
                ArgumentCaptor.forClass(TimelineMutationContext.class);
        ArgumentCaptor<TimelineRevisionCommands.RevisionWriteCommand> command =
                ArgumentCaptor.forClass(TimelineRevisionCommands.RevisionWriteCommand.class);
        verify(writer).saveRevisionForCommand(
                mutation.capture(), eq(RevisionRef.main(TENANT, PROJECT)), eq(BASE_REVISION),
                any(TimelineDocument.class), command.capture());
        assertEquals(actor, mutation.getValue().actor());
        assertEquals("invocation-apply-1", command.getValue().commandId());
        assertEquals(result.planDigest(), command.getValue().planDigest());
        verify(writer).findById(TENANT, BASE_REVISION);
        verify(writer).findPayloadDocument(TENANT, BASE_REVISION);
        verify(sources).validate(any(MediaStreamSourceBinding.class), eq(TENANT), eq(PROJECT),
                eq(TrackType.VIDEO));
    }

    @Test
    void exactAspectInvokesTheExistingAuthoritativeWriterWithThePinnedBase() {
        var base = baseTimeline();
        var writer = mock(TimelineRevisionSaveService.class);
        when(writer.findById(TENANT, BASE_REVISION)).thenReturn(revision(BASE_REVISION, null, base, "author"));
        when(writer.findPayloadDocument(TENANT, BASE_REVISION)).thenReturn(Optional.of(base));
        when(writer.saveRevisionForCommand(any(), eq(RevisionRef.main(TENANT, PROJECT)), eq(BASE_REVISION), any(), any()))
                .thenAnswer(invocation -> {
                    TimelineDocument candidate = invocation.getArgument(3);
                    assertEquals(new com.example.platform.timeline.canonical.CompositionAspectRatio(13, 11),
                            candidate.getMetadata().effectiveCompositionAspectRatio());
                    return new TimelineRevisionCommands.RevisionWriteResult(
                            "revision-R1", BASE_REVISION, DIGESTER.digest(candidate), false);
                });
        AuthorizationDecisionPort authorization = request -> {
            assertEquals(TENANT, request.resource().tenantId());
            assertEquals(PROJECT, request.resource().projectId());
            return com.example.platform.shared.authorization.AuthorizationDecision.allow("rbac-v1");
        };
        var owner = new TimelineMediaClipOperationService(writer, mock(TimelineSourceValidation.class),
                new InternalTimelineValidationService(), authorization, new OperationPlanApplyService(writer, NO_GEOMETRY), NO_GEOMETRY);
        OperationInvocationPort port = new CanonicalOperationInvocationService(owner,
                mock(TextOperationService.class), mock(AlignmentOperationService.class));
        var definition = OperationDefinition.V3.SET_COMPOSITION_ASPECT;
        var request = new OperationRequest(definition.definitionId(), definition.version(),
                new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                new OperationParameters.CompositionAspectParameters(
                        new com.example.platform.timeline.canonical.CompositionAspectRatio(26, 22)),
                BASE_REVISION, DIGESTER.digest(base), null);
        assertEquals("revision-R1", assertInstanceOf(OperationInvocationResult.Applied.class,
                port.invoke(request, context(TENANT))).newRevisionId());
        var retired = new OperationRequest(definition.definitionId(), OperationDefinitionVersion.of(1, 0),
                request.target(), request.parameters(), BASE_REVISION, DIGESTER.digest(base), null);
        assertEquals(OperationInvocationFailureCode.INVALID_PARAMETER, assertThrows(OperationInvocationException.class,
                () -> port.invoke(retired, context(TENANT))).code());
        verify(writer, times(1)).saveRevisionForCommand(any(), any(), any(), any(), any());
    }

    @Test
    void noOpApplyOutcomeProjectsWithoutInventingAnotherExecutableOperation() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        OperationRequest request = validRequest("base-hash");
        OperationInvocationContext context = context(TENANT);
        ApplyResult noOp = ApplyResult.noOp(
                "plan-digest", context.invocationId(), BASE_REVISION,
                "unchanged-hash", OperationPlanApplyService.CURRENT_REVISION_REF);
        when(mediaClipService.invoke(request, context))
                .thenReturn(new TimelineMediaClipOperationService.InvocationOutcome(noOp));
        OperationInvocationPort port = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));

        OperationInvocationResult.NoOp result = assertInstanceOf(
                OperationInvocationResult.NoOp.class, port.invoke(request, context));

        assertEquals(request.definitionId(), result.definitionId());
        assertEquals(request.version(), result.definitionVersion());
        assertEquals("plan-digest", result.planDigest());
        assertEquals(BASE_REVISION, result.baseRevisionId());
        assertEquals("unchanged-hash", result.unchangedContentHash());
        assertEquals(context.invocationId(), result.invocationId());
        assertEquals(context.provenance().correlationId(), result.correlationId());
    }

    @Test
    void provenanceChangesOnlyEchoedCorrelationAndNeverCanonicalInputs() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        OperationRequest request = validRequest("base-hash");
        CanonicalActor actor = actor("editor-1", TENANT);
        OperationInvocationContext first = new OperationInvocationContext(
                actor, "same-invocation",
                new OperationInvocationContext.Provenance("correlation-A", "workflow-A"));
        OperationInvocationContext second = new OperationInvocationContext(
                actor, "same-invocation",
                new OperationInvocationContext.Provenance("correlation-B", "workflow-B"));
        ApplyResult applied = ApplyResult.applied(
                "same-plan", "same-invocation", BASE_REVISION, "revision-R1",
                "same-hash", BASE_REVISION, OperationPlanApplyService.CURRENT_REVISION_REF);
        when(mediaClipService.invoke(eq(request), any()))
                .thenReturn(new TimelineMediaClipOperationService.InvocationOutcome(applied));
        OperationInvocationPort port = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));

        OperationInvocationResult.Applied firstResult = assertInstanceOf(
                OperationInvocationResult.Applied.class, port.invoke(request, first));
        OperationInvocationResult.Applied secondResult = assertInstanceOf(
                OperationInvocationResult.Applied.class, port.invoke(request, second));

        assertEquals(firstResult.planDigest(), secondResult.planDigest());
        assertEquals(firstResult.newRevisionId(), secondResult.newRevisionId());
        assertEquals(firstResult.resultContentHash(), secondResult.resultContentHash());
        assertEquals("correlation-A", firstResult.correlationId());
        assertEquals("correlation-B", secondResult.correlationId());
        ArgumentCaptor<OperationRequest> requests = ArgumentCaptor.forClass(OperationRequest.class);
        ArgumentCaptor<OperationInvocationContext> contexts =
                ArgumentCaptor.forClass(OperationInvocationContext.class);
        verify(mediaClipService, times(2)).invoke(requests.capture(), contexts.capture());
        assertSame(request, requests.getAllValues().get(0));
        assertSame(request, requests.getAllValues().get(1));
        assertEquals(actor, contexts.getAllValues().get(0).actor());
        assertEquals(actor, contexts.getAllValues().get(1).actor());
        assertEquals("same-invocation", contexts.getAllValues().get(0).invocationId());
        assertEquals("same-invocation", contexts.getAllValues().get(1).invocationId());
    }

    @Test
    void wrongTenantActorDeniedBeforeBaseHydration() {
        TimelineRevisionSaveService writer = mock(TimelineRevisionSaveService.class);
        TimelineSourceValidation sources = mock(TimelineSourceValidation.class);
        AuthorizationDecisionPort authorization = authorizationRequest ->
                com.example.platform.shared.authorization.AuthorizationDecision.deny(
                        "WRONG_TENANT", "rbac", "hidden");
        var h7Service = new TimelineMediaClipOperationService(
                writer, sources, new InternalTimelineValidationService(), authorization,
                new OperationPlanApplyService(writer, NO_GEOMETRY), NO_GEOMETRY);
        OperationInvocationPort port = new CanonicalOperationInvocationService(h7Service, mock(TextOperationService.class), mock(AlignmentOperationService.class));

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> port.invoke(validRequest("hidden-base-hash"), context("tenant-B")));

        assertEquals(OperationInvocationFailureCode.AUTHORIZATION_DENIED, failure.code());
        verifyNoInteractions(writer, sources);
    }

    @Test
    void missingInvocationContractFailsWithOneSafeStableDiagnostic() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(null, context(TENANT)));

        assertEquals(OperationInvocationFailureCode.INVALID_REQUEST, failure.code());
        assertEquals(java.util.Map.of("failure", "invalid-request"), failure.diagnostics());
        verifyNoInteractions(mediaClipService);
    }

    @Test
    void tenantlessActorFailsAsAuthorizationContextMismatchBeforeDelegation() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));
        OperationInvocationContext context = new OperationInvocationContext(
                CanonicalActor.user("editor-1", null, Set.of("EDITOR"), "test"),
                "invocation-1",
                new OperationInvocationContext.Provenance("correlation-1", "test"));

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(validRequest("base-hash"), context));

        assertEquals(
                OperationInvocationFailureCode.AUTHORIZATION_CONTEXT_MISMATCH,
                failure.code());
        verifyNoInteractions(mediaClipService);
    }

    @Test
    void unexpectedInfrastructureFailureIsSanitizedAsApplyFailure() {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        OperationRequest request = validRequest("base-hash");
        OperationInvocationContext context = context(TENANT);
        when(mediaClipService.invoke(request, context)).thenThrow(
                new RuntimeException("provider secret", new SQLException("jdbc secret")));
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(request, context));

        assertEquals(OperationInvocationFailureCode.APPLY_FAILURE, failure.code());
        assertEquals(java.util.Map.of("failure", "apply-failure"), failure.diagnostics());
        assertEquals(OperationInvocationFailureCode.APPLY_FAILURE.name(), failure.getMessage());
        assertEquals(null, failure.getCause());
    }

    @ParameterizedTest
    @CsvSource({
            "BASE_REVISION_NOT_FOUND,BASE_REVISION_NOT_FOUND,base-revision-not-found",
            "STALE_BASE_REVISION,STALE_BASE_REVISION,stale-base-revision",
            "SOURCE_REFERENCE_INVALID,SOURCE_REFERENCE_INVALID,source-reference-invalid",
            "CANDIDATE_INVALID,CANDIDATE_INVALID,candidate-invalid",
            "PLAN_CHANGED,PLAN_CHANGED,plan-changed",
            "AUTHORIZATION_DENIED,AUTHORIZATION_DENIED,authorization-denied",
            "AUTHORIZATION_CONTEXT_MISMATCH,AUTHORIZATION_CONTEXT_MISMATCH,authorization-context-mismatch",
            "IDEMPOTENCY_KEY_CONFLICT,IDEMPOTENCY_CONFLICT,idempotency-conflict",
            "TARGET_MISSING,TARGET_MISSING,target-missing",
            "PLACEMENT_CONFLICT,PLACEMENT_CONFLICT,placement-conflict",
            "CANONICAL_INVARIANT_VIOLATION,CANONICAL_INVARIANT_VIOLATION,canonical-invariant-violation",
            "PERSISTENCE_FAILURE,PERSISTENCE_FAILURE,persistence-failure",
            "APPLY_UNKNOWN_FAILURE,APPLY_FAILURE,apply-failure"
    })
    void mapsH7FailuresToOneSafeInvocationException(
            TimelineOperationException.Code internalCode,
            OperationInvocationFailureCode publicCode,
            String stableLabel) {
        TimelineMediaClipOperationService mediaClipService =
                mock(TimelineMediaClipOperationService.class);
        OperationRequest request = validRequest("base-hash");
        OperationInvocationContext context = context(TENANT);
        when(mediaClipService.invoke(request, context))
                .thenThrow(new TimelineOperationException(
                        internalCode, List.of("secret provider or SQL detail")));
        var service = new CanonicalOperationInvocationService(mediaClipService, mock(TextOperationService.class), mock(AlignmentOperationService.class));

        OperationInvocationException failure = assertThrows(
                OperationInvocationException.class,
                () -> service.invoke(request, context));

        assertEquals(publicCode, failure.code());
        assertEquals(java.util.Map.of("failure", stableLabel), failure.diagnostics());
        assertEquals(publicCode.name(), failure.getMessage());
        assertEquals(0, failure.getStackTrace().length);
    }

    private static OperationInvocationContext context(String tenantId) {
        return new OperationInvocationContext(
                actor("editor-1", tenantId),
                "invocation-1",
                new OperationInvocationContext.Provenance("correlation-1", "test"));
    }

    private static CanonicalActor actor(String actorId, String tenantId) {
        return CanonicalActor.user(actorId, tenantId, Set.of("EDITOR"), "test");
    }

    private static OperationRequest validRequest(String baseHash) {
        MediaClip.TimeRange sourceRange = new MediaClip.TimeRange(
                MediaTime.ofRational(10, 1), MediaTime.ofRational(20, 1));
        MediaClip.TimeRange placement = new MediaClip.TimeRange(
                MediaTime.ZERO, MediaTime.ofRational(10, 1));
        var parameters = new OperationParameters.AddMediaClipParameters(
                "video-1", TimelineClipId.of("clip-S-10-20"),
                TestSourceBindings.of(
                        "stream-S-video", "artifact-S-v1", sourceRange),
                placement,
                ConstantRateTemporalMapping.of(1, 1, PlaybackDirection.FORWARD));
        return new OperationRequest(
                OperationDefinition.V1.ADD_MEDIA_CLIP.definitionId(),
                OperationDefinition.V1.ADD_MEDIA_CLIP.version(),
                new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                parameters, BASE_REVISION, baseHash, null);
    }

    private static TimelineDocument baseTimeline() {
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("video-1", "main", TrackType.VIDEO, List.of())),
                TimelineMetadata.empty());
    }

    private static TimelineRevision revision(
            String revisionId, String parent, TimelineDocument document, String author) {
        String timelineDigest = DIGESTER.digest(document);
        var effectRef = new EffectSemanticSnapshotReference(
                EffectSemanticSnapshotId.of("effect-" + revisionId), "empty-effect-digest",
                EffectSemanticContractVersion.current());
        String fullDigest = TimelineRevisionEffectSemanticCommitment
                .revisionEffectSemanticDigest(timelineDigest, effectRef);
        var semanticContext = new TimelineRevisionSemanticContext(
                timelineDigest, effectRef, fullDigest,
                TimelineRevisionSemanticContext.REVISION_SEMANTICS_V1);
        return new TimelineRevision(
                revisionId, PROJECT, parent, TimelineDocument.CURRENT_SCHEMA_VERSION,
                document, fullDigest, Instant.EPOCH, author, semanticContext);
    }
}
