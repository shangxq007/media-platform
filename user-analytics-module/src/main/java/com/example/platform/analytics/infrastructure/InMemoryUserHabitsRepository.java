package com.example.platform.analytics.infrastructure;

import com.example.platform.analytics.domain.UserHabits;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Repository
@ConditionalOnProperty(prefix = "app.analytics", name = "persistence", havingValue = "memory")
@org.springframework.context.annotation.Profile("(dev | test) & !prod")
public class InMemoryUserHabitsRepository implements UserHabitsRepository {

    private record Key(String tenant, String user) {}

    private final Map<Key, UserHabits> habits = new ConcurrentHashMap<>();

    @Override
    public UserHabits save(UserHabits h) {
        var key = new Key(h.tenantId(), h.userId());
        habits.put(key, h);
        return h;
    }

    @Override
    public Optional<UserHabits> findByTenantIdAndUserId(String tenantId, String userId) {
        var key = new Key(tenantId, userId);
        return Optional.ofNullable(habits.get(key));
    }

    @Override
    public List<UserHabits> findByTenantId(String tenantId, int limit) {
        return habits.values().stream()
                .filter(h -> h.tenantId().equals(tenantId))
                .limit(limit)
                .collect(Collectors.toList());
    }
}
