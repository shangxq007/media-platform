package com.example.platform.social.app;

import com.example.platform.social.api.dto.ConnectedPlatformResponse;
import com.example.platform.social.infrastructure.persistence.ConnectedPlatformRepository;
import com.example.platform.social.infrastructure.platform.PlatformAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Locale;

@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "app.social-publish", name = "enabled", havingValue = "true")
public class PlatformAuthService {
    private static final Logger log = LoggerFactory.getLogger(PlatformAuthService.class);

    private final ConnectedPlatformRepository platformRepository;
    private final Map<String, PlatformAdapter> adapterByPlatform;

    public PlatformAuthService(ConnectedPlatformRepository platformRepository, List<PlatformAdapter> adapters) {
        this.platformRepository = platformRepository;
        this.adapterByPlatform = adapters.stream().collect(
                java.util.stream.Collectors.toMap(a -> a.platform().name(), a -> a));
    }

    public ConnectedPlatformResponse connectPlatform(String tenantId, String userId, String platform, String authCode) {
        log.info("PlatformAuthService: connecting platform={} for user={}", platform, userId);
        String canonicalPlatform = platform.toUpperCase(Locale.ROOT);
        PlatformAdapter adapter = adapterByPlatform.get(canonicalPlatform);
        if (adapter == null) {
            throw new IllegalArgumentException("Unsupported platform: " + platform);
        }

        throw new UnsupportedOperationException("Provider account authorization is not implemented; no account was connected");
    }

    public void disconnectPlatform(String tenantId, String userId, String platform) {
        if (!platformRepository.disconnectUniqueUnbound(tenantId, userId, platform.toUpperCase(Locale.ROOT))) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Expected a single unbound account");
        }
    }
}
