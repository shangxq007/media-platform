package com.example.platform.social;

import com.example.platform.social.infrastructure.platform.PlatformAdapter;
import org.springframework.context.ApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
public class PlatformAdapterAssembly {
    @org.springframework.context.annotation.Bean
    PlatformAdapter unavailableAdapter() {
        var adapter = org.mockito.Mockito.mock(PlatformAdapter.class);
        org.mockito.Mockito.when(adapter.platform()).thenReturn(com.example.platform.social.domain.PlatformType.TWITTER);
        return adapter;
    }

    public static void assertSingle(ApplicationContext context) {
        assertThat(context.getBeansOfType(PlatformAdapter.class)).hasSize(1);
    }
}
