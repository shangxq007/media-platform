package com.example.platform.config;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import com.example.platform.config.providerinteroperability.ProviderInteroperabilityConfiguration;
import com.example.platform.config.providerinteroperability.ProviderInteroperabilityAuthority;

/** Install the same configuration as the API, without exporting its implementation. */
@org.springframework.context.annotation.Import(
        com.example.platform.config.providerinteroperability.ProviderInteroperabilityConfiguration.class)
public class InteroperabilityBootstrap {
    public static void verifyCombined() {
        // P2-F: the Phase 1 authority carries no role condition, so it is injectable under COMBINED.
        new ApplicationContextRunner()
                .withUserConfiguration(ProviderInteroperabilityConfiguration.class)
                .withPropertyValues(
                        "platform.runtime.role=COMBINED",
                        "platform.provider-interoperability.format=p25a.provider-interoperability.v1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ProviderInteroperabilityAuthority.class);
                    assertThat(context.getBean(ProviderInteroperabilityAuthority.class).declarations())
                            .isEmpty();
                });
    }
}
