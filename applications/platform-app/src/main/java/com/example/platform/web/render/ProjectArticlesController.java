package com.example.platform.web.render;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.IllustratedArticles;
import com.example.platform.creative.ProjectCreativeVersions;
import com.example.platform.creative.ProjectSources;
import com.example.platform.render.app.sources.ProjectSourceIndex;
import java.util.List;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/articles")
public class ProjectArticlesController {
    private final IllustratedArticles articles;
    private final ProjectSources sources;

    public ProjectArticlesController(IllustratedArticles articles, ProjectSources sources) {
        this.articles = articles;
        this.sources = sources;
    }

    @GetMapping
    public List<ProjectCreativeVersions.Entry> history(@PathVariable String tenant, @PathVariable String project) {
        return articles.history(tenant, project);
    }

    @GetMapping("/sources")
    public ProjectSourceIndex.Result search(@PathVariable String tenant, @PathVariable String project,
            @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String type) {
        return sources.search(tenant, project, q, type);
    }

    @PostMapping("/sources/index")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void rebuild(@PathVariable String tenant, @PathVariable String project) {
        sources.rebuild(tenant, project);
    }

    @PostMapping("/sources/labels")
    public ProjectSourceIndex.Source label(@PathVariable String tenant, @PathVariable String project,
            @RequestBody ProjectSources.Labels labels) {
        return sources.label(tenant, project, labels);
    }

    @GetMapping("/uses")
    public List<IllustratedArticles.Use> uses(@PathVariable String tenant, @PathVariable String project,
            @RequestParam String artifactId, @RequestParam String digest) {
        return articles.affected(tenant, project, artifactId, digest);
    }

    @PostMapping("/open")
    public IllustratedArticles.Edition open(@PathVariable String tenant, @PathVariable String project,
            @RequestBody Pin pin) {
        return articles.open(tenant, project, pin);
    }

    @PostMapping
    public IllustratedArticles.Receipt save(@PathVariable String tenant, @PathVariable String project,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody IllustratedArticles.Edit edit) {
        return articles.save(tenant, project, key, edit);
    }

    @PostMapping("/exports")
    public IllustratedArticles.Receipt export(@PathVariable String tenant, @PathVariable String project,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody Pin pin) {
        return articles.export(tenant, project, key, pin);
    }

    @GetMapping(value = "/exports/{key}", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> download(@PathVariable String tenant, @PathVariable String project,
            @PathVariable UUID key) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=article-" + key + ".html")
                .header("X-Content-Type-Options", "nosniff").body(articles.download(tenant, project, key));
    }
}
