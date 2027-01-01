package com.example.platform.web.artifact;

import com.example.platform.artifact.contract.*;
import com.example.platform.artifact.domain.*;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.app.ArtifactSourceCatalog;
import com.example.platform.entitlement.api.commercial.*;
import com.example.platform.entitlement.app.QuotaUsageAuthority;
import com.example.platform.entitlement.app.QuotaPolicyService;
import com.example.platform.entitlement.domain.QuotaUsageCommand;
import com.example.platform.entitlement.domain.QuotaOperationKind;
import com.example.platform.identity.api.project.ProjectScopeQueries;
import com.example.platform.shared.digest.CanonicalCommandFingerprint;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.storage.api.*;
import com.example.platform.security.TimelineProjectAuthorizationService;
import java.io.IOException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Authenticated source upload; Storage and Artifact retain their own issuance authorities. */
@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/source-media")
public class SourceMediaUploadController {
    private static final long MAX_BYTES = 64L * 1024 * 1024;
    private final TimelineProjectAuthorizationService authorization;
    private final ProjectReadQuery projects;
    private final ProjectScopeQueries scopes;
    private final CommercialAdmissionPort commercial;
    private final QuotaUsageAuthority quota;
    private final QuotaPolicyService quotaPolicies;
    private final StorageSourceUploadPort storage;
    private final ArtifactUploadAdmissionPort artifacts;
    private final ArtifactSourceFactsQuery sourceFacts;
    private final ArtifactSourceCatalog sourceCatalog;
    private final TransactionTemplate transaction;
    private final com.example.platform.creative.CameraLibrary cameras;

    public SourceMediaUploadController(TimelineProjectAuthorizationService authorization,
            ProjectReadQuery projects, ProjectScopeQueries scopes,
            CommercialAdmissionPort commercial, QuotaUsageAuthority quota,
            QuotaPolicyService quotaPolicies, StorageSourceUploadPort storage,
            ArtifactUploadAdmissionPort artifacts, ArtifactSourceFactsQuery sourceFacts,
            ArtifactSourceCatalog sourceCatalog, PlatformTransactionManager transactionManager, com.example.platform.creative.CameraLibrary cameras) {
        this.cameras=cameras;
        this.authorization = authorization;
        this.projects = projects;
        this.scopes = scopes;
        this.commercial = commercial;
        this.quota = quota;
        this.quotaPolicies = quotaPolicies;
        this.storage = storage;
        this.artifacts = artifacts;
        this.sourceFacts = sourceFacts;
        this.sourceCatalog = sourceCatalog;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @PostMapping(consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    public UploadResult upload(@PathVariable String tenantId, @PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestPart("file") MultipartFile file,
            @RequestPart(value = "shotRendition", required = false) ShotRendition rendition,
            @RequestPart(value = "previous", required = false) ArtifactSourceCatalog.SourcePredecessor previous) throws IOException {
        if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bounded Idempotency-Key required");
        }
        var actor = authorization.requireWrite(tenantId, projectId);
        var project = projects.getProject(tenantId, projectId);
        if (!tenantId.equals(project.tenantId()) || !projectId.equals(project.id())
                || project.workspaceId() == null || project.workspaceId().isBlank()
                || !"ACTIVE".equals(project.status())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "project scope unavailable");
        }
        if (previous != null) authorization.requireRead(tenantId, projectId);
        requirePrevious(tenantId, projectId, previous);
        if (file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "source must contain at most 64 MiB");
        }
        // Reject malformed client metadata before quota, storage, or Artifact side effects.
        displayName(file.getOriginalFilename(), "pending");
        String mime = file.getContentType();
        final ArtifactOutputFormat format;
        try {
            format = ArtifactOutputFormat.require(mime);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported source MIME");
        }
        if (format.mediaType() != ArtifactMediaType.VIDEO && format.mediaType() != ArtifactMediaType.AUDIO
                && format != ArtifactOutputFormat.JPEG) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "timed video, audio or a supported JPEG required");
        }
        if (rendition != null && format.mediaType() != ArtifactMediaType.VIDEO) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Shot renditions require timed video");
        }
        if(rendition!=null && rendition.cameraSource()!=null) {
            var ref=rendition.cameraSource();
            var manifest=cameras.manifest(tenantId,projectId,ref.motionVersion());
            if(!manifest.manifestDigest().equals(ref.manifestDigest()) || !manifest.motion().shotId().equals(ref.shotId())
                    || !manifest.motion().duration().equals(ref.duration()))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Rendition camera manifest does not match its pinned motion");
        }
        try (var signature = file.getInputStream()) {
            format.validate(signature, file.getSize());
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "source bytes do not match MIME");
        }
        Instant now = Instant.now();
        YearMonth month = YearMonth.from(now.atZone(ZoneOffset.UTC));
        String operationKey = "source-upload:" + projectId + ":" + idempotencyKey;
        // Keep durable issuance and quota identities intact. Only trace_id is limited to 128.
        String trace = operationKey.length() <= 128 ? operationKey
                : CanonicalCommandFingerprint.builder("source-upload.trace.v1")
                        .required("key", operationKey).sha256Hex();
        var admissionRequest = new CommercialAdmissionRequest(
                PrincipalRef.tenantScoped(tenantId, PrincipalType.ORGANIZATION, tenantId),
                "artifact.source.upload", "artifact.source.upload", "artifact.source.upload",
                file.getSize(), month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant(),
                month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant(), trace, now);
        transaction.executeWithoutResult(status -> requireAdmission(admissionRequest, operationKey));
        var owner = new StorageOwnershipScope(tenantId, projectId);
        var receiptKey = new IssuanceIdempotencyKey(operationKey);
        StorageOutputPort.WrittenOutput written;
        try (var content = file.getInputStream()) {
            written = storage.writeSource(owner, receiptKey, content, file.getSize(), mime);
        }
        var issuance = written.issuance();
        var placement = issuance.placement();
        var preflight = new ArtifactUploadAdmission(
                ArtifactUploadAdmission.CURRENT_CONTRACT_VERSION,
                new ArtifactScope(tenantId, project.workspaceId(), projectId),
                new ArtifactStorageReference(issuance.objectId(), placement.replicaId(),
                        placement.location().providerId(), issuance.receipt().receiptId(), receiptKey.value()),
                placement.committedDigest(), placement.committedLength(),
                new ArtifactTechnicalMetadata(ArtifactKind.SOURCE_MEDIA, format.mediaType(),
                        Map.of("mimeType", mime)),
                new ArtifactAuditFacts(actor.actorId(), trace, now),
                new ArtifactLifecycleFacts(ArtifactState.AVAILABLE, now),
                new ArtifactLineageFacts(List.of(), "source-upload", 1),
                idempotencyKey, "pending-quota");
        final ArtifactUploadAdmissionPort.PreparedSource prepared;
        try {
            prepared = artifacts.prepare(preflight);
        } catch (IllegalArgumentException invalid) {
            if (format != ArtifactOutputFormat.JPEG) throw invalid;
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "JPEG must be a supported single still frame");
        }
        var result = transaction.execute(status -> {
            // A long upload can outlive a membership, mapping or predecessor change.
            var locked = scopes.resolveForAcceptance(tenantId, projectId);
            if (!tenantId.equals(locked.tenantId()) || !projectId.equals(locked.projectId())
                    || !project.workspaceId().equals(locked.workspaceId())
                    || !actor.equals(authorization.requireWrite(tenantId, projectId))
                    || !actor.equals(authorization.requireRead(tenantId, projectId))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "upload scope changed");
            }
            requirePrevious(tenantId, projectId, previous);
            var quotaResult = quota.execute(requireAdmission(admissionRequest, operationKey));
            if (!quotaResult.applied()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "source upload quota exceeded");
            }
            var admission = new ArtifactUploadAdmission(preflight.contractVersion(), preflight.scope(),
                    preflight.storage(), preflight.digest(), preflight.sizeBytes(), preflight.technicalMetadata(),
                    preflight.audit(), preflight.lifecycle(), preflight.lineage(), preflight.idempotencyKey(),
                    quotaResult.operationId());
            var accepted = artifacts.admitPrepared(prepared, admission);
            String name = displayName(file.getOriginalFilename(), accepted.artifactId().value());
            if (rendition != null) {
                var source = sourceFacts.find(tenantId, projectId, accepted.artifactId(), placement.committedDigest()).orElseThrow();
                rendition.registrationIssue(source).ifPresent(issue -> {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, issue);
                });
            }
            sourceCatalog.recordUpload(tenantId, projectId, accepted.artifactId(), placement.committedDigest(), name, rendition, previous);
            return accepted;
        });
        var acceptedFacts = sourceFacts.find(tenantId, projectId, result.artifactId(), placement.committedDigest())
                .orElseThrow(() -> new IllegalStateException("accepted source facts unavailable"));
        String displayName = displayName(file.getOriginalFilename(), result.artifactId().value());
        return new UploadResult(result.artifactId().value(), displayName,
                placement.committedDigest().canonicalValue(), placement.committedLength(),
                acceptedFacts.duration().toString(), acceptedFacts.streams().stream()
                        .map(SourceMediaUploadController::sourceStream).toList(), rendition, previous);
    }

    private void requirePrevious(String tenantId, String projectId, ArtifactSourceCatalog.SourcePredecessor previous) {
        if (previous != null) {
            sourceFacts.find(tenantId, projectId, new ArtifactId(previous.artifactId()), ContentDigest.sha256(previous.contentDigest()))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Previous project source unavailable"));
        }
    }

    private QuotaUsageCommand requireAdmission(CommercialAdmissionRequest request, String operationKey) {
        var decision = commercial.decideForAcceptance(request);
        if (!decision.allowed() && decision.reason() != CommercialDecisionReason.QUOTA_EXCEEDED) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "source upload admission denied");
        }
        var command = new QuotaUsageCommand(request.principal(), request.quotaKey(),
                request.periodStart(), request.periodEnd(), request.requestedUnits(),
                quotaPolicies.getQuotaPolicy(request.quotaKey()).limitValue(),
                operationKey, QuotaOperationKind.CONSUMPTION, decision.traceId(),
                "source media upload", request.decidedAt());
        // A previous successful use can itself fill the quota. Never stage a new denied upload.
        if (!decision.allowed() && !quota.alreadyApplied(command)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "source upload quota exceeded");
        }
        return command;
    }

    @GetMapping
    public List<UploadResult> list(@PathVariable String tenantId, @PathVariable String projectId,
            @RequestParam(defaultValue = "100") int limit) {
        authorization.requireRead(tenantId, projectId);
        return sourceCatalog.list(tenantId, projectId, limit).stream().map(SourceMediaUploadController::sourceResult).toList();
    }

    @GetMapping("/{artifactId}/shot-renditions")
    public List<UploadResult> renditions(@PathVariable String tenantId, @PathVariable String projectId,
            @PathVariable String artifactId, @RequestParam String contentDigest) {
        authorization.requireRead(tenantId, projectId);
        var pin = new ArtifactId(artifactId);
        return sourceFacts.shotRendition(tenantId, projectId, pin, ContentDigest.sha256(contentDigest))
                .map(r -> sourceCatalog.renditions(tenantId, projectId, pin, r.shotId()).stream()
                        .map(SourceMediaUploadController::sourceResult).toList()).orElse(List.of());
    }

    private static UploadResult sourceResult(ArtifactSourceCatalog.SourceEntry item) {
        return new UploadResult(item.artifactId().value(), item.name(),
                        item.digest().canonicalValue(), item.byteLength(), item.facts().duration().toString(),
                        item.facts().streams().stream().map(SourceMediaUploadController::sourceStream).toList(), item.shotRendition(), item.previous());
    }

    @GetMapping("/{artifactId}/display-aspect")
    public CompositionAspectRatio displayAspect(@PathVariable String tenantId, @PathVariable String projectId,
            @PathVariable String artifactId, @RequestParam String contentDigest, @RequestParam String streamId) {
        authorization.requireRead(tenantId, projectId);
        var facts = sourceFacts.find(tenantId, projectId, new ArtifactId(artifactId), ContentDigest.sha256(contentDigest))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source media unavailable"));
        return facts.streams().stream()
                .filter(stream -> stream.kind() == ArtifactSourceFacts.Kind.VIDEO && stream.streamId().equals(streamId))
                .map(ArtifactSourceFacts.Stream::displayAspectRatio)
                .filter(java.util.Objects::nonNull)
                .findFirst().map(CompositionAspectRatio::fromKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Match Source unavailable for the selected stream"));
    }

    private static String displayName(String raw, String artifactId) {
        if (raw == null || raw.isBlank()) return artifactId;
        String base = raw.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).trim();
        if (base.isBlank()) return artifactId;
        if (base.length() > 256 || base.chars().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid source file name");
        }
        return base;
    }

    public record UploadResult(String artifactId, String name, String contentDigest, long byteLength,
                               String duration, List<SourceStream> streams,
                               @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ShotRendition shotRendition,
                               @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                               ArtifactSourceCatalog.SourcePredecessor previous) {}
    private static String audioPlaybackStart(com.example.platform.artifact.contract.ArtifactSourceFacts.Stream stream) {
        return stream.nativeSampleRate() == null || stream.playbackInterval() == null
                ? null : stream.playbackInterval().start().toString();
    }

    public record DisplayGrid(int width, int height) {}

    private static SourceStream sourceStream(ArtifactSourceFacts.Stream stream) {
        var facts = stream.evidence();
        var grid = stream.kind() == ArtifactSourceFacts.Kind.VIDEO && !stream.stillImage()
                && stream.editableDisplayGeometry() && facts != null
                && facts.displayWidth() != null && facts.displayHeight() != null
                ? new DisplayGrid(facts.displayWidth(), facts.displayHeight()) : null;
        var nativeRaster = stream.nativePictureRaster();
        if (grid == null && !stream.stillImage() && nativeRaster != null && Boolean.TRUE.equals(nativeRaster.uprightSquarePixels()))
            grid = new DisplayGrid(nativeRaster.width(), nativeRaster.height());
        return new SourceStream(stream.streamId(), stream.kind().name(), stream.duration().toString(), stream.stillImage(),
                stream.stillImage() ? stream.displayAspectRatio() : null, stream.nativeSampleRate(), audioPlaybackStart(stream), grid);
    }

    public record SourceStream(String streamId, String kind, String duration,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
            boolean stillImage,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            String stillImageAspect,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Integer nativeSampleRate,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            String playbackStart,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            DisplayGrid displayGrid) {}
}
