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
        repository.indexSource(new SearchProjection(source.id(), tenant, project, source.name(), source.type(),
                null, source.labels(), List.of(), List.of(), List.of(), null, null, null, text(source), 0));
    }

    public Result search(String tenant, String project, List<Source> catalog, String query, String type) {
        if (query.length() > 300) throw new IllegalArgumentException("Query too long");
        String term = query.strip();
        var scope = catalog.stream().filter(s -> type.isEmpty() || type.equals(s.type())).toList();
        var inputs = scope.stream().map(s -> new SearchProjectionRepository.CatalogText(s.id(), text(s), s.labels())).toList();
        var sources = scope.stream().collect(java.util.stream.Collectors.toMap(Source::id, s -> s));
        var results = new ArrayList<Match>();
        var coverage = Coverage.INDEXED;
        for (var hit : repository.searchWindow(tenant, project, inputs, term)) {
            if (!hit.indexed()) coverage = Coverage.MISSING_PROJECTION;
            if (hit.matches()) results.add(new Match(sources.get(hit.id()), hit.rank()));
        }
        results.sort(Comparator.comparingDouble(Match::rank).reversed().thenComparing(m -> m.source().id()));
        return new Result(coverage, List.copyOf(results));
    }
}
