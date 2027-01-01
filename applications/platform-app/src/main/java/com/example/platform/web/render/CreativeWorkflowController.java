package com.example.platform.web.render;

import com.example.platform.creative.CreativeWorkflowCatalog;
import com.example.platform.creative.ProjectCreativeVersions;

import static com.example.platform.creative.ProjectCreativeVersions.Kind.WORKFLOW_LAYOUT;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/creative-workflows/{id}/{version}")
public class CreativeWorkflowController {
    private final CreativeWorkflowCatalog catalog;
    private final ProjectCreativeVersions versions;

    public CreativeWorkflowController(CreativeWorkflowCatalog catalog, ProjectCreativeVersions versions) {
        this.catalog = catalog;
        this.versions = versions;
    }

    @GetMapping
    public CreativeWorkflowCatalog.Snapshot inspect(@PathVariable String tenant, @PathVariable String project,
            @PathVariable String id, @PathVariable int version) {
        return catalog.read(tenant, project, id, version);
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "WorkflowCanvasPosition", requiredProperties = {"x", "y"})
    public record Position(int x, int y) {
        public Position {
            if (x < 0 || y < 0 || x > 4000 || y > 4000) throw new IllegalArgumentException("Position outside canvas");
        }
    }
    public record Canvas(int revision, Map<String, Position> positions) {}

    private UUID layoutId(String id, int version) {
        return UUID.nameUUIDFromBytes((id + "/" + version).getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/layout")
    public Canvas layout(@PathVariable String tenant, @PathVariable String project,
            @PathVariable String id, @PathVariable int version) {
        catalog.definition(tenant, project, id, version);
        var history = versions.versions(tenant, project, WORKFLOW_LAYOUT, layoutId(id, version));
        return history.isEmpty() ? new Canvas(0, Map.of()) :
                versions.read(tenant, project, WORKFLOW_LAYOUT, history.getFirst().pin(), Canvas.class);
    }

    @PutMapping("/layout")
    @Transactional
    public Canvas move(@PathVariable String tenant, @PathVariable String project,
            @PathVariable String id, @PathVariable int version, @RequestBody Canvas canvas) {
        var d = catalog.definition(tenant, project, id, version);
        catalog.requireLayoutEdit(tenant, project, id);
        var ids = d.nodes().stream().map(n -> n.nodeId()).collect(Collectors.toSet());
        if (!ids.containsAll(canvas.positions().keySet())) throw new IllegalArgumentException("Unknown node");
        var next = new Canvas(canvas.revision() + 1, Map.copyOf(canvas.positions()));
        versions.save(tenant, project, WORKFLOW_LAYOUT, layoutId(id,version),
                canvas.revision(), "Workflow layout", next);
        return next;
    }
}
