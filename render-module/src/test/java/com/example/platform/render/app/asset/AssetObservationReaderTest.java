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
}
