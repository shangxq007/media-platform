package com.example.platform.config.render;

import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.SourceStreamEvidence;
import com.example.platform.execution.planning.PictureProcessing.DisplayGrid;
import com.example.platform.shared.time.MediaTime;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RenderSourceArtifactsGridTest {
    @Test
    void nativeGridSurvivesEitherOddAxisAndSparseHistoricalFacts() {
        for (var grid : new DisplayGrid[]{new DisplayGrid(427, 180), new DisplayGrid(320, 241), new DisplayGrid(321, 241)}) {
            var raster = new ArtifactSourceFacts.NativePictureRaster(grid.width(), grid.height(), true);
            assertEquals(grid, RenderSourceArtifacts.intermediateGrid(stream(raster, null), false, "odd"));
            assertEquals(grid, RenderSourceArtifacts.intermediateGrid(stream(null, evidence(grid, "1:1")), false, "odd"));
        }
        var even = new ArtifactSourceFacts.NativePictureRaster(320, 240, true);
        assertNull(RenderSourceArtifacts.intermediateGrid(stream(even, null), false, "even"));
    }

    @Test
    void transformedDisplayUsesItsOwnGridAndUnexecutableOddGeometryFailsAtBinding() {
        var nativeOdd = new ArtifactSourceFacts.NativePictureRaster(321, 240, false);
        var transformed = new DisplayGrid(428, 240);
        assertEquals(transformed, RenderSourceArtifacts.intermediateGrid(
                stream(nativeOdd, evidence(transformed, "4:3")), true, "anamorphic"));
        for (var raster : new ArtifactSourceFacts.NativePictureRaster[]{
                nativeOdd, new ArtifactSourceFacts.NativePictureRaster(1921, 240, true)}) {
            var rejection = assertThrows(RevisionRenderPlanningAndBindingService.SemanticRejection.class,
                    () -> RenderSourceArtifacts.intermediateGrid(stream(raster, null), false, "clip-one"));
            assertEquals("SOURCE_DISPLAY_UNSUPPORTED", rejection.code);
            assertTrue(rejection.getMessage().contains("clip-one"));
        }
    }

    private static ArtifactSourceFacts.Stream stream(ArtifactSourceFacts.NativePictureRaster raster, SourceStreamEvidence evidence) {
        return new ArtifactSourceFacts.Stream("v0", ArtifactSourceFacts.Kind.VIDEO, MediaTime.parse("1/1"), null,
                false, null, null, null, raster, evidence);
    }

    private static SourceStreamEvidence evidence(DisplayGrid grid, String sar) {
        return new SourceStreamEvidence("source-observation-v2", 0, "1/24", 0L, "0", sar, 0, null,
                grid.width(), grid.height(), null, null, null, null, null, null, null, null);
    }
}
