package com.example.platform.identity.app;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.entitlement.api.sharing.GrantLedger;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.app.UserRepository;
import com.example.platform.shared.authorization.CanonicalActor;
import java.util.Optional;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.platform.entitlement.api.collaboration.SharedResourceGrant;
import java.util.List;
import com.example.platform.identity.api.authorization.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.*;
import com.example.platform.entitlement.api.sharing.GrantDatabase;
import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.RowMapper;
import static org.mockito.ArgumentMatchers.*;

/** Identity owns the grant collaborator, including its absence and failure modes. */
public final class SharingScenario {
    private final GrantLedger store = mock(GrantLedger.class);
    private final GrantLedger.ExportParent parent = new GrantLedger.ExportParent("project-one", "ws",
            ShareTarget.Kind.RENDER_JOB, java.util.UUID.randomUUID());

    public SharedResourceService service(CanonicalActorResolver actors, UserRepository users,
                                         ProjectReadQuery projects, AuthorizationDecisionPort authority) {
        return new SharedResourceService(Optional.of(store), actors, users, projects, authority,
                mock(com.example.platform.auditcontract.api.AuditPort.class));
    }

    public BoundedSharing options(CanonicalActorResolver actors, AuthorizationDecisionPort authority) {
        return new BoundedSharing(store, actors, authority);
    }

    public void assertUnused() { verifyNoInteractions(store); }
    public void assertNoWrites() { verify(store, never()).save(any(), any()); }
    public void assertSaved(ShareTarget target) { verify(store).save(any(), eq(target)); }
    public void assertDefaults() {
        verify(store, times(2)).save(argThat(grant -> "owner".equals(grant.sharedByUserId())
                && "tenant".equals(grant.tenantId()) && "project".equals(grant.resourceType())
                && "READ".equals(grant.permission()) && grant.expiresAt() == null), any());
    }

    public void readable(ShareTarget projectTarget) {
        when(store.resolve("tenant", ShareTarget.Kind.PROJECT, "project-one")).thenReturn(projectTarget);
    }

    public void exportParents(boolean duplicate) {
        when(store.exportParents("tenant", "export-one")).thenReturn(duplicate ? List.of(parent, parent) : List.of(parent));
    }

    public void existingGrant(ShareTarget target) {
        when(store.resolve("t", target.kind(), "p")).thenReturn(target);
        var row = mock(SharedResourceGrant.class);
        when(row.resourceType()).thenReturn("project");
        when(row.resourceId()).thenReturn("p");
        when(row.sharedWithUserId()).thenReturn("b");
        when(row.permission()).thenReturn("READ");
        when(store.lockOwn("t", "a", "g")).thenReturn(List.of(row));
    }

    public void assertOnlyResolved(ShareTarget target) {
        verify(store, times(3)).resolve("t", target.kind(), "p");
        verify(store, times(2)).lockOwn("t", "a", "g");
        verifyNoMoreInteractions(store);
    }

    public void emptyCurrent() {
        when(store.findManaged("tenant", "member", true, false)).thenReturn(List.of());
    }

    public void assertOnlyCurrent() {
        verify(store).findManaged("tenant", "member", true, false);
        verifyNoMoreInteractions(store);
    }

    public void unavailableHistory() {
        when(store.findManaged("tenant", "member", true, true)).thenThrow(new IllegalStateException("test read"));
    }

    public ShareTarget withdrawal() {
        var target = new ShareTarget(ShareTarget.Kind.PROJECT, "p", "p", "ws",
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
        when(store.resolve("tenant", ShareTarget.Kind.PROJECT, "p")).thenReturn(target);
        var original = mock(SharedResourceGrant.class);
        when(original.sharedWithUserId()).thenReturn("recipient");
        when(original.resourceType()).thenReturn("project");
        when(original.resourceId()).thenReturn("p");
        when(store.lockOwn("tenant", "member", "mine")).thenReturn(List.of(original)).thenReturn(List.of());
        when(store.revokeOwn("tenant", "member", "mine", target)).thenReturn(true);
        return target;
    }

    public void management() {
        when(store.revokeManaged("tenant", "member", "managed")).thenReturn(
                Optional.of(new com.example.platform.entitlement.api.collaboration.SharingRelationships.ManagedObject(
                        "p", "ws")), Optional.empty());
    }

    public void assertSeparateWithdrawals(ShareTarget target) {
        verify(store, times(2)).lockOwn("tenant", "member", "mine");
        verify(store).resolve("tenant", ShareTarget.Kind.PROJECT, "p");
        verify(store).revokeOwn("tenant", "member", "mine", target);
        verify(store, times(2)).revokeManaged("tenant", "member", "managed");
        verifyNoMoreInteractions(store);
    }

    public static void verifyExpiry() {
        final Instant now = Instant.parse("2026-01-01T00:00:00Z");
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(mock(javax.sql.DataSource.class));
        final GrantLedger grants =
            GrantDatabase.open(jdbc, Clock.fixed(now, ZoneOffset.UTC));

        for (int offset : new int[]{-1, 0, 1}) {
            var row = new SharedResourceGrant(
                    "g", "t", "project", "p", "Project", null, "ACTIVE", "owner", "recipient",
                    "WRITE", "ACTIVE", now.minusSeconds(10), now.plusNanos(offset));
            when(jdbc.query(anyString(), org.mockito.ArgumentMatchers
                    .<RowMapper<SharedResourceGrant>>any(), any(Object[].class)))
                    .thenReturn(List.of(row));
            assertEquals(offset > 0, !grants.findActiveForRecipient("t", "recipient").isEmpty());
            assertEquals(offset > 0 ? List.of("WRITE") : List.of(),
                    grants.activePermissions("t", "recipient", "project", "p"));
        }
    }

    public static SharedResourceService unavailableProvider() {
        var provider = mock(GrantLedger.class);
        when(provider.findActiveForRecipient("t", "user")).thenThrow(new IllegalStateException());
        return new SharedResourceService(Optional.of(provider),
                () -> Optional.of(CanonicalActor.user("user", "t", java.util.Set.of("MEMBER"), "test")),
                mock(com.example.platform.identity.app.UserRepository.class),
                mock(com.example.platform.identity.api.project.ProjectReadQuery.class),
                request -> AuthorizationDecision.allow("discovery-test"),
                mock(com.example.platform.auditcontract.api.AuditPort.class));
    }
}
