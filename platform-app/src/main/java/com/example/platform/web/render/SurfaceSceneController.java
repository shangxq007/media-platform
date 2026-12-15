package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.creative.ProjectCreativeVersions;
import com.example.platform.creative.CameraLibrary;
import com.example.platform.artifact.contract.SurfaceScene;
import com.example.platform.artifact.contract.CreativeAsset;
import com.example.platform.artifact.contract.CameraMotion.CameraPin;
import com.example.platform.artifact.contract.ShotRendition.Pass;
import com.example.platform.creative.ShotDeliveries;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static com.example.platform.creative.ProjectCreativeVersions.Kind.SURFACE_SCENE;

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
    @GetMapping("/{id}/versions")
    public List<ProjectCreativeVersions.Entry> sceneVersions(@PathVariable String tenant, @PathVariable String project,
                                                             @PathVariable UUID id) {
        return versions.versions(tenant, project, SURFACE_SCENE, id);
    }
    @GetMapping("/{id}/versions/{version}")
    public SurfaceScene read(@PathVariable String tenant, @PathVariable String project, @PathVariable UUID id,
                             @PathVariable int version, @RequestParam String digest) {
        return versions.read(tenant, project, SURFACE_SCENE, new CreativeAsset.Pin(id, version, digest), SurfaceScene.class);
    }
    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeAsset.Pin save(@PathVariable String tenant, @PathVariable String project, @PathVariable UUID id,
                                            @RequestParam int priorVersion, @RequestBody SurfaceScene scene) {
        for(var instance:scene.reusableInstances()) {
            versions.read(tenant,project,ProjectCreativeVersions.Kind.SURFACE_MESH,instance.mesh(),SurfaceMeshAsset.class);
            versions.read(tenant,project,ProjectCreativeVersions.Kind.SURFACE_MATERIAL,instance.material(),SurfaceMaterialAsset.class);
        }
        return versions.save(tenant, project, SURFACE_SCENE, id, priorVersion, scene.title(), scene);
    }

    @io.swagger.v3.oas.annotations.media.Schema(name="SurfaceProductionRequest", requiredProperties={"scene","motion","pass"})
    public record Render(CreativeAsset.Pin scene, CameraPin motion, Pass pass) {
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
        var resolved=resolve(tenant,project,scene);
        return deliveries.renderCamera(tenant, project, key, camera,
                new com.example.platform.workflow.ShotProduction.SceneInput(render.scene(), resolved.scene(), resolved.dependencies()), render.pass());
    }

    private record ResolvedSurface(SurfaceScene scene,List<com.example.platform.workflow.ShotProduction.SceneDependency> dependencies) {}
    private ResolvedSurface resolve(String tenant,String project,SurfaceScene scene) {
        var meshes=new java.util.ArrayList<>(scene.meshes());
        var instances=new java.util.ArrayList<>(scene.instances());
        var dependencies=new java.util.ArrayList<com.example.platform.workflow.ShotProduction.SceneDependency>();
        for(var instance:scene.reusableInstances()) {
            var source=versions.read(tenant,project,ProjectCreativeVersions.Kind.SURFACE_MESH,instance.mesh(),SurfaceMeshAsset.class);
            var material=versions.read(tenant,project,ProjectCreativeVersions.Kind.SURFACE_MATERIAL,instance.material(),SurfaceMaterialAsset.class);
            var scaled=source.geometry().vertices().stream().map(v->new com.example.platform.artifact.contract.CameraMotion.Point(
                    v.x()*source.unitToMetres(),v.y()*source.unitToMetres(),v.z()*source.unitToMetres())).toList();
            int meshIndex=meshes.size();
            meshes.add(new SurfaceScene.Mesh(source.geometry().name(),scaled,source.geometry().triangles()));
            instances.add(new SurfaceScene.Instance(meshIndex,instance.translationM(),instance.uniformScale(),instance.yawDegrees(),
                    material.baseColor(),material.finish()));
            dependencies.add(new com.example.platform.workflow.ShotProduction.SceneDependency(instance.mesh(),instance.material(),source.importOrigin(),source.sourceUnit(),
                    source.unitToMetres(),instance.uniformScale(),instance.translationM(),instance.yawDegrees(),material.lightingProfile()));
        }
        return new ResolvedSurface(new SurfaceScene(scene.title(),scene.frameId(),scene.scale(),meshes,instances),List.copyOf(dependencies));
    }
}
