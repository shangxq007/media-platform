package com.example.platform.remoterender.app;

import com.example.platform.providerplugin.ProviderPluginCatalog;
import com.example.platform.providerplugin.ProviderPluginHost;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RemoteWorkerRuntimeConfigurationTest {
    @Test void invalidSettingsFailBeforeAllocatingAWorkspace(@TempDir Path temp) {
        var root = temp.resolve("worker");
        var host = mock(ProviderPluginHost.class);
        when(host.catalog()).thenReturn(new ProviderPluginCatalog());
        var config = new RemoteWorkerRuntimeConfiguration();
        var env = new MockEnvironment().withProperty("app.remote-worker.runtime-id", "worker")
                .withProperty("app.remote-worker.incarnation-id", "generation-1")
                .withProperty("app.remote-worker.runtime-kind", "REMOTE_RUNTIME")
                .withProperty("app.remote-worker.workspace-root", root.toString());
        env.setProperty("app.remote-worker.timeout", "PT0S");
        assertThrows(IllegalArgumentException.class, () -> config.remoteRenderService(host, env));
        env.setProperty("app.remote-worker.timeout", "PT5S");
        env.setProperty("app.remote-worker.capture-bytes", "-1");
        assertThrows(IllegalArgumentException.class, () -> config.remoteRenderService(host, env));
        env.setProperty("app.remote-worker.capture-bytes", "1024");
        env.setProperty("app.remote-worker.font", temp.resolve("absent").toString());
        assertThrows(IllegalStateException.class, () -> config.remoteRenderService(host, env));
        assertFalse(Files.exists(root));
    }
}
