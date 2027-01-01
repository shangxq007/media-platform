package com.example.platform.social.app;

import com.example.platform.social.api.dto.OverviewAnalyticsResponse;
import com.example.platform.social.api.dto.PostAnalyticsResponse;
import com.example.platform.social.domain.PostAnalytics;
import com.example.platform.social.domain.SocialPost;
import com.example.platform.social.infrastructure.persistence.ConnectedPlatformRepository;
import com.example.platform.social.infrastructure.persistence.PostAnalyticsRepository;
import com.example.platform.social.infrastructure.persistence.SocialPostRepository;
import com.example.platform.social.infrastructure.platform.PlatformAdapter;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "app.social-publish", name = "enabled", havingValue = "true")
public class PublishAnalyticsService {
    private final SocialPostReadService reads;
    private final PostAnalyticsRepository analyticsRepository;
    private final SocialPostRepository postRepository;
    private final ConnectedPlatformRepository platformRepository;
    private final PlatformAdapter adapter;

    public PublishAnalyticsService(PostAnalyticsRepository analyticsRepository,
                                    SocialPostRepository postRepository,
                                    ConnectedPlatformRepository platformRepository,
                                    SocialPostReadService reads, PlatformAdapter adapter) {
        this.analyticsRepository = analyticsRepository;
        this.postRepository = postRepository;
        this.platformRepository = platformRepository;
        this.reads = reads;
        this.adapter = adapter;
    }

    public PostAnalyticsResponse getPostAnalytics(String tenantId, String userId, String postId) {
        com.example.platform.shared.web.TenantGuard.assertSameTenant(tenantId);
        SocialPost post = postRepository.findById(postId)
                .filter(p -> tenantId.equals(p.tenantId()) && userId.equals(p.userId()) && p.projectId() != null)
                .orElseThrow(PublishAnalyticsService::notFound);
        reads.requireAccountRead(tenantId, userId, post.projectId(), post.connectedPlatformId(),
                post.connectedPlatformBindingVersion());
        var account = platformRepository.findById(post.connectedPlatformId())
                .filter(a -> tenantId.equals(a.tenantId()) && userId.equals(a.userId()) && "ACTIVE".equals(a.status())
                        && a.bindingVersion() == post.connectedPlatformBindingVersion()
                        && a.platformType().equals(post.platformType().name()) && adapter.platform() == post.platformType())
                .orElseThrow(PublishAnalyticsService::notFound);
        if (post.status() != com.example.platform.social.domain.PostStatus.PUBLISHED
                || post.platformPostId() == null || post.platformPostId().isBlank()
                || account.credentialExpiresAt() != null && !account.credentialExpiresAt().isAfter(java.time.Instant.now())
                || !adapter.validateCredentials(account)) throw notFound();

        var analytics = adapter.fetchAnalytics(post, account);
        if (analytics == null || !postId.equals(analytics.postId()) || !account.platformType().equals(analytics.platformType()))
            throw new IllegalStateException("Mismatched publication metrics");
        reads.requireAccountRead(tenantId, userId, post.projectId(), account.id(), account.bindingVersion());
        return toResponse(analyticsRepository.save(analytics));
    }

    private static org.springframework.web.server.ResponseStatusException notFound() {
        return new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "Publication metrics unavailable");
    }

    public OverviewAnalyticsResponse getOverviewAnalytics(String tenantId, String userId) {
        Map<String, Integer> byPlatform = new HashMap<>();
        Map<String, Integer> byStatus = new HashMap<>();
        int total = 0;
        for (var group : postRepository.counts(tenantId, userId)) {
            if (group.project() != null)
                reads.requireAccountRead(tenantId, userId, group.project(), group.account(), group.version());
            total = Math.addExact(total, group.count());
            byPlatform.merge(group.platform(), group.count(), Math::addExact);
            byStatus.merge(group.status(), group.count(), Math::addExact);
        }
        return new OverviewAnalyticsResponse(total, byStatus.getOrDefault("PUBLISHED", 0),
                byStatus.getOrDefault("FAILED", 0), byStatus.getOrDefault("SCHEDULED", 0), byPlatform, byStatus);
    }

    private PostAnalyticsResponse toResponse(PostAnalytics a) {
        return new PostAnalyticsResponse(
                a.id(), a.postId(), a.platformType(),
                a.impressions(), a.reach(), a.likes(),
                a.comments(), a.shares(), a.clicks(),
                a.fetchedAt(), a.createdAt());
    }
}
