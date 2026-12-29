package com.example.platform.extension.app;

import com.example.platform.extension.domain.*;
import com.example.platform.extension.runtime.PluginRuntimeProviderBinding;
import com.example.platform.auditcontract.api.AuditPort;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExtensionRegistryServiceTest {

    private final ExtensionAuditService auditService = new ExtensionAuditService(mock(AuditPort.class));
    private final ExtensionRegistryService service = new ExtensionRegistryService(auditService);

    @Test
    void shouldRegisterProviderExtension() {
        PluginRuntimeProviderBinding extension = createMockProvider("test-provider", "1.0.0");
        service.registerProviderExtension("test-provider", extension, ExtensionTrustLevel.FULLY_TRUSTED, "admin");

        Optional<com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo> info = service.getExtension("test-provider");
        assertTrue(info.isPresent());
        assertEquals("1.0.0", info.get().version());
        assertEquals("PROVIDER", info.get().category());
    }

    @Test
    void onlyRegisteredProvidersCanAppearInTheCatalog() {
        assertTrue(service.listExtensions().isEmpty());
        for (var key : List.of("prov-1", "prov-2", "prov-3")) {
            service.registerProviderExtension(key, createMockProvider(key, "1.0.0"),
                    ExtensionTrustLevel.FULLY_TRUSTED, "admin");
        }
        var entries = service.listExtensions();
        assertEquals(3, entries.size());
        assertTrue(entries.stream().allMatch(e -> e.category().equals("PROVIDER")));
        assertThrows(UnsupportedOperationException.class, entries::clear);
    }

    @Test
    void shouldUnloadExtension() {
        service.registerProviderExtension("test-provider", createMockProvider("test-provider", "1.0.0"), ExtensionTrustLevel.FULLY_TRUSTED, "admin");
        assertTrue(service.getExtension("test-provider").isPresent());

        boolean unloaded = service.unloadExtension("test-provider", "admin");
        assertTrue(unloaded);
        assertTrue(service.getExtension("test-provider").isEmpty());
    }

    @Test
    void shouldReturnFalseWhenUnloadingNonExistentExtension() {
        boolean unloaded = service.unloadExtension("non-existent", "admin");
        assertFalse(unloaded);
    }

    @Test
    void shouldUpgradeExtensionAndSaveHistory() {
        PluginRuntimeProviderBinding v1 = createMockProvider("test-provider", "1.0.0");
        PluginRuntimeProviderBinding v2 = createMockProvider("test-provider", "2.0.0");

        service.registerProviderExtension("test-provider", v1, ExtensionTrustLevel.SEMI_TRUSTED, "admin");
        service.registerProviderExtension("test-provider", v2, ExtensionTrustLevel.SEMI_TRUSTED, "admin");

        Optional<com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo> info = service.getExtension("test-provider");
        assertTrue(info.isPresent());
        assertEquals("2.0.0", info.get().version());

        List<ExtensionRegistryService.ExtensionVersionRecord> history = service.getVersionHistory("test-provider");
        assertFalse(history.isEmpty());
    }

    @Test
    void readingHistoryNeverReplacesTheActiveInstanceOrEmitsRollback() {
        var first = createMockProvider("test-provider", "1.0.0");
        var current = createMockProvider("test-provider", "2.0.0");
        service.registerProviderExtension("test-provider", first, ExtensionTrustLevel.SEMI_TRUSTED, "admin");
        service.registerProviderExtension("test-provider", current, ExtensionTrustLevel.SEMI_TRUSTED, "admin");
        var versions = service.getVersionHistory("test-provider");
        assertEquals(List.of("1.0.0"), versions.stream().map(ExtensionRegistryService.ExtensionVersionRecord::version).toList());
        assertThrows(UnsupportedOperationException.class, versions::clear);
        assertTrue(service.getVersionHistory("unknown").isEmpty());
        assertSame(current, service.activeBinding("test-provider").orElseThrow().instance());
        assertEquals("2.0.0", service.getExtension("test-provider").orElseThrow().version());
        assertTrue(auditService.getEventsByExtension("test-provider").stream()
                .allMatch(event -> event.eventType().equals("EXTENSION_REGISTERED")));
    }

    @Test
    void shouldThrowOnNullKey() {
        assertThrows(IllegalArgumentException.class, () ->
                service.registerProviderExtension(null, createMockProvider("x", "1.0"), ExtensionTrustLevel.FULLY_TRUSTED, "admin"));
    }

    @Test
    void shouldThrowOnEmptyKey() {
        assertThrows(IllegalArgumentException.class, () ->
                service.registerProviderExtension("", createMockProvider("x", "1.0"), ExtensionTrustLevel.FULLY_TRUSTED, "admin"));
    }

    @Test
    void shouldThrowOnNullExtension() {
        assertThrows(IllegalArgumentException.class, () ->
                service.registerProviderExtension("test", null, ExtensionTrustLevel.FULLY_TRUSTED, "admin"));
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
