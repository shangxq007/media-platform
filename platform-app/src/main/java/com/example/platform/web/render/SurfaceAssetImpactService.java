package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.creative.StoryboardUses;
import com.example.platform.creative.StoryboardDraft;
import com.example.platform.creative.StoryboardLibrary;
import com.example.platform.creative.ProjectCreativeVersions;
import com.example.platform.artifact.contract.SurfaceScene;
import com.example.platform.artifact.contract.CreativeAsset;
import com.example.platform.creative.ShotDeliveries;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** On-demand, project-scoped reverse dependency projection. Historical pins are never rewritten. */
@Service
// Project scope resolution takes a workspace row lock before reading production history.
@Transactional(isolation = Isolation.REPEATABLE_READ)
public class SurfaceAssetImpactService {
    private static final int HISTORY_LIMIT = 200;
    private static final Pattern PROPOSAL_BATCH = Pattern.compile("p-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}-[1-9][0-9]{0,8}");

    public record SceneUse(CreativeAsset.Pin scene, String sceneTitle,
                           CreativeAsset.Pin referencedAsset, String versionRelation,
                           int instanceCount) {}
    public record CandidateLink(UUID boardId, int boardVersion, UUID candidateId, String candidateVersion,
                                String shotId, UUID occurrenceId, String relation, String deliveryRunId) {}
    public record BoardUse(UUID boardId, int boardVersion, String boardDigest, boolean currentVersion,
                           UUID environmentId, String environmentName, CreativeAsset.Pin scene,
                           List<SceneUse> affectedDependencies, List<UUID> occurrenceIds,
                           List<String> shotIds, List<CandidateLink> candidates) {}
    public record CapturedPin(CreativeAsset.Pin pin, String versionRelation) {}
    public record ProductionUse(String runId, String status, CreativeAsset.Pin scene,
                                com.example.platform.artifact.contract.CameraMotion.CameraPin motion,
                                List<SceneUse> plannedSceneDependencies, List<CapturedPin> capturedAssetPins,
                                String dependencyReceiptStatus,
                                List<CandidateLink> candidates) {}
    public record TimelineUse(String revisionId, String revisionDigest, String adoptionStatus,
                              UUID proposalId, int proposalVersion, UUID boardId, int boardVersion,
                              String boardDigest, UUID environmentId, String environmentName,
                              CreativeAsset.Pin scene, UUID occurrenceId, String shotId,
                              UUID candidateId, String candidateVersion) {}
    public record Coverage(int sceneVersionsScanned, int boardVersionsScanned, int deliveriesScanned,
                           int timelineRevisionsScanned, int timelineProposalRevisionsInspected,
                           int timelineHistoryLimit, boolean timelineHistoryMayBeTruncated,
                           String consistency) {}
    @io.swagger.v3.oas.annotations.media.Schema(name = "SurfaceAssetImpactReport")
    public record Report(ProjectCreativeVersions.Kind kind, CreativeAsset.Pin inspected,
                         List<SceneUse> sceneVersions, List<BoardUse> storyboardVersions,
                         List<ProductionUse> productionRuns, List<TimelineUse> timelineAdoptions,
                         Coverage coverage, String updateGuidance) {}

    private record SceneEntry(ProjectCreativeVersions.Entry entry, SurfaceScene scene,
                              List<SceneUse> targetUses) {}

    private final ProjectCreativeVersions versions;
    private final StoryboardLibrary boards;
    private final StoryboardUses uses;
    private final ShotDeliveries deliveries;
    private final TimelineRevisionQueries revisions;
    private final TimelineProjectAuthorizationService access;
    private final com.fasterxml.jackson.databind.ObjectMapper json;

    public SurfaceAssetImpactService(ProjectCreativeVersions versions, StoryboardLibrary boards,
                                     StoryboardUses uses, ShotDeliveries deliveries,
                                     TimelineRevisionQueries revisions, TimelineProjectAuthorizationService access,
                                     com.fasterxml.jackson.databind.ObjectMapper json) {
        this.versions = versions;
        this.boards = boards;
        this.uses = uses;
        this.deliveries = deliveries;
        this.revisions = revisions;
        this.access = access;
        this.json = json;
    }

    public Report inspect(String tenant, String project, ProjectCreativeVersions.Kind kind,
                          CreativeAsset.Pin pin) {
        if (kind != ProjectCreativeVersions.Kind.SURFACE_MESH && kind != ProjectCreativeVersions.Kind.SURFACE_MATERIAL)
            throw new IllegalArgumentException("Impact is available for a reusable mesh or material");
        access.requireRead(tenant, project);
        if (kind == ProjectCreativeVersions.Kind.SURFACE_MESH)
            versions.read(tenant, project, kind, pin, SurfaceMeshAsset.class);
        else versions.read(tenant, project, kind, pin, SurfaceMaterialAsset.class);

        var sceneEntries = new ArrayList<SceneEntry>();
        var sceneUses = new ArrayList<SceneUse>();
        var allSceneVersions = versions.allVersions(tenant, project, ProjectCreativeVersions.Kind.SURFACE_SCENE);
        for (var entry : allSceneVersions) {
            var scene = versions.read(tenant, project, ProjectCreativeVersions.Kind.SURFACE_SCENE, entry.pin(), SurfaceScene.class);
            var uses = uses(scene, entry, kind, pin);
            if (!uses.isEmpty()) {
                sceneEntries.add(new SceneEntry(entry, scene, uses));
                sceneUses.addAll(uses);
            }
        }

        var sceneByPin = new HashMap<CreativeAsset.Pin, SceneEntry>();
        sceneEntries.forEach(entry -> sceneByPin.put(entry.entry().pin(), entry));
        var heads = new HashMap<UUID, Integer>();
        boards.list(tenant, project).forEach(summary -> heads.put(summary.boardId(), summary.currentVersion()));
        var boardUses = new ArrayList<BoardUse>();
        var candidateLinksByRun = new HashMap<String, List<CandidateLink>>();
        int boardVersionCount = 0;
        for (var summary : boards.list(tenant, project)) {
            for (var board : boards.versions(tenant, project, summary.boardId())) {
                boardVersionCount++;
                for (var environment : board.draft().environments()) {
                    var sceneEntry = sceneByPin.get(environment.surfaceScene());
                    if (sceneEntry == null) continue;
                    var occurrenceCards = board.draft().cards().stream()
                            .filter(card -> Objects.equals(card.environmentId(), environment.id())).toList();
                    var occurrenceIds = occurrenceCards.stream().map(StoryboardDraft.Card::id).toList();
                    var shotIds = occurrenceCards.stream().map(StoryboardDraft.Card::shotId).filter(Objects::nonNull).distinct().toList();
                    var candidateLinks = board.draft().candidates().stream()
                            .filter(candidate -> candidate.occurrenceId() != null && occurrenceIds.contains(candidate.occurrenceId()))
                            .map(candidate -> new CandidateLink(board.boardId(), board.version(), candidate.id(), candidate.version(),
                                    candidate.shotId(), candidate.occurrenceId(), "PLANNED_FOR_DEPENDENT_OCCURRENCE",
                                    candidate.production() == null ? null : candidate.production().deliveryRunId())).toList();
                    var refs = new ArrayList<>(candidateLinks);
                    for (var card : occurrenceCards) {
                        if (card.referenceProduction() == null || card.referenceProduction().deliveryRunId() == null) continue;
                        refs.add(new CandidateLink(board.boardId(), board.version(), null, null, card.shotId(), card.id(),
                                "OCCURRENCE_REFERENCE_PRODUCTION", card.referenceProduction().deliveryRunId()));
                    }
                    refs.forEach(link -> {
                        if (link.deliveryRunId() != null)
                            candidateLinksByRun.computeIfAbsent(link.deliveryRunId(), ignored -> new ArrayList<>()).add(link);
                    });
                    boardUses.add(new BoardUse(board.boardId(), board.version(), board.contentDigest(),
                            Objects.equals(heads.get(board.boardId()), board.version()), environment.id(), environment.name(),
                            environment.surfaceScene(), sceneEntry.targetUses(),
                            occurrenceIds, shotIds, List.copyOf(refs)));
                }
            }
        }

        var productionUses = new ArrayList<ProductionUse>();
        var sceneRuns = deliveries.internalSceneRuns(tenant, project);
        for (var run : sceneRuns) {
            var surface = run.scene();
            var sceneEntry = sceneByPin.get(surface.pin());
            if (sceneEntry == null) continue;
            var captured = surface.dependencies() == null ? List.<CapturedPin>of() : surface.dependencies().stream()
                    .map(dependency -> kind == ProjectCreativeVersions.Kind.SURFACE_MESH ? dependency.mesh() : dependency.material())
                    .filter(reference -> reference != null && reference.assetId().equals(pin.assetId()))
                    .map(reference -> new CapturedPin(reference, relation(reference, pin))).toList();
            productionUses.add(new ProductionUse(run.runId(), run.status(), surface.pin(),
                    run.motion().motionVersion(), sceneEntry.targetUses(), captured,
                    surface.dependencies() == null || surface.dependencies().isEmpty() ? "DEPENDENCY_RECEIPT_UNAVAILABLE" : "PINNED_DEPENDENCIES_CAPTURED",
                    List.copyOf(candidateLinksByRun.getOrDefault(run.runId(), List.of()))));
        }

        var history = revisions.listHistory(project, tenant, HISTORY_LIMIT);
        boolean maybeTruncated = history.size() == HISTORY_LIMIT;
        var timelineUses = new ArrayList<TimelineUse>();
        int proposalRevisionsInspected = 0;
        var boardVersionCache = new HashMap<String, StoryboardLibrary.Version>();
        for (var revision : history) {
            if (!proposalBatch(revision.changeSummaryJson())) continue;
            proposalRevisionsInspected++;
            for (var use : uses.at(tenant, project, revision.id())) {
                var key = use.board().boardId() + "/" + use.board().version();
                var board = boardVersionCache.computeIfAbsent(key,
                        ignored -> boards.read(tenant, project, use.board().boardId(), use.board().version()));
                var occurrence = board.draft().cards().stream().filter(card -> card.id().equals(use.occurrenceId())).findFirst().orElse(null);
                if (occurrence == null || occurrence.environmentId() == null) continue;
                var environment = board.draft().environments().stream()
                        .filter(item -> item.id().equals(occurrence.environmentId())).findFirst().orElse(null);
                if (environment == null || !sceneByPin.containsKey(environment.surfaceScene())) continue;
                timelineUses.add(new TimelineUse(use.revisionId(), revision.contentHash(), use.status(), use.proposalId(),
                        use.proposalVersion(), use.board().boardId(), use.board().version(), use.board().contentDigest(),
                        environment.id(), environment.name(), environment.surfaceScene(), use.occurrenceId(), use.shotId(),
                        use.candidateId(), use.candidateVersion()));
            }
        }
        var sortedScenes = sceneUses.stream().sorted(Comparator.comparing((SceneUse use) -> use.scene().assetId())
                .thenComparingInt(use -> use.scene().version())).toList();
        return new Report(kind, pin, sortedScenes, List.copyOf(boardUses), List.copyOf(productionUses),
                List.copyOf(timelineUses), new Coverage(allSceneVersions.size(), boardVersionCount, sceneRuns.size(),
                history.size(), proposalRevisionsInspected, HISTORY_LIMIT, maybeTruncated,
                "PROJECT_SCOPED_ON_DEMAND_REPEATABLE_READ"),
                "Historical pins and receipts remain unchanged. Review affected scene, storyboard and production versions, then create a new pinned version through their owning workflow.");
    }

    private static List<SceneUse> uses(SurfaceScene scene, ProjectCreativeVersions.Entry sceneEntry,
                                       ProjectCreativeVersions.Kind kind, CreativeAsset.Pin inspected) {
        var counts = new LinkedHashMap<CreativeAsset.Pin, Integer>();
        for (var instance : scene.reusableInstances()) {
            var pin = kind == ProjectCreativeVersions.Kind.SURFACE_MESH ? instance.mesh() : instance.material();
            if (pin.assetId().equals(inspected.assetId())) counts.merge(pin, 1, Integer::sum);
        }
        return counts.entrySet().stream().map(entry -> new SceneUse(sceneEntry.pin(), scene.title(), entry.getKey(),
                relation(entry.getKey(), inspected), entry.getValue())).toList();
    }

    private static String relation(CreativeAsset.Pin reference, CreativeAsset.Pin inspected) {
        if (reference.equals(inspected)) return "EXACT_PIN";
        return reference.version() < inspected.version() ? "OLDER_PIN" : "NEWER_PIN";
    }

    private boolean proposalBatch(String changeSummary) {
        if (changeSummary == null || changeSummary.isBlank()) return false;
        try {
            var node = json.readTree(changeSummary);
            return PROPOSAL_BATCH.matcher(node.path("batchId").asText()).matches();
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return false;
        }
    }
}
