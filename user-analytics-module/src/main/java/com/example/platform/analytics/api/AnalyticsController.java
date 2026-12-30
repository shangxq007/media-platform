package com.example.platform.analytics.api;

import com.example.platform.analytics.api.dto.*;
import com.example.platform.analytics.app.*;
import com.example.platform.analytics.domain.*;
import com.example.platform.analytics.scheduler.AnalyticsRebuildJob;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    private final BehaviorEventService eventService;
    private final UserProfileService profileService;
    private final UserHabitsService habitsService;
    private final UserSegmentService segmentService;
    private final AnalyticsRebuildJob rebuildJob;
    private final CanonicalActorResolver actors;

    public AnalyticsController(BehaviorEventService eventService,
                               UserProfileService profileService,
                               UserHabitsService habitsService,
                               UserSegmentService segmentService,
                               AnalyticsRebuildJob rebuildJob, CanonicalActorResolver actors) {
        this.eventService = eventService;
        this.profileService = profileService;
        this.habitsService = habitsService;
        this.segmentService = segmentService;
        this.rebuildJob = rebuildJob;
        this.actors = actors;
    }

    @PostMapping("/events")
    public ResponseEntity<UserBehaviorEventResponse> ingestEvent(
            @RequestBody IngestEventRequest request) {
        CanonicalActor actor = member();
        if (!actor.actorId().equals(request.userId())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION);
        }
        UserBehaviorEvent event = eventService.ingestEvent(
                actor.tenantId(), actor.actorId(), request.eventType(),
                request.action(), request.resourceType(), request.resourceId(),
                request.metadata());
        return ResponseEntity.ok(toEventResponse(event));
    }

    @GetMapping("/events")
    public ResponseEntity<List<UserBehaviorEventResponse>> listEvents(
            @RequestParam(defaultValue = "100") int limit, HttpServletRequest caller) {
        String tenantId = administrator(caller);
        List<UserBehaviorEventResponse> responses = eventService.findEventsByTenant(tenantId, limit)
                .stream().map(this::toEventResponse).toList();
        return ResponseEntity.ok(responses);
    }

    @GetMapping("/profiles/{userId}")
    public ResponseEntity<UserProfileResponse> getProfile(
            @PathVariable String userId, HttpServletRequest caller) {
        String tenantId = personalScope(userId, caller);
        UserProfile profile = profileService.aggregateProfile(tenantId, userId);
        return ResponseEntity.ok(toProfileResponse(profile));
    }

    @GetMapping("/profiles")
    public ResponseEntity<List<UserProfileResponse>> listProfiles(
            @RequestParam(defaultValue = "100") int limit, HttpServletRequest caller) {
        String tenantId = administrator(caller);
        List<UserProfileResponse> responses = profileService.listProfilesByTenant(tenantId, limit)
                .stream().map(this::toProfileResponse).toList();
        return ResponseEntity.ok(responses);
    }

    @GetMapping("/habits/{userId}")
    public ResponseEntity<UserHabitsResponse> getHabits(
            @PathVariable String userId, HttpServletRequest caller) {
        String tenantId = personalScope(userId, caller);
        UserHabits habits = habitsService.computeHabits(tenantId, userId);
        return ResponseEntity.ok(toHabitsResponse(habits));
    }

    @GetMapping("/segments/{segmentId}")
    public ResponseEntity<UserSegmentResponse> getSegment(
            @PathVariable String segmentId, HttpServletRequest caller) {
        String tenantId = administrator(caller);
        return segmentService.findSegment(tenantId, segmentId)
                .map(this::toSegmentResponse)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/segments")
    public ResponseEntity<List<UserSegmentResponse>> listSegments(HttpServletRequest caller) {
        String tenantId = administrator(caller);
        List<UserSegmentResponse> responses = segmentService.listSegmentsByTenant(tenantId)
                .stream().map(this::toSegmentResponse).toList();
        return ResponseEntity.ok(responses);
    }

    @PostMapping("/segments/active")
    public ResponseEntity<UserSegmentResponse> computeActiveSegment(
            @RequestParam(defaultValue = "30") int activeWithinDays, HttpServletRequest caller) {
        String tenantId = administrator(caller);
        UserSegment segment = segmentService.computeActiveUsersSegment(tenantId, activeWithinDays);
        return ResponseEntity.ok(toSegmentResponse(segment));
    }

    @PostMapping("/internal/rebuild-profiles")
    public ResponseEntity<Map<String, Object>> rebuildProfiles(HttpServletRequest caller) {
        int count = rebuildJob.rebuildProfiles(administrator(caller));
        return ResponseEntity.ok(Map.of("status", "completed", "profilesRebuilt", count));
    }

    @PostMapping("/internal/rebuild-segments")
    public ResponseEntity<Map<String, Object>> rebuildSegments(HttpServletRequest caller) {
        int count = rebuildJob.rebuildSegments(administrator(caller));
        return ResponseEntity.ok(Map.of("status", "completed", "segmentsRebuilt", count));
    }

    @GetMapping("/internal/scheduler-status")
    public ResponseEntity<Map<String, Object>> schedulerStatus(HttpServletRequest caller) {
        administrator(caller);
        return ResponseEntity.ok(rebuildJob.status());
    }

    @PostMapping("/segments/power-users")
    public ResponseEntity<UserSegmentResponse> computePowerUsersSegment(
            @RequestParam(defaultValue = "100") int minActions, HttpServletRequest caller) {
        String tenantId = administrator(caller);
        UserSegment segment = segmentService.computePowerUsersSegment(tenantId, minActions);
        return ResponseEntity.ok(toSegmentResponse(segment));
    }

    private CanonicalActor member() {
        String tenant = TenantContext.get();
        if (tenant == null || tenant.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }
        return actors.resolveCurrentActor()
                .filter(a -> a.actorType() == ActorType.USER && !a.actorId().isBlank()
                        && a.accountId() != null && !a.accountId().isBlank() && tenant.equals(a.tenantId()))
                .orElseThrow(() -> new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION));
    }

    private String personalScope(String userId, HttpServletRequest caller) {
        CanonicalActor actor = member();
        return actor.actorId().equals(userId) ? actor.tenantId() : administrator(actor, caller);
    }

    private String administrator(HttpServletRequest caller) {
        return administrator(member(), caller);
    }

    private static String administrator(CanonicalActor actor, HttpServletRequest caller) {
        if (!Boolean.TRUE.equals(caller.getAttribute("identity.platformAdministrator"))
                || !actor.accountId().equals(caller.getAttribute("identity.accountId"))
                || !actor.tenantId().equals(caller.getAttribute("jwt.tenantId"))) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION);
        }
        String[] hints = caller.getParameterValues("tenantId");
        if (hints != null && (hints.length != 1 || !actor.tenantId().equals(hints[0]))) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION);
        }
        return actor.tenantId();
    }

    private UserBehaviorEventResponse toEventResponse(UserBehaviorEvent event) {
        return new UserBehaviorEventResponse(
                event.eventId(), event.tenantId(), event.userId(),
                event.eventType(), event.action(), event.resourceType(),
                event.resourceId(), event.metadata(), event.occurredAt());
    }

    private UserProfileResponse toProfileResponse(UserProfile profile) {
        return new UserProfileResponse(
                profile.profileId(), profile.tenantId(), profile.userId(),
                profile.preferredLanguages(), profile.featureUsageCounts(),
                profile.actionCounts(), profile.totalSessions(), profile.totalActions(),
                profile.firstSeenAt(), profile.lastActiveAt(), profile.updatedAt());
    }

    private UserHabitsResponse toHabitsResponse(UserHabits habits) {
        return new UserHabitsResponse(
                habits.tenantId(), habits.userId(), habits.dailyActivityBuckets(),
                habits.weeklyActivityPattern(), habits.mostUsedFeatures(),
                habits.mostUsedActions(), habits.averageSessionDepth(),
                habits.peakActivityHour(), habits.peakActivityDay(),
                habits.retentionDays(), habits.computedAt());
    }

    private UserSegmentResponse toSegmentResponse(UserSegment segment) {
        return new UserSegmentResponse(
                segment.segmentId(), segment.tenantId(), segment.name(),
                segment.description(), segment.criteria(), segment.userIds(),
                segment.userCount(), segment.computedAt());
    }
}
