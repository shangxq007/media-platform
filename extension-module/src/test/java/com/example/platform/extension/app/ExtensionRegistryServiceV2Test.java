package com.example.platform.extension.app;

import com.example.platform.extension.domain.*;
import com.example.platform.extension.runtime.PluginRuntimeProviderBinding;
import com.example.platform.auditcontract.api.AuditPort;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExtensionRegistryServiceV2Test {

    private final ExtensionAuditService auditService = new ExtensionAuditService(mock(AuditPort.class));
    private final ExtensionRegistryService service = new ExtensionRegistryService(auditService);

    @Test
    void shouldRegisterProviderWithTrustLevel() {
        PluginRuntimeProviderBinding ext = createMockProvider("test-provider", "1.0.0");
        service.registerProviderExtension("test-provider", ext, ExtensionTrustLevel.FULLY_TRUSTED, "admin");

        Optional<com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo> info = service.getExtension("test-provider");
        assertTrue(info.isPresent());
        assertEquals("FULLY_TRUSTED", info.get().trustLevel());
        assertEquals("ACTIVE", info.get().status());
    }

    @Test
    void shouldListExtensionsWithTrustLevel() {
        service.registerProviderExtension("prov-1", createMockProvider("prov-1", "1.0.0"),
                ExtensionTrustLevel.FULLY_TRUSTED, "admin");
        service.registerProviderExtension("prov-2", createMockProvider("prov-2", "1.0.0"),
                ExtensionTrustLevel.SEMI_TRUSTED, "admin");

        List<com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo> extensions = service.listExtensions();
        assertEquals(2, extensions.size());
        assertTrue(extensions.stream().anyMatch(e -> e.trustLevel().equals("FULLY_TRUSTED")));
        assertTrue(extensions.stream().anyMatch(e -> e.trustLevel().equals("SEMI_TRUSTED")));
    }

    @Test
    void shouldUnloadAndCallOnUnload() {
        var ext = spy(createMockProvider("test-provider", "1.0.0"));
        service.registerProviderExtension("test-provider", ext, ExtensionTrustLevel.FULLY_TRUSTED, "admin");
        assertTrue(service.unloadExtension("test-provider", "admin"));
        assertFalse(service.unloadExtension("test-provider", "admin"));
        verify(ext, times(1)).onUnload();
        assertTrue(service.activeBinding("test-provider").isEmpty());
        assertTrue(service.getExtension("test-provider").isEmpty());
        assertEquals(2, auditService.getEventsByExtension("test-provider").size());
    }

    @Test
    void shouldUpgradeAndSaveHistory() {
        PluginRuntimeProviderBinding v1 = createMockProvider("test-provider", "1.0.0");
        PluginRuntimeProviderBinding v2 = createMockProvider("test-provider", "2.0.0");

        service.registerProviderExtension("test-provider", v1, ExtensionTrustLevel.SEMI_TRUSTED, "admin");
        service.registerProviderExtension("test-provider", v2, ExtensionTrustLevel.SEMI_TRUSTED, "admin");

        Optional<com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo> info = service.getExtension("test-provider");
        assertTrue(info.isPresent());
        assertEquals("2.0.0", info.get().version());

        List<ExtensionRegistryService.ExtensionVersionRecord> history = service.getVersionHistory("test-provider");
        assertFalse(history.isEmpty());
        assertEquals("1.0.0", history.get(0).version());
    }

    @Test
    void shouldRegisterWithUntrustedLimits() {
        PluginRuntimeProviderBinding ext = createMockProvider("untrusted-ext", "1.0.0");
        service.registerProviderExtension("untrusted-ext", ext, ExtensionTrustLevel.UNTRUSTED, "admin");

        var registration = service.activeBinding("untrusted-ext").orElseThrow();
        assertEquals(ExtensionTrustLevel.UNTRUSTED, registration.trust());
        ExtensionResourceLimits limits = ExtensionResourceLimits.forTrustLevel(registration.trust());
        assertEquals(ExtensionResourceLimits.UNTRUSTED.maxConcurrency(), limits.maxConcurrency());
        assertEquals(ExtensionResourceLimits.UNTRUSTED.maxMemoryMb(), limits.maxMemoryMb());
    }

    private PluginRuntimeProviderBinding createMockProvider(String key, String version) {
        return new PluginRuntimeProviderBinding() {
            public String providerKey() { return key; }
            public String providerType() { return "RENDER"; }
            public String version() { return version; }
            public String inputSchema() { return "{}"; }
            public String outputSchema() { return "{}"; }
            public ExtensionTrustLevel trustLevel() { return ExtensionTrustLevel.FULLY_TRUSTED; }
            public ExtensionResult execute(ExtensionContext ctx, String input) { return ExtensionResult.success("{}"); }
            public boolean isAvailable() { return true; }
            public void onUnload() {}
        };
    }
}
