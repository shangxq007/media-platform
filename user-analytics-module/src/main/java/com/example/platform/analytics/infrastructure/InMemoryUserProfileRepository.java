package com.example.platform.analytics.infrastructure;

import com.example.platform.analytics.domain.UserProfile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Repository
@ConditionalOnProperty(prefix = "app.analytics", name = "persistence", havingValue = "memory")
@org.springframework.context.annotation.Profile("(dev | test) & !prod")
public class InMemoryUserProfileRepository implements UserProfileRepository {

    private record Key(String tenant, String user) {}

    private final Map<Key, UserProfile> profiles = new ConcurrentHashMap<>();

    @Override
    public UserProfile save(UserProfile profile) {
        var key = new Key(profile.tenantId(), profile.userId());
        profiles.put(key, profile);
        return profile;
    }

    @Override
    public Optional<UserProfile> findByTenantIdAndUserId(String tenantId, String userId) {
        var key = new Key(tenantId, userId);
        return Optional.ofNullable(profiles.get(key));
    }

    @Override
    public List<UserProfile> findByTenantId(String tenantId, int limit) {
        return profiles.values().stream()
                .filter(p -> p.tenantId().equals(tenantId))
                .limit(limit)
                .collect(Collectors.toList());
    }

    @Override
    public long countByTenantId(String tenantId) {
        return profiles.values().stream()
                .filter(p -> p.tenantId().equals(tenantId))
                .count();
    }

    @Override
    public List<String> findAllDistinctTenantIds() {
        return profiles.values().stream()
                .map(UserProfile::tenantId)
                .distinct()
                .collect(Collectors.toList());
    }
}
