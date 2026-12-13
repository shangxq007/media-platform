package com.example.platform.render.api;

import com.example.platform.render.app.RenderSurfaceAuthorization;
import com.example.platform.render.app.clientexport.ClientExportService;
import com.example.platform.render.infrastructure.clientexport.ClientExportSessionRepository;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only session fixture. No upload, commercial admission or media storage is used. */
public final class ClientExportReadFixture {
    private ClientExportReadFixture() {}

    public static ClientExportController create(JdbcTemplate db, RenderSurfaceAuthorization authorization) {
        var read = new ClientExportService(System.getProperty("java.io.tmpdir"),
                new ClientExportSessionRepository(db), null, null);
        return new ClientExportController(read, authorization);
    }
}
