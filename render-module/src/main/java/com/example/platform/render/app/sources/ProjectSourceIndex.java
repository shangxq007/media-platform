package com.example.platform.render.app.sources;

import com.example.platform.render.domain.asset.search.SearchProjection;
import com.example.platform.render.infrastructure.asset.SearchProjectionRepository;
import java.util.*;
import org.springframework.stereotype.Service;

/** Derived from authorized source pins and exact label versions. */
@Service
public class ProjectSourceIndex {
    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectCatalogSource")
    public record Source(String id, String digest, String name, String type, int version, List<String> labels) {}
    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectCatalogMatch")
    public record Match(Source source, double rank) {}
    public enum Coverage { INDEXED, MISSING_PROJECTION }
    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectCatalogResult")
    public record Result(Coverage coverage, List<Match> matches) {}

    private final SearchProjectionRepository repository;
    public ProjectSourceIndex(SearchProjectionRepository repository) { this.repository = repository; }

    private static String text(Source s) {
        return s.name() + " " + String.join(" ", s.labels());
    }

    public void index(String tenant, String project, Source source) {
        repository.upsert(new SearchProjection(source.id(), tenant, project, source.name(), source.type(),
                null, source.labels(), List.of(), List.of(), List.of(), null, null, null, text(source), 0));
    }

    public Result search(String tenant, String project, List<Source> catalog, String query, String type) {
        if (query.length() > 300) throw new IllegalArgumentException("Query too long");
        String term = query.strip();
        var scope = catalog.stream().filter(s -> type.isEmpty() || type.equals(s.type())).toList();
        var indexed = new HashMap<String, SearchProjection>();
        for (var p : repository.listByProject(tenant, project, Integer.MAX_VALUE)) indexed.put(p.assetId(), p);
        var ranks = new HashMap<String, Double>();
        if (!term.isEmpty()) {
            for (var hit : repository.ftsSearch(term, tenant, project, Integer.MAX_VALUE))
                ranks.put(hit.assetId(), hit.score());
        }
        var results = new ArrayList<Match>();
        var coverage = Coverage.INDEXED;
        for (var s : scope) {
            var p = indexed.get(s.id());
            boolean valid = p != null && text(s).equals(p.searchText()) && s.labels().equals(p.sceneLabels());
            if (!valid) coverage = Coverage.MISSING_PROJECTION;
            boolean fallback = text(s).toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT));
            if (term.isEmpty() || (valid ? ranks.containsKey(s.id()) : fallback))
                results.add(new Match(s, valid ? ranks.getOrDefault(s.id(), 0d) : 0d));
        }
        results.sort(Comparator.comparingDouble(Match::rank).reversed().thenComparing(m -> m.source().id()));
        return new Result(coverage, List.copyOf(results));
    }
}
