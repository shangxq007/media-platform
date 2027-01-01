package com.example.platform.render.app.sources;

import com.example.platform.render.domain.asset.search.SearchProjection;
import com.example.platform.render.app.asset.AssetObservationReader;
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
    public record Result(Coverage coverage, List<Match> matches) {
        public List<Match> page(int page, int size) {
            if (page < 1 || size < 1) throw new IllegalArgumentException("Invalid source page");
            int start = (int) Math.min((page - 1L) * size, matches.size());
            return matches.subList(start, (int) Math.min(start + (long) size, matches.size()));
        }
    }

    private final SearchProjectionRepository repository;
    private final AssetObservationReader observations;

    public ProjectSourceIndex(SearchProjectionRepository repository, AssetObservationReader observations) {
        this.repository = repository;
        this.observations = observations;
    }

    private static String text(Source s, Map<String, String> terms) {
        String catalog = s.name() + " " + String.join(" ", s.labels());
        return terms.containsKey(s.id()) ? catalog + " " + terms.get(s.id()) : catalog;
    }

    public void index(String tenant, String project, Source source) {
        repository.indexSource(new SearchProjection(source.id(), tenant, project, source.name(), source.type(),
                null, source.labels(), List.of(), List.of(), List.of(), null, null, null, text(source, observations.searchTerms(tenant, project, Map.of(source.id(), source.digest()))), 0));
    }

    public Result search(String tenant, String project, List<Source> catalog, String query, String type) {
        if (query.length() > 300) throw new IllegalArgumentException("Query too long");
        String term = query.strip();
        var scope = catalog.stream().filter(s -> type.isEmpty() || type.equals(s.type())).toList();
        var pins = scope.stream().collect(java.util.stream.Collectors.toMap(Source::id, Source::digest));
        var terms = observations.searchTerms(tenant, project, pins);
        var inputs = scope.stream().map(s -> new SearchProjectionRepository.CatalogText(
                s.id(), text(s, terms), s.labels())).toList();
        var sources = scope.stream().collect(java.util.stream.Collectors.toMap(Source::id, s -> s));
        var results = new ArrayList<Match>();
        var coverage = Coverage.INDEXED;
        for (var hit : repository.searchWindow(tenant, project, inputs, term)) {
            if (!sources.containsKey(hit.id())) throw new IllegalStateException("Search hit outside catalog");
            if (!hit.indexed()) coverage = Coverage.MISSING_PROJECTION;
            if (hit.matches()) results.add(new Match(sources.get(hit.id()), hit.rank()));
        }
        results.sort(Comparator.comparingDouble(Match::rank).reversed().thenComparing(m -> m.source().id()));
        return new Result(coverage, List.copyOf(results));
    }
}
