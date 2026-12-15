package com.example.platform.cloudresource;

import com.example.platform.cloudresource.domain.CloudResourceProvider;
import org.springframework.context.ApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

public final class CloudResourceProviderAssembly {
    private CloudResourceProviderAssembly() {}
    public static void assertSingle(ApplicationContext context) {
        assertThat(context.getBeansOfType(CloudResourceProvider.class)).hasSize(1);
    }
}
