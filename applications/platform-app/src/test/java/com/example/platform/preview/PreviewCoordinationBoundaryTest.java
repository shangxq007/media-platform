package com.example.platform.preview;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PreviewCoordinationBoundaryTest {
    static boolean foreignMutation(String source){return source.contains("ProductRuntimeService") || source.contains("StorageFilePort")
            || source.contains("StorageReferenceRepository") || source.contains("ProductRepository") || source.contains("BlobStorage");}
    @Test void controllerDelegatesAndCannotReintroduceWriters() throws Exception {
        Path root=Path.of(System.getProperty("user.dir")).toAbsolutePath();while (root != null && !Files.isDirectory(root.resolve("modules/rendering/render-module"))) root = root.getParent();
        String source=Files.readString(root.resolve("modules/assets/artifact-module/src/main/java/com/example/platform/artifact/api/SourceArtifactContentController.java"));
        assertFalse(foreignMutation(source));assertTrue(source.contains("contents.readProjectSourceArtifact("));
        assertTrue(source.indexOf("projectAuthorization.requireRead(")>=0);
        assertTrue(source.indexOf("projectAuthorization.requireRead(")<source.indexOf("contents.readProjectSourceArtifact("));
        assertFalse(source.contains("@PostMapping"));
        assertThrows(ClassNotFoundException.class,()->Class.forName("com.example.platform.render.api.PreviewMediaUploadController"));
        assertThrows(ClassNotFoundException.class,()->Class.forName("com.example.platform.render.app.preview.PreviewMediaUploadService"));
        for (String type : java.util.List.of("PreviewArtifactQueryService","PreviewArtifactResponse"))
            assertThrows(ClassNotFoundException.class,()->Class.forName("com.example.platform.render.app.product." + type));
        assertTrue(foreignMutation("private ProductRuntimeService products;"));
        assertTrue(foreignMutation("private StorageReferenceRepository references;"));
        assertTrue(foreignMutation("private StorageFilePort files;"));
        assertFalse(source.contains("Continue without Product"));
    }
}
