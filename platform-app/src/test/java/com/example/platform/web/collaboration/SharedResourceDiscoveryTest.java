package com.example.platform.web.collaboration;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SharedResourceDiscoveryTest {
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SharedResourceJdbcRepository grants =
            new SharedResourceJdbcRepository(jdbc, Clock.fixed(now, ZoneOffset.UTC));

    @Test
    void expiryIsExclusiveForBothRecipientListAndDelegatedAction() {
        for (int offset : new int[]{-1, 0, 1}) {
            var row = new SharedResourceJdbcRepository.SharedResourceGrant(
                    "g", "t", "project", "p", "Project", null, "ACTIVE", "owner", "recipient",
                    "WRITE", "ACTIVE", now.minusSeconds(10), now.plusNanos(offset));
            when(jdbc.query(anyString(), org.mockito.ArgumentMatchers
                    .<RowMapper<SharedResourceJdbcRepository.SharedResourceGrant>>any(), any(Object[].class)))
                    .thenReturn(List.of(row));
            assertEquals(offset > 0, !grants.findActiveForRecipient("t", "recipient").isEmpty());
            assertEquals(offset > 0, grants.hasActiveGrant("t", "recipient", "project", "p", "edit"));
            assertFalse(grants.hasActiveGrant("t", "recipient", "project", "p", "admin"));
        }
    }

    @Test
    void absentProviderHasNeitherProjectsNorAccess() {
        var service = new SharedResourceService(Optional.empty(), Optional::empty,
                mock(com.example.platform.identity.app.UserRepository.class),
                mock(com.example.platform.identity.api.project.ProjectReadQuery.class), Optional.empty());
        assertEquals(0, service.listSharedResources("t", "user").get("totalShared"));
        assertFalse(new SharedResourceCollaborationAccessAdapter(Optional.empty())
                .hasSharedAccess("t", "user", "project", "p", "read"));
    }

    @Test
    void failureOfAnInstalledProviderIsNotAnEmptyShareList() {
        var provider = mock(SharedResourceJdbcRepository.class);
        when(provider.findActiveForRecipient("t", "user")).thenThrow(new IllegalStateException());
        var service = new SharedResourceService(Optional.of(provider), Optional::empty,
                mock(com.example.platform.identity.app.UserRepository.class),
                mock(com.example.platform.identity.api.project.ProjectReadQuery.class), Optional.empty());
        assertThrows(IllegalStateException.class, () -> service.listSharedResources("t", "user"));
    }
}
