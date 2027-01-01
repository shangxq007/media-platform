package com.example.platform.web.render;

import com.example.platform.creative.ProjectCreativeVersions;
import com.example.platform.artifact.contract.CreativeAsset;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static com.example.platform.creative.ProjectCreativeVersions.Kind.SURFACE_MATERIAL;
import static com.example.platform.creative.ProjectCreativeVersions.Kind.SURFACE_MESH;

/** Versioned project-local meshes and materials referenced by immutable scene definitions. */
@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}")
public class SurfaceReusableAssetController {
    private final ProjectCreativeVersions versions;
    private final SurfaceAssetImpactService impact;
    public SurfaceReusableAssetController(ProjectCreativeVersions versions,SurfaceAssetImpactService impact) {
        this.versions=versions;this.impact=impact;
    }
    @GetMapping("/surface-meshes")
    public List<ProjectCreativeVersions.Entry> meshes(@PathVariable String tenant,@PathVariable String project) {
        return versions.heads(tenant,project,SURFACE_MESH);
    }
    @GetMapping("/surface-materials")
    public List<ProjectCreativeVersions.Entry> materials(@PathVariable String tenant,@PathVariable String project) {
        return versions.heads(tenant,project,SURFACE_MATERIAL);
    }
    @GetMapping("/surface-meshes/{id}/versions")
    public List<ProjectCreativeVersions.Entry> meshVersions(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id) {
        return versions.versions(tenant,project,SURFACE_MESH,id);
    }
    @GetMapping("/surface-materials/{id}/versions")
    public List<ProjectCreativeVersions.Entry> materialVersions(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id) {
        return versions.versions(tenant,project,SURFACE_MATERIAL,id);
    }
    @GetMapping("/surface-meshes/{id}/versions/{version}")
    public SurfaceMeshAsset readMesh(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @PathVariable int version,@RequestParam String digest) {
        return versions.read(tenant,project,SURFACE_MESH,new CreativeAsset.Pin(id,version,digest),SurfaceMeshAsset.class);
    }
    @GetMapping("/surface-materials/{id}/versions/{version}")
    public SurfaceMaterialAsset readMaterial(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @PathVariable int version,@RequestParam String digest) {
        return versions.read(tenant,project,SURFACE_MATERIAL,new CreativeAsset.Pin(id,version,digest),SurfaceMaterialAsset.class);
    }
    @PostMapping("/surface-meshes/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeAsset.Pin saveMesh(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @RequestParam int priorVersion,@RequestBody SurfaceMeshAsset mesh) {
        return versions.save(tenant,project,SURFACE_MESH,id,priorVersion,mesh.title(),mesh);
    }
    @PostMapping("/surface-materials/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeAsset.Pin saveMaterial(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @RequestParam int priorVersion,@RequestBody SurfaceMaterialAsset material) {
        return versions.save(tenant,project,SURFACE_MATERIAL,id,priorVersion,material.title(),material);
    }
    @GetMapping("/surface-meshes/{id}/versions/{version}/impact")
    public SurfaceAssetImpactService.Report meshImpact(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @PathVariable int version,@RequestParam String digest) {
        return impact.inspect(tenant,project,SURFACE_MESH,new CreativeAsset.Pin(id,version,digest));
    }
    @GetMapping("/surface-materials/{id}/versions/{version}/impact")
    public SurfaceAssetImpactService.Report materialImpact(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @PathVariable int version,@RequestParam String digest) {
        return impact.inspect(tenant,project,SURFACE_MATERIAL,new CreativeAsset.Pin(id,version,digest));
    }
}
