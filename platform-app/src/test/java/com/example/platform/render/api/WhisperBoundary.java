package com.example.platform.render.api;

import com.example.platform.render.infrastructure.asset.provider.WhisperAsrProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;

public final class WhisperBoundary {
    private WhisperBoundary() {}

    public static ApplicationContextRunner install(ApplicationContextRunner runner) {
        return runner.withBean(WhisperAsrProvider.class);
    }

    public static void assertMissingDirectory(org.springframework.context.ApplicationContext context) {
        assertThatThrownBy(() -> context.getBean(WhisperAsrProvider.class)
    .transcribe("unused.wav", "base", "en", "job", "task"))
    .isInstanceOf(IllegalStateException.class).hasMessageContaining("Explicit working directory");
    }
}
