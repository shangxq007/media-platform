package com.example.platform.social;

import com.example.platform.social.infrastructure.platform.PlatformAdapter;
import org.springframework.context.ApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

public final class PlatformAdapterAssembly {
    private PlatformAdapterAssembly() {}
    public static void assertSingle(ApplicationContext context) {
        assertThat(context.getBeansOfType(PlatformAdapter.class)).hasSize(1);
    }
}
