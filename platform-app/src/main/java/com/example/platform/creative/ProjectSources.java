package com.example.platform.creative;

import com.example.platform.artifact.app.*;
import com.example.platform.render.app.sources.ProjectSourceIndex;
import com.example.platform.render.app.sources.ProjectSourceIndex.Source;
import com.example.platform.security.TimelineProjectAuthorizationService;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.creative.ProjectCreativeVersions.Kind.*;

/** Project-local metadata versions and their derived search index. */
@Service
@Transactional
public class ProjectSources {
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleLabels")
    public record Labels(String id, String digest, int prior, List<String> labels) {
        public Labels {
            if (id == null || digest == null || prior < 0 || labels == null || labels.size() > 100
                    || labels.stream().anyMatch(x -> x == null || x.isBlank() || x.length() > 120))
                throw new IllegalArgumentException("Invalid source labels");
            labels = List.copyOf(labels);
        }
    }

    private final ProjectCreativeVersions versions;
    private final SourceLabelHeads heads;
    private final ProjectSourceIndex index;
    private final ArtifactSourceCatalog catalog;
    private final TimelineProjectAuthorizationService access;

    public ProjectSources(ProjectCreativeVersions versions, SourceLabelHeads heads, ProjectSourceIndex index,
                          ArtifactSourceCatalog catalog, TimelineProjectAuthorizationService access) {
        this.versions = versions;
        this.heads = heads;
        this.index = index;
        this.catalog = catalog;
        this.access = access;
    }

    private static UUID key(String id, String digest) {
        return UUID.nameUUIDFromBytes(("source.labels.v1:" + id + ":" + digest).getBytes(StandardCharsets.UTF_8));
    }

    private static UUID key(ArtifactSourceCatalog.SourceEntry entry) {
        return key(entry.artifactId().value(), entry.digest().canonicalValue());
    }

    private List<Source> window(String tenant, String project) {
        var recent = catalog.list(tenant, project, 200);
        var labels = heads.latest(tenant, project, recent.stream().map(ProjectSources::key).toList());
        return recent.stream().map(asset -> source(asset, labels.get(key(asset)))).toList();
    }

    private static Source source(ArtifactSourceCatalog.SourceEntry asset, SourceLabelHeads.Head head) {
        var id = asset.artifactId().value();
        var digest = asset.digest().canonicalValue();
        var fields = head == null ? new Labels(id, digest, 0, List.of()) : head.labels();
        if (!id.equals(fields.id()) || !digest.equals(fields.digest()))
            throw new IllegalStateException("Wrong source instance");
        var streams = asset.facts().streams();
        String type = streams.stream().anyMatch(s -> s.stillImage()) ? "IMAGE"
                : streams.stream().anyMatch(s -> s.kind().name().equals("VIDEO")) ? "VIDEO" : "AUDIO";
        return new Source(id, digest, asset.name(), type, head == null ? 0 : head.version(), fields.labels());
    }

    public ProjectSourceIndex.Result search(String tenant, String project, String query, String filter) {
        access.requireRead(tenant, project);
        var sources = window(tenant, project);
        return index.search(tenant, project, sources, query, filter);
    }

    public void rebuild(String tenant, String project) {
        access.requireWrite(tenant, project);
        for (var source : window(tenant, project)) index.index(tenant, project, source);
    }

    public Source label(String tenant, String project, Labels labels) {
        access.requireWrite(tenant, project);
        var asset = catalog.list(tenant, project, 200).stream().filter(s ->
                s.artifactId().value().equals(labels.id()) && s.digest().canonicalValue().equals(labels.digest()))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var pin = versions.save(tenant, project, SOURCE_LABELS, key(labels.id(), labels.digest()), labels.prior(),
                "Source labels", labels);
        var current = source(asset, new SourceLabelHeads.Head(pin.version(), labels));
        index.index(tenant, project, current);
        return current;
    }

    List<String> labelsAt(String tenant, String project, String id, String digest, int revision) {
        if (revision == 0) return List.of();
        var pin = versions.versions(tenant, project, SOURCE_LABELS, key(id, digest)).stream()
                .map(ProjectCreativeVersions.Entry::pin).filter(p -> p.version() == revision)
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
        var value = versions.read(tenant, project, SOURCE_LABELS, pin, Labels.class);
        if (!value.id().equals(id) || !value.digest().equals(digest)) throw new IllegalStateException("Wrong version");
        return value.labels();
    }

    int currentVersion(String tenant, String project, String id, String digest) {
        var list = versions.versions(tenant, project, SOURCE_LABELS, key(id, digest));
        return list.isEmpty() ? 0 : list.getFirst().pin().version();
    }
}
