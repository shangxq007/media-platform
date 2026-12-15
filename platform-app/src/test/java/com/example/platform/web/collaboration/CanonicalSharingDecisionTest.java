package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.BoundedSharing;
import com.example.platform.identity.app.SharedResourceCollaborationAccessAdapter;
import com.example.platform.identity.app.GrantSharedResourceRequest;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.entitlement.api.collaboration.SharedResourceGrant;
import com.example.platform.entitlement.api.sharing.GrantLedger;

import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.dto.ProjectResponse;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.app.ProjectRepository;
import com.example.platform.identity.app.TenantProjectService;
import com.example.platform.identity.app.UserRepository;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CanonicalSharingDecisionTest {
    private final List<ShareOperation> requests = new ArrayList<>();
    private final AuthorizationDecisionPort deny = request -> {
        requests.add(ShareOperation.from(request.action()).orElseThrow());
        return AuthorizationDecision.deny("SHARING_DENY", "test");
    };
    private final CanonicalActorResolver actors = () ->
            Optional.of(CanonicalActor.user("a", "t", Set.of("ADMIN"), "test"));
    private final UserRepository users = mock(UserRepository.class);
    private final GrantLedger db = mock(GrantLedger.class);
    private final ProjectReadQuery query = mock(ProjectReadQuery.class);
    private final SharedResourceService service = new SharedResourceService(Optional.of(db), actors, users, query, deny,
                mock(com.example.platform.auditcontract.api.AuditPort.class));
    private final ShareTarget target = new ShareTarget(ShareTarget.Kind.PROJECT, "p", "p", "w",
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

    @BeforeEach
    void setup() {
        TenantContext.set("t");
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void ordinaryDenialStopsWritesAndDiscoveryAfterResourceResolution() {
        when(users.isUsableMembership("b", "t")).thenReturn(true);
        when(query.getProject("t", "p")).thenReturn(new ProjectResponse(
                "p", "t", "project", "", "ACTIVE", Instant.EPOCH, "w"));
        when(db.resolve("t", target.kind(), "p")).thenReturn(target);
        var row = mock(SharedResourceGrant.class);
        when(row.resourceType()).thenReturn("project");
        when(row.resourceId()).thenReturn("p");
        when(row.sharedWithUserId()).thenReturn("b");
        when(row.permission()).thenReturn("READ");
        when(db.lockOwn("t", "a", "g")).thenReturn(List.of(row));
        var grant = new GrantSharedResourceRequest(null, "project", "p", null, null, "b", "READ");
        assertThrows(PlatformException.class, () -> service.grantAccess(grant, null));
        assertThrows(PlatformException.class, () -> service.reviewOwnGrant("g"));
        assertThrows(PlatformException.class, () -> service.revokeOwnGrant("g"));
        assertThrows(PlatformException.class, () -> service.listSharedResources("t", "a"));
        assertEquals(List.of(ShareOperation.CREATE, ShareOperation.REVIEW, ShareOperation.WITHDRAW,
                ShareOperation.DISCOVER), requests);
        verify(db, times(3)).resolve("t", target.kind(), "p");
        verify(db, times(2)).lockOwn("t", "a", "g");
        verifyNoMoreInteractions(db);
    }

    @Test
    void receiptsAndReplayRequireCurrentInitiatorDecisionBeforeAnyStorageRead() {
        var grant = new GrantSharedResourceRequest(null, "project", "p", null, null, "b", "READ");
        assertThrows(PlatformException.class, () -> service.outcome("key"));
        assertThrows(PlatformException.class, () -> service.createOnce("key", grant, null));
        assertThrows(PlatformException.class, () -> service.withdrawOnce("key", "g"));
        assertEquals(List.of(ShareOperation.OUTCOME, ShareOperation.OUTCOME, ShareOperation.OUTCOME), requests);
        verifyNoInteractions(db);
    }

    @Test
    void adminLabelCannotOverrideAnyOfTheThreeDecisions() {
        assertThrows(PlatformException.class, () -> service.listGrantsForTenant("t", false));
        assertThrows(PlatformException.class, () -> service.listGrantsForTenant("t", true));
        assertThrows(PlatformException.class, () -> service.revokeManagedGrant("t", "g"));
        assertEquals(List.of(ShareOperation.CURRENT, ShareOperation.HISTORY, ShareOperation.REVOKE), requests);
        verifyNoInteractions(db);
    }

    @Test
    void internalCommandsCannotOverrideDenial() {
        var jdbc = mock(JdbcTemplate.class);
        var projectStore = mock(ProjectRepository.class);
        var projects = new TenantProjectService(null, projectStore, users, null, actors, deny, null);
        var options = new BoundedSharing(jdbc, actors, deny);
        assertThrows(PlatformException.class, () -> options.issueRead(target, "d", "b", Instant.now().plusSeconds(60)));
        assertThrows(PlatformException.class, () -> options.withdrawOption("p", "o"));
        assertThrows(PlatformException.class, () -> projects.transferOwnership("p", "d"));
        assertEquals(List.of(ShareOperation.ISSUE, ShareOperation.CANCEL, ShareOperation.TRANSFER), requests);
        verifyNoInteractions(jdbc, projectStore);
    }

    @Test
    void entitlementMatchCannotOverrideDenialOrHideFailure() {
        var adapter = new SharedResourceCollaborationAccessAdapter(actors, deny);
        assertFalse(adapter.hasSharedAccess("t", "a", "project", "p", "read"));
        assertEquals(List.of(ShareOperation.MATCH), requests);
        var outage = new SharedResourceCollaborationAccessAdapter(actors,
                request -> AuthorizationDecision.deny("RBAC_ERROR", "test"));
        var error = assertThrows(PlatformException.class, () ->
                outage.hasSharedAccess("t", "a", "project", "p", "read"));
        assertEquals(CommonErrorCode.INTERNAL_ERROR, error.getErrorCode());
    }
}
