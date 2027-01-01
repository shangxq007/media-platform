package com.example.platform.render.app.asset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.render.app.sources.ProjectSourceIndex;
import com.example.platform.render.app.sources.ProjectSourceIndex.Source;
import com.example.platform.render.infrastructure.asset.SearchProjectionRepository.CatalogHit;
import com.example.platform.render.infrastructure.asset.SearchProjectionRepository.CatalogText;
import com.example.platform.render.domain.asset.search.*;
import com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository;
import com.example.platform.render.infrastructure.asset.SearchProjectionRepository;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AssetSearchServiceTest {

    private final SearchProjectionRepository projRepo = mock(SearchProjectionRepository.class);
    private final AssetObservationReader reader = mock(AssetObservationReader.class);
    private final ProjectSourceIndex index = new ProjectSourceIndex(projRepo, reader);

    @Test
    void projectCatalogKeepsTypedWindowAndRanksWithStableTies() {
        var labels = List.of("广州,荔湾", "一\n二");
        var b = new Source("b", "db", "red", "IMAGE", 1, labels);
        var a = new Source("a", "da", "garden", "IMAGE", 2, List.of());
        var video = new Source("c", "dc", "video", "VIDEO", 0, List.of());
        var window = List.of(new CatalogText("b", "red 广州,荔湾 一\n二", labels),
                new CatalogText("a", "garden ", List.of()));
        when(projRepo.searchWindow("t", "p", window, "red garden")).thenReturn(List.of(
                new CatalogHit("b", false, true, 0.125), new CatalogHit("a", true, true, 0.125)));
        var result = index.search("t", "p", List.of(b, video, a), " red garden ", "IMAGE");
        assertEquals(ProjectSourceIndex.Coverage.MISSING_PROJECTION, result.coverage());
        assertEquals(List.of(new ProjectSourceIndex.Match(a, 0.125), new ProjectSourceIndex.Match(b, 0.125)),
                result.matches());
        verify(projRepo).searchWindow("t", "p", window, "red garden");
        verifyNoMoreInteractions(projRepo);
    }

    @Test void deniedOrChangedSourceStopsBeforeProjectionLookup() {
        var source = new Source("id", "digest", "name", "VIDEO", 1, List.of());
        when(reader.searchTerms("tenant", "project", Map.of("id", "digest"))).thenThrow(new SecurityException());
        assertThrows(SecurityException.class,
                () -> index.search("tenant", "project", List.of(source), "key", ""));
        assertThrows(SecurityException.class, () -> index.index("tenant", "project", source));
        verifyNoInteractions(projRepo);
    }

    @Test void filenameAndPinnedTranscriptParticipateInSearch() {
        var source = new Source("id", "digest", "video.mp4", "VIDEO", 1, List.of());
        when(reader.searchTerms("tenant", "project", Map.of("id", "digest")))
                .thenReturn(Map.of("id", "We discuss OpenAI collaboration"));
        var window = List.of(new CatalogText("id", "video.mp4  We discuss OpenAI collaboration", List.of()));
        for (var word : List.of("video", "openai", "absent")) {
            when(projRepo.searchWindow("tenant", "project", window, word))
                    .thenReturn(List.of(new CatalogHit("id", true, !word.equals("absent"), 0.5)));
            var result = index.search("tenant", "project", List.of(source), word, "");
            assertEquals(word.equals("absent") ? List.of() : List.of(new ProjectSourceIndex.Match(source, 0.5)),
                    result.matches());
        }
    }

    @Test void shouldPaginateResults() {
        var catalog = java.util.stream.IntStream.range(0, 25)
                .mapToObj(i -> new Source("a" + i, "digest" + i, "search_result_" + i, "VIDEO", 1, List.of())).toList();
        when(projRepo.searchWindow(eq("tenant"), eq("project"), anyList(), eq("search_result"))).thenReturn(
                catalog.stream().map(s -> new CatalogHit(s.id(), true, true, 0.2)).toList());
        var response = index.search("tenant", "project", catalog, "search_result", "");
        assertEquals(25, response.matches().size());
        assertEquals(10, response.page(2, 10).size());
        assertEquals(response.matches().subList(10, 20), response.page(2, 10));
        assertEquals(5, response.page(3, 10).size());
        assertTrue(response.page(Integer.MAX_VALUE, 10).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> response.page(0, 10));
    }
}
