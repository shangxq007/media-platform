package com.example.platform.render.app.asset;

import static com.example.platform.render.domain.asset.semantic.AssetSemanticMetadata.EnrichmentStatus.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.example.platform.artifact.app.ArtifactCatalogService;
import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository;
import com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository.SemanticRow;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AssetObservationReaderTest {
    @Test void emptyLegacySuccessAndDamagedCollectionsCannotProveCompletion() {
        var repository = mock(AssetSemanticMetadataRepository.class);
        var reader = new AssetObservationReader(repository, mock(ArtifactCatalogService.class));
        var source = mock(ArtifactCatalogEntry.class);
        when(source.id()).thenReturn("asset");
        when(source.checksum()).thenReturn("digest");
        String doc = """
                {"assetId":"asset","assetVersion":"digest","status":"COMPLETE",
                 "transcripts":[],"detectedTexts":[],"objects":[],"scenes":[],"people":[],"brands":[],"embeddings":[]}
                """;
        String nonempty = doc.replace("\"detectedTexts\":[]", "\"detectedTexts\":[{\"text\":\"hi\",\"confidence\":1}]");
        for (String value : new String[]{doc, nonempty.replace("\"brands\":[]", "\"brands\":[null]"),
                nonempty + "{}", nonempty}) {
            when(repository.findById("asset")).thenReturn(Optional.of(
                    new SemanticRow("asset", "digest", "COMPLETE", null, value, null, null)));
            assertEquals(value.equals(nonempty) ? COMPLETE : PENDING, reader.status(source));
        }
        verify(repository, times(4)).findById("asset");
        verifyNoMoreInteractions(repository);
    }

    @Test void exactLegacyPayloadDoesNotDisplaceIndependentTranscriptOrAlterHistory() {
        var json = """
                {"assetId":"asset","assetVersion":"digest","status":"COMPLETE",
                "transcripts":[],"people":[],
                "detectedTexts":[{"text":"OCR text extracted from /private/file","confidence":0.85}],
                "embeddings":[{"embeddingId":"emb_1700000000001","provider":"embedding-default",
                    "model":"default","vectorDimension":768,"storageUri":"vectors://default/emb_1700000000000"}],
                "objects":[{"label":"person","confidence":0.95,"startTimeMs":1200},
                    {"label":"laptop","confidence":0.88,"startTimeMs":2500}],
                "brands":[{"brandName":"Apple","confidence":0.78}],
                "scenes":[{"sceneId":"sc_1700000000000_%d","label":"office","confidence":0.92,"endTimeMs":5000}]}
                """.formatted("office".hashCode());
        var entry = mock(ArtifactCatalogEntry.class);
        when(entry.id()).thenReturn("asset");
        when(entry.checksum()).thenReturn("digest");
        var repo = mock(AssetSemanticMetadataRepository.class);
        var reader = new AssetObservationReader(repo, mock(ArtifactCatalogService.class));
        var mixed = json.replace("\"transcripts\":[]", "\"transcripts\":[{\"text\":\"speech\"}]");
        for (var doc : java.util.List.of(json, mixed, json.replace("0.85","0.84"))) {
            var row = new SemanticRow("asset", "digest", "COMPLETE", null, doc, null, null);
            when(repo.findById("asset")).thenReturn(Optional.of(row));
            assertEquals(doc.equals(json) ? PENDING : COMPLETE, reader.status(entry));
            var parsed = AssetObservationReader.observation(entry, row).orElseThrow();
            if (doc.equals(mixed)) assertEquals("speech", AssetObservationReader.searchText(parsed));
            assertEquals(1, parsed.embeddings().size());
        }
        for (String uri : java.util.List.of("s3://bucket/a.png", "frames/a.png", "a.png", "file:///tmp/frame")) {
            var row = new SemanticRow("asset", "digest", "COMPLETE", null,
                    json.replace("/private/file", uri), null, null);
            when(repo.findById("asset")).thenReturn(Optional.of(row));
            assertEquals(PENDING, reader.status(entry));
            assertEquals("", AssetObservationReader.searchText(AssetObservationReader.observation(entry, row).orElseThrow()));
        }
        verify(repo, times(7)).findById("asset");
        verifyNoMoreInteractions(repo);
    }
}
