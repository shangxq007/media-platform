package com.example.platform.analytics.scheduler;

import com.example.platform.analytics.app.UserProfileService;
import com.example.platform.analytics.app.UserSegmentService;
import com.example.platform.analytics.domain.UserProfile;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.function.ToIntFunction;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AnalyticsRebuildJob {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsRebuildJob.class);

    private final UserProfileService profileService;
    private final UserSegmentService segmentService;
    private final Counter profileRebuildCounter;
    private final Counter segmentRebuildCounter;
    private final Timer profileRebuildTimer;
    private final Timer segmentRebuildTimer;
    private final Map<String, Instant> lastRunTimes = new ConcurrentHashMap<>();

    /**
     * Comma-separated list of tenant IDs to rebuild. If empty, rebuilds all tenants from DB.
     * Configured via app.analytics.scheduler.tenants.
     */
    @Value("${app.analytics.scheduler.tenants:}")
    private String configuredTenants;

    public AnalyticsRebuildJob(UserProfileService profileService,
                               UserSegmentService segmentService,
                               MeterRegistry meterRegistry) {
        this.profileService = profileService;
        this.segmentService = segmentService;
        this.profileRebuildCounter = Counter.builder("analytics.scheduler.profiles.rebuilt")
                .description("Number of user profiles rebuilt manually or by scheduler")
                .register(meterRegistry);
        this.segmentRebuildCounter = Counter.builder("analytics.scheduler.segments.rebuilt")
                .description("Number of user segments rebuilt manually or by scheduler")
                .register(meterRegistry);
        this.profileRebuildTimer = Timer.builder("analytics.scheduler.profiles.rebuild.time")
                .description("Time to rebuild tenant profiles")
                .register(meterRegistry);
        this.segmentRebuildTimer = Timer.builder("analytics.scheduler.segments.rebuild.time")
                .description("Time to rebuild tenant segments")
                .register(meterRegistry);
    }

    synchronized void scheduledProfileRebuild() {
        String key = "analytics-profile-rebuild";
        if (!shouldRun(key)) return;
        rebuildAllProfiles();
        lastRunTimes.put(key, Instant.now());
    }

    synchronized void scheduledSegmentRebuild() {
        String key = "analytics-segment-rebuild";
        if (!shouldRun(key)) return;
        rebuildAllSegments();
        lastRunTimes.put(key, Instant.now());
    }

    // Only scheduling resolves a set of tenants. HTTP always supplies one verified tenant.
    int rebuildAllProfiles() {
        return scheduled(this::rebuildProfiles);
    }

    int rebuildAllSegments() {
        return scheduled(this::rebuildSegments);
    }

    private int scheduled(ToIntFunction<String> operation) {
        List<String> tenants = configuredTenants == null || configuredTenants.isBlank()
                ? profileService.listAllTenantIds()
                : java.util.Arrays.stream(configuredTenants.split(",", -1)).map(String::strip).toList();
        int total = 0;
        int failed = 0;
        for (String tenant : new java.util.LinkedHashSet<>(tenants)) {
            try {
                total += operation.applyAsInt(tenant);
            } catch (RuntimeException failure) {
                log.warn("Analytics rebuild failed ({})", failure.getClass().getSimpleName());
                failed++;
            }
        }
        if (failed != 0) throw new IllegalStateException("Incomplete scheduled analytics rebuild");
        return total;
    }

    public int rebuildProfiles(String tenant) {
        if (tenant == null || tenant.isBlank()) throw new IllegalArgumentException("Missing tenant");
        Timer.Sample sample = Timer.start();
        try {
            List<UserProfile> profiles = profileService.listProfilesByTenant(tenant, 10001);
            if (profiles.size() > 10000) throw new IllegalStateException("Incomplete profile selection");
            int rebuilt = 0;
            for (UserProfile profile : profiles) {
                if (!tenant.equals(profile.tenantId())) throw new IllegalStateException("Profile scope mismatch");
                try {
                    profileService.aggregateProfile(tenant, profile.userId());
                    profileRebuildCounter.increment();
                    rebuilt++;
                } catch (RuntimeException failure) {
                    log.warn("Profile rebuild failed ({})", failure.getClass().getSimpleName());
                }
            }
            if (rebuilt != profiles.size()) throw new IllegalStateException("Incomplete profile rebuild");
            return rebuilt;
        } finally {
            sample.stop(profileRebuildTimer);
        }
    }

    public int rebuildSegments(String tenant) {
        if (tenant == null || tenant.isBlank()) throw new IllegalArgumentException("Missing tenant");
        Timer.Sample sample = Timer.start();
        try {
            segmentService.computeNewUsersSegment(tenant, 7);
            segmentService.computeActiveUsersSegment(tenant, 30);
            segmentService.computePowerUsersSegment(tenant, 100);
            segmentService.computeAtRiskUsersSegment(tenant, 30);
            segmentService.computeDormantUsersSegment(tenant, 60);
            segmentService.computeFailedRenderUsersSegment(tenant, 3);
            segmentRebuildCounter.increment(6);
            return 6;
        } finally {
            sample.stop(segmentRebuildTimer);
        }
    }

    private boolean shouldRun(String jobKey) {
        Instant lastRun = lastRunTimes.get(jobKey);
        if (lastRun == null) return true;
        return lastRun.isBefore(Instant.now().minusSeconds(3600));
    }

    public Map<String, Object> status() {
        return Map.of(
                "lastProfileRebuild", lastRunTimes.getOrDefault("analytics-profile-rebuild", Instant.EPOCH).toString(),
                "lastSegmentRebuild", lastRunTimes.getOrDefault("analytics-segment-rebuild", Instant.EPOCH).toString()
        );
    }
}
