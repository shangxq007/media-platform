package com.example.platform.production;

import com.example.platform.app.AppCorsProperties;
import com.example.platform.billing.infrastructure.SubscriptionJdbcRepository;
import com.example.platform.policy.featureflag.FeatureFlagJdbcStore;
import com.example.platform.security.JwtProperties;
import com.example.platform.production.PlatformRuntimeProperties;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(JwtProperties.class)
public class ProductionSafetyValidator {

    private final Environment environment;
    private final PlatformRuntimeProperties runtimeProperties;
    private final JwtProperties jwtProperties;
    private final AppCorsProperties corsProperties;
    private final org.springframework.beans.factory.ObjectProvider<SubscriptionJdbcRepository> subscriptionStore;
    private final org.springframework.beans.factory.ObjectProvider<FeatureFlagJdbcStore> featureFlagStore;

    public ProductionSafetyValidator(
            Environment environment,
            PlatformRuntimeProperties runtimeProperties,
            JwtProperties jwtProperties,
            AppCorsProperties corsProperties,
            @Qualifier("subscriptionJdbcRepository") org.springframework.beans.factory.ObjectProvider<SubscriptionJdbcRepository> subscriptionStore,
            @Qualifier("featureFlagJdbcStore") org.springframework.beans.factory.ObjectProvider<FeatureFlagJdbcStore> featureFlagStore) {
        this.environment = environment;
        this.runtimeProperties = runtimeProperties;
        this.jwtProperties = jwtProperties;
        this.corsProperties = corsProperties;
        this.subscriptionStore = subscriptionStore;
        this.featureFlagStore = featureFlagStore;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void validateProductionReadiness() {
        if (!runtimeProperties.isProductionChecksEnabled()) {
            return;
        }
        List<String> errors = new ArrayList<>();

        if (hasProfile("dev")) {
            errors.add("spring profile 'dev' must not be active in production");
        }
        if (!getBool("app.security.enabled", false)) {
            errors.add("app.security.enabled must be true");
        }
        if (!getBool("app.security.oauth2.enabled", false)) {
            errors.add("app.security.oauth2.enabled must be true in production (OIDC is the canonical authentication authority)");
        }
        if (getBool("app.security.oauth2.legacy-hmac-jwt-enabled", false)) {
            errors.add("legacy HMAC JWT is not permitted in production");
        }
        if (jwtProperties.usesInsecureDefault()) {
            errors.add("APP_JWT_SECRET must be set to a strong secret (not blank or dev default)");
        }
        if (corsProperties.hasWildcardOriginWithCredentials()) {
            errors.add("app.security.cors must not use wildcard origins when allow-credentials is true");
        }
        if (!getBool("spring.flyway.enabled", false)) {
            errors.add("spring.flyway.enabled must be true");
        }

        String dsUrl = environment.getProperty("spring.datasource.url", "");
        if (dsUrl.isBlank() || dsUrl.toLowerCase().contains(":h2:")) {
            errors.add("spring.datasource.url must be PostgreSQL (H2 is dev-only)");
        }

        String aiProvider = environment.getProperty("app.ai.default-provider", "stubChatProvider");
        if (aiProvider == null || aiProvider.isBlank() || aiProvider.contains("stub")) {
            errors.add("app.ai.default-provider must not be a stub provider in production");
        }

        if (featureFlagStore.getIfAvailable() == null) {
            errors.add("FeatureFlagJdbcStore bean required (feature flags must persist to database)");
        }

        if (subscriptionStore.getIfAvailable() == null) {
            errors.add("SubscriptionJdbcRepository required (billing subscriptions must use JDBC authority)");
        }

        if (!errors.isEmpty()) {
            throw new IllegalStateException(
                    "Production safety validation failed:\n- " + String.join("\n- ", errors));
        }
    }

    private boolean hasProfile(String profile) {
        return Arrays.asList(environment.getActiveProfiles()).contains(profile);
    }

    private boolean getBool(String key, boolean defaultValue) {
        return environment.getProperty(key, Boolean.class, defaultValue);
    }
}
