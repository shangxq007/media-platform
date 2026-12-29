package com.example.platform.social.infrastructure.persistence;

import com.example.platform.social.domain.PostAnalytics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PostAnalyticsRepository {

    private final JdbcTemplate jdbc;

    public PostAnalyticsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PostAnalytics save(PostAnalytics analytics) {
        String sql = """
                INSERT INTO publication.social_post_analytics (id, post_id, platform_type, impressions, reach, likes,
                    comments, shares, clicks, fetched_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        jdbc.update(sql,
                analytics.id(), analytics.postId(), analytics.platformType(),
                analytics.impressions(), analytics.reach(), analytics.likes(),
                analytics.comments(), analytics.shares(), analytics.clicks(),
                utc(analytics.fetchedAt()), utc(analytics.createdAt()));
        return analytics;
    }

    private static java.time.LocalDateTime utc(java.time.Instant value) {
        return value == null ? null : java.time.LocalDateTime.ofInstant(value, java.time.ZoneOffset.UTC);
    }
}
