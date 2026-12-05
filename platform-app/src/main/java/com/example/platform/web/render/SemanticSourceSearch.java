package com.example.platform.web.render;

import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.CameraMotion;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.workflow.run.RunJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

/** Recheck current source access before releasing a local Worker's ranked, grant-scoped observations. */
@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/source-search")
public class SemanticSourceSearch {
    @io.swagger.v3.oas.annotations.media.Schema(name="SemanticSourceFrame", requiredProperties={"source","start","end","nativePts","timeBase","commonOrigin","ordinal","rgbSha256","cosine"})
    public record Frame(SourceInterest.Source source, String start, String end, String nativePts, String timeBase,
                        String commonOrigin, int ordinal, String rgbSha256, double cosine) {}
    public record Ranking(String query, List<Frame> frames) {}
    public record Index(String tenant, String project, String method, List<Ranking> rankings) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="SemanticSourceMatches", requiredProperties={"availability","matches"})
    public record Result(String availability, String method, List<Frame> matches) {}
    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final String directory;

    public SemanticSourceSearch(ArtifactProjectAuthorizationPort assets, ArtifactSourceFactsQuery facts,
            @Value("${platform.source-search.index-directory:}") String directory) {
        this.assets = assets;
        this.facts = facts;
        this.directory = directory;
    }

    @GetMapping
    public Result search(@PathVariable String tenant, @PathVariable String project, @RequestParam String query) {
        assets.requireRead(tenant, project);
        if (query.isBlank() || query.length() > 300) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Enter a query of 1 to 300 characters");
        }
        var unavailable = new Result("NO_AUTHORIZED_RESULT", null, List.of());
        if (directory.isBlank()) return unavailable;
        var file = Path.of(directory).resolve(RunJson.digest(tenant + "\n" + project) + ".json");
        try {
            if (!Files.isRegularFile(file) || Files.isSymbolicLink(file) || Files.size(file) > 2_000_000) return unavailable;
            var index = RunJson.read(Files.readString(file), Index.class);
            if (!tenant.equals(index.tenant()) || !project.equals(index.project())
                    || !"multilingual-clip-cosine.v1".equals(index.method()) || index.rankings().size() > 12) return unavailable;
            var ranking = index.rankings().stream().filter(r -> r.query().equalsIgnoreCase(query.strip())).findFirst();
            if (ranking.isEmpty() || ranking.get().frames().size() > 100) return unavailable;
            var visible = new ArrayList<Frame>();
            var originals = new java.util.HashMap<SourceInterest.Source, java.util.Optional<com.example.platform.artifact.contract.ArtifactSourceFacts>>();
            for (var frame : ranking.get().frames()) {
                var source = frame.source();
                var original = originals.computeIfAbsent(source, s -> facts.findForRepresentation(tenant, project,
                        new ArtifactId(s.artifactId()), ContentDigest.sha256(s.contentDigest())));
                if (original.isEmpty() || !Double.isFinite(frame.cosine())) continue;
                if (original.get().videoIssue(source.streamId(), CameraMotion.clock(frame.start(),"start"),
                        CameraMotion.clock(frame.end(),"end"),false).isEmpty()) visible.add(frame);
                if (visible.size() == 10) break;
            }
            return new Result("SAMPLED_FRAMES", index.method(), List.copyOf(visible));
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            return unavailable;
        }
    }
}
