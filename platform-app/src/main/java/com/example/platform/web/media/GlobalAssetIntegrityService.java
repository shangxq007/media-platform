package com.example.platform.web.media;

import com.example.platform.artifact.app.AssetIntegrityMetrics;
import com.example.platform.audit.app.ProblematicDataDetectionService;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.authorization.ActorType;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.example.platform.render.app.timeline.TimelineAssetIntegrityScanner;
import com.example.platform.shared.web.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class GlobalAssetIntegrityService {

    private final com.example.platform.timeline.api.revision.TimelineMaintenanceQueries systemMaintenanceReader;
    private final TimelineAssetIntegrityScanner timelineScanner;
    private final AssetIntegrityMetrics metrics;
    private final ProblematicDataDetectionService problematicDataDetectionService;

    private final CanonicalActorResolver actors;
    private final TimelineProjectAuthorizationService authorization;

    public GlobalAssetIntegrityService(
            com.example.platform.timeline.api.revision.TimelineMaintenanceQueries systemMaintenanceReader,
            TimelineAssetIntegrityScanner timelineScanner,
            AssetIntegrityMetrics metrics,
            ProblematicDataDetectionService problematicDataDetectionService,
            CanonicalActorResolver actors, TimelineProjectAuthorizationService authorization) {
        this.actors = actors;
        this.authorization = authorization;
        this.systemMaintenanceReader = systemMaintenanceReader;
        this.timelineScanner = timelineScanner;
        this.metrics = metrics;
        this.problematicDataDetectionService = problematicDataDetectionService;
    }

    public GlobalScanReport scanAll(boolean recordProblematicData) {
        var actor = actors.resolveCurrentActor().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required"));
        String tenantId = actor.tenantId();
        if (actor.actorType() != ActorType.USER || tenantId == null || tenantId.isBlank()
                || !tenantId.equals(TenantContext.get())
                || !(actor.roles().contains("ADMIN") || actor.roles().contains("ROLE_ADMIN"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tenant administrator required");
        }
        var projects = systemMaintenanceReader.listProjectIdsWithSnapshots(tenantId);
        // Authorize the complete set before reading any payload or recording findings.
        for (String project : projects) {
            if (!actor.equals(authorization.requireRead(tenantId, project))
                    || (recordProblematicData && !actor.equals(authorization.requireWrite(tenantId, project)))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Project actor mismatch");
            }
        }
        int dangling = 0;
        int unresolved = 0;
        int total = 0;
        int recorded = 0;
        for (String projectId : projects) {
            var findings = new ArrayList<Map<String, Object>>();
            for (var finding : timelineScanner.scanProject(tenantId, projectId).findings()) {
                findings.add(findingMap(finding.ruleId(), projectId + ":" + finding.assetId(), finding.message(),
                        Map.of("projectId", projectId, "snapshotId", finding.snapshotId(),
                                "assetId", finding.assetId(), "clipRef", finding.clipRef())));
                switch (finding.ruleId()) {
                    case "AST-001" -> dangling++;
                    case "AST-003" -> unresolved++;
                    default -> { }
                }
            }
            total += findings.size();
            if (recordProblematicData && !findings.isEmpty()) {
                recorded += problematicDataDetectionService
                        .detectAssetIntegrityFindings(projectId, tenantId, findings).size();
            }
        }
        var summary = new AssetIntegrityMetrics.GlobalScanSummary(projects.size(), 0, 0, dangling, unresolved, 0);
        metrics.recordGlobalScan(summary);
        return new GlobalScanReport(projects.size(), total, recorded,
                Map.of("AST-001", dangling, "AST-002", 0, "AST-003", unresolved, "AST-004", 0, "AST-005", 0),
                summary);
    }

    private static Map<String, Object> findingMap(String ruleId, String dataId, String message,
                                                    Map<String, Object> context) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ruleId", ruleId);
        map.put("dataId", dataId);
        map.put("message", message);
        map.putAll(context);
        return map;
    }

    public record GlobalScanReport(
            int projectsScanned,
            int findingCount,
            int recordedCount,
            Map<String, Integer> countsByRule,
            AssetIntegrityMetrics.GlobalScanSummary metricsSummary) {}
}
