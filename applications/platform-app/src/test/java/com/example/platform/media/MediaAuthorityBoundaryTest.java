package com.example.platform.media;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MediaAuthorityBoundaryTest {
    static boolean prohibitedRenderSource(String source) {
        return source.contains("com.example.platform.media.api.MediaAssets")
                || source.contains("com.example.platform.media.api.Asset")
                || source.contains("com.example.platform.media.app.")
                || source.contains("com.example.platform.media.infrastructure.")
                || source.matches("(?s).*(?:insertInto|update|deleteFrom)\\s*\\(\\s*MEDIA_ASSET\\b.*")
                || source.matches("(?is).*\\b(?:insert\\s+into|update|delete\\s+from)\\s+media_asset\\b.*");
    }
    @Test void renderUsesPublicMediaAndHasNoMediaAssetWriter() throws Exception {
        Path root=Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("modules/rendering/render-module"))) root = root.getParent();
        Path source=root.resolve("modules/rendering/render-module/src/main/java");
        try(var files=Files.walk(source)) {
            for(Path file:files.filter(p->p.toString().endsWith(".java")).toList())
                assertFalse(prohibitedRenderSource(Files.readString(file)),file.toString());
        }
        assertFalse(Files.exists(source.resolve("com/example/platform/render/infrastructure/asset/AssetRepository.java")));
        assertThrows(ClassNotFoundException.class,()->Class.forName("com.example.platform.render.domain.asset.Asset"));
    }
    @Test void guardsRejectReintroducedForeignWritesAndImplementationImports() {
        for(String source:List.of("dsl.insertInto(MEDIA_ASSET)","dsl.update(MEDIA_ASSET)","dsl.deleteFrom(MEDIA_ASSET)",
                "jdbc.update(\"delete from media_asset where id=?\")", "import com.example.platform.media.app.MediaAssetRepository;",
                "import com.example.platform.media.infrastructure.persistence.JooqMediaAssetRepository;"))
            assertTrue(prohibitedRenderSource(source),source);
        assertTrue(prohibitedRenderSource("import com.example.platform.media.api.MediaAssets;"));
        assertTrue(prohibitedRenderSource("import com.example.platform.media.api.Asset;"));
        assertFalse(prohibitedRenderSource("import com.example.platform.media.domain.stream.MediaStreamId;"));
    }
    static boolean foreignMediaImplementation(String source) {
        return source.contains("com.example.platform.media.api.MediaAssets")
                || source.contains("com.example.platform.media.api.Asset")
                || source.contains("com.example.platform.media.app.") || source.contains("com.example.platform.media.infrastructure.");
    }
    @Test void timelineDependsOnlyOnPublishedMediaContracts() throws Exception {
        Path root=Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("modules/editing/timeline-module"))) root = root.getParent();
        try(var files=Files.walk(root.resolve("modules/editing/timeline-module/src/main/java"))) {
            for(Path file:files.filter(p->p.toString().endsWith(".java")).toList())
                assertFalse(foreignMediaImplementation(Files.readString(file)),file.toString());
        }
        assertTrue(foreignMediaImplementation("import com.example.platform.media.app.MediaAssetRepository;"));
        assertTrue(foreignMediaImplementation("import com.example.platform.media.app.MediaStreamRepository;"));
        assertFalse(foreignMediaImplementation("import com.example.platform.media.domain.stream.MediaStream;"));
        for (String type : List.of("api.Asset", "api.MediaAssets", "api.MediaStreamQueries", "app.MediaStreamRepository",
                "infrastructure.persistence.JooqMediaStreamRepository"))
            assertThrows(ClassNotFoundException.class, () -> Class.forName("com.example.platform.media." + type));
    }
}
