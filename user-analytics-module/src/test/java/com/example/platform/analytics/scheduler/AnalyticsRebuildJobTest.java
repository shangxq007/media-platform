package com.example.platform.analytics.scheduler;

import com.example.platform.analytics.app.UserProfileService;
import com.example.platform.analytics.app.UserSegmentService;
import com.example.platform.analytics.domain.*;
import com.example.platform.analytics.infrastructure.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AnalyticsRebuildJobTest {

    private AnalyticsRebuildJob job;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private InMemoryUserProfileRepository profileRepository;
    private InMemoryUserBehaviorEventRepository eventRepository;
    private InMemoryUserSegmentRepository segmentRepository;

    @BeforeEach
    void setUp() {
        profileRepository = new InMemoryUserProfileRepository();
        eventRepository = new InMemoryUserBehaviorEventRepository();
        segmentRepository = new InMemoryUserSegmentRepository();
        UserProfileService profileService = new UserProfileService(profileRepository, eventRepository);
        UserSegmentService segmentService = new UserSegmentService(segmentRepository, profileRepository, eventRepository);
        job = new AnalyticsRebuildJob(profileService, segmentService, meters);
    }

    @Test
    void rebuildAllProfilesReturnsZeroWhenEmpty() {
        int count = job.rebuildAllProfiles();
        assertEquals(0, count);
    }

    @Test
    void rebuildAllSegmentsReturnsAtLeastFive() {
        // Insert sample profiles so resolveTargetTenants() finds tenants
        for (int i = 0; i < 3; i++) {
            profileRepository.save(new UserProfile("prof-" + i, "tenant-" + i, "user-" + i,
                    null, java.util.Set.of(), Map.of(), Map.of(), 0, 0,
                    Instant.now(), Instant.now(), Instant.now()));
        }
        int count = job.rebuildAllSegments();
        assertTrue(count >= 5, "Should compute at least 5 default segments, got: " + count);
    }

    @Test
    void rebuildSegmentsIsIdempotent() {
        profileRepository.save(profile("tenant-a", "user-a"));
        int first = job.rebuildAllSegments();
        assertEquals(6, first);
        assertEquals(6, segmentRepository.findByTenantId("tenant-a").size());
        int second = job.rebuildAllSegments();
        assertEquals(first, second);
    }

    @Test
    void rebuildProfilesAfterEventIngestion() {
        eventRepository.save(new UserBehaviorEvent("evt-1", "tenant-1", "user-1",
                "page_view", "view", "dashboard", null, Map.of(), Instant.now()));
        profileRepository.save(new UserProfile("prof-1", "tenant-1", "user-1", null,
                java.util.Set.of(), Map.of(), Map.of(), 0, 0,
                Instant.now(), Instant.now(), Instant.now()));

        int count = job.rebuildAllProfiles();
        assertTrue(count >= 1);
        assertEquals("prof-1", profileRepository.findByTenantIdAndUserId("tenant-1", "user-1").orElseThrow().profileId());
    }

    private static UserProfile profile(String tenant, String member) {
        return new UserProfile("prof-" + member, tenant, member, "existing",
                java.util.Set.of(), Map.of(), Map.of(), 0, 0, Instant.now(), Instant.now(), Instant.now());
    }

    @Test
    void schedulingCountsEachSegmentOnceAndKeepsTheSixExistingDefinitions() {
        profileRepository.save(profile("tenant-a", "user-a"));
        profileRepository.save(profile("tenant-b", "user-b"));
        job.scheduledSegmentRebuild();
        job.scheduledSegmentRebuild();
        assertEquals(12.0, meters.get("analytics.scheduler.segments.rebuilt").counter().count());
        assertEquals(6, segmentRepository.findByTenantId("tenant-a").size());
        assertEquals(6, segmentRepository.findByTenantId("tenant-b").size());
        assertNotEquals(Instant.EPOCH.toString(), job.status().get("lastSegmentRebuild"));
    }

    @Test
    void partialWorkIsCountedButNeverReportedAsComplete() {
        var profiles = mock(UserProfileService.class);
        var task = new AnalyticsRebuildJob(profiles, mock(UserSegmentService.class), meters);
        when(profiles.listAllTenantIds()).thenReturn(java.util.List.of("a", "b"));
        when(profiles.listProfilesByTenant("a", 10001)).thenReturn(
                java.util.List.of(profile("a", "ok"), profile("a", "bad")));
        when(profiles.listProfilesByTenant("b", 10001)).thenReturn(java.util.List.of(profile("b", "ok")));
        when(profiles.aggregateProfile("a", "bad")).thenThrow(new IllegalStateException("failed"));
        assertThrows(IllegalStateException.class, () -> task.rebuildProfiles("a"));
        verify(profiles, never()).listAllTenantIds();
        assertThrows(IllegalStateException.class, task::scheduledProfileRebuild);
        verify(profiles).aggregateProfile("b", "ok");
        assertEquals(3.0, meters.get("analytics.scheduler.profiles.rebuilt").counter().count());
        assertEquals(Instant.EPOCH.toString(), task.status().get("lastProfileRebuild"));
    }

    @Test
    void scopeMismatchOrTruncationCannotTriggerWrites() {
        var profiles = mock(UserProfileService.class);
        var task = new AnalyticsRebuildJob(profiles, mock(UserSegmentService.class), meters);
        when(profiles.listProfilesByTenant("a", 10001))
                .thenReturn(java.util.List.of(profile("b", "other")))
                .thenReturn(java.util.Collections.nCopies(10001, profile("a", "ok")));
        assertThrows(IllegalStateException.class, () -> task.rebuildProfiles("a"));
        assertThrows(IllegalStateException.class, () -> task.rebuildProfiles("a"));
        assertThrows(IllegalArgumentException.class, () -> task.rebuildSegments(" "));
        verify(profiles, never()).aggregateProfile(anyString(), anyString());
    }

    @Test
    void memorySeparatesAmbiguousKeysAndRejectsSegmentReassignment() {
        var habits = new InMemoryUserHabitsRepository();
        for (String tenant : java.util.List.of("a", "a:b")) {
            String user = tenant.equals("a") ? "b:c" : "c";
            profileRepository.save(profile(tenant, user));
            habits.save(new UserHabits(tenant, user, Map.of(), Map.of(), java.util.List.of(),
                    java.util.List.of(), 0.0, "0", "0", 0, Instant.now()));
        }
        assertEquals("a", profileRepository.findByTenantIdAndUserId("a", "b:c").orElseThrow().tenantId());
        assertEquals("a", habits.findByTenantIdAndUserId("a", "b:c").orElseThrow().tenantId());
        var original = new UserSegment("same", "a", "active", "desc", Map.of(), java.util.List.of(), 0, Instant.now());
        segmentRepository.save(original);
        assertThrows(IllegalStateException.class, () -> segmentRepository.save(new UserSegment(
                "same", "b", "other", "desc", Map.of(), java.util.List.of(), 0, Instant.now())));
        assertEquals(original, segmentRepository.findByTenantIdAndSegmentId("a", "same").orElseThrow());
        assertTrue(segmentRepository.findByTenantIdAndSegmentId("b", "same").isEmpty());
    }

    @Test
    void statusReturnsTimestamps() {
        Map<String, Object> status = job.status();
        assertNotNull(status.get("lastProfileRebuild"));
        assertNotNull(status.get("lastSegmentRebuild"));
    }
}
