package com.example.platform.web.render;

import com.example.platform.artifact.contract.CameraMotion.CameraPin;
import com.example.platform.artifact.contract.ShotRendition.Pass;
import com.example.platform.web.artifact.ShotDeliveries;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static com.example.platform.web.render.ProjectCreativeVersions.Kind.SURFACE_SCENE;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/surface-scenes")
public class SurfaceSceneController {
    private final ProjectCreativeVersions versions;
    private final CameraLibrary cameras;
    private final ShotDeliveries deliveries;
    private final TimelineProjectAuthorizationService access;
    public SurfaceSceneController(ProjectCreativeVersions versions, CameraLibrary cameras,
                                  ShotDeliveries deliveries, TimelineProjectAuthorizationService access) {
        this.versions = versions;
        this.cameras = cameras;
        this.deliveries = deliveries;
        this.access = access;
    }
    @GetMapping
    public List<ProjectCreativeVersions.Entry> list(@PathVariable String tenant, @PathVariable String project) {
        return versions.heads(tenant, project, SURFACE_SCENE);
    }
    @GetMapping("/{id}/versions/{version}")
    public SurfaceScene read(@PathVariable String tenant, @PathVariable String project, @PathVariable UUID id,
                             @PathVariable int version, @RequestParam String digest) {
        return versions.read(tenant, project, SURFACE_SCENE, new ProjectCreativeVersions.Pin(id, version, digest), SurfaceScene.class);
    }
    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ProjectCreativeVersions.Pin save(@PathVariable String tenant, @PathVariable String project, @PathVariable UUID id,
                                            @RequestParam int priorVersion, @RequestBody SurfaceScene scene) {
        return versions.save(tenant, project, SURFACE_SCENE, id, priorVersion, scene.title(), scene);
    }

    @io.swagger.v3.oas.annotations.media.Schema(name="SurfaceProductionRequest", requiredProperties={"scene","motion","pass"})
    public record Render(ProjectCreativeVersions.Pin scene, CameraPin motion, Pass pass) {
        public Render {
            if (scene == null || motion == null || pass == null) throw new IllegalArgumentException("Scene, motion and pass required");
        }
    }
    @PostMapping("/production")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ShotDeliveries.ShotProductionReceipt render(@PathVariable String tenant, @PathVariable String project,
                                                       @RequestHeader("Idempotency-Key") String key, @RequestBody Render render) {
        access.requireWrite(tenant, project);
        var scene = versions.read(tenant, project, SURFACE_SCENE, render.scene(), SurfaceScene.class);
        var camera = cameras.manifest(tenant, project, render.motion());
        if (!scene.frameId().equals(camera.setup().frameId()) || scene.scale() != camera.setup().scale())
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Register the scene and the camera in the same frame and scale before production");
        return deliveries.renderCamera(tenant, project, key, camera,
                new ShotDeliveries.SceneInput(render.scene(), scene), render.pass());
    }
}
