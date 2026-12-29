package com.example.platform.bmfprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.platform.providerplugin.InProcessProviderPlugins;
import com.example.platform.providerplugin.ProviderPluginCatalog;
import com.example.platform.providerplugin.ProviderPluginLoadException;
import java.util.List;
import org.junit.jupiter.api.Test;

class BmfProviderPluginTest {

    @Test
    void bridgeContributesExactlyOnePinnedProvider() {
        var extension = new BmfProviderExtension();
        var catalog = new ProviderPluginCatalog();
        assertThat(catalog.find(extension.providerBindingPin())).isEmpty();
        assertThat(InProcessProviderPlugins.catalogWith(catalog, List.of(extension))).isSameAs(catalog);
        assertThat(catalog.find(extension.providerBindingPin())).containsSame(extension);
        assertThatThrownBy(() -> InProcessProviderPlugins.catalogWith(catalog, List.of(new BmfProviderExtension())))
                .isInstanceOf(ProviderPluginLoadException.class)
                .hasMessageContaining("DUPLICATE_PLUGIN_ID_VERSION");
        assertThat(catalog.contributions()).containsExactly(extension);
        assertThat(catalog.find(extension.providerBindingPin())).containsSame(extension);
    }
}
