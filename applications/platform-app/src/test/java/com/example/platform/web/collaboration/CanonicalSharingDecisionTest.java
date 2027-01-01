package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.SharedResourceCollaborationAccessAdapter;
import com.example.platform.identity.app.GrantSharedResourceRequest;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.identity.app.SharingScenario;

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
    private final SharingScenario sharing = new SharingScenario();
    private final ProjectReadQuery query = mock(ProjectReadQuery.class);
    private final SharedResourceService service = sharing.service(actors, users, query, deny);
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
        sharing.existingGrant(target);
        var grant = new GrantSharedResourceRequest(null, "project", "p", null, null, "b", "READ");
        assertThrows(PlatformException.class, () -> service.grantAccess(grant, null));
        assertThrows(PlatformException.class, () -> service.reviewOwnGrant("g"));
        assertThrows(PlatformException.class, () -> service.revokeOwnGrant("g"));
        assertThrows(PlatformException.class, () -> service.listSharedResources("t", "a"));
        assertEquals(List.of(ShareOperation.CREATE, ShareOperation.REVIEW, ShareOperation.WITHDRAW,
                ShareOperation.DISCOVER), requests);
        sharing.assertOnlyResolved(target);
    }

    @Test
    void receiptsAndReplayRequireCurrentInitiatorDecisionBeforeAnyStorageRead() {
        var grant = new GrantSharedResourceRequest(null, "project", "p", null, null, "b", "READ");
        assertThrows(PlatformException.class, () -> service.outcome("key"));
        assertThrows(PlatformException.class, () -> service.createOnce("key", grant, null));
        assertThrows(PlatformException.class, () -> service.withdrawOnce("key", "g"));
        assertEquals(List.of(ShareOperation.OUTCOME, ShareOperation.OUTCOME, ShareOperation.OUTCOME), requests);
        sharing.assertUnused();
    }

    @Test
    void adminLabelCannotOverrideAnyOfTheThreeDecisions() {
        assertThrows(PlatformException.class, () -> service.listGrantsForTenant("t", false));
        assertThrows(PlatformException.class, () -> service.listGrantsForTenant("t", true));
        assertThrows(PlatformException.class, () -> service.revokeManagedGrant("t", "g"));
        assertEquals(List.of(ShareOperation.CURRENT, ShareOperation.HISTORY, ShareOperation.REVOKE), requests);
        sharing.assertUnused();
    }

    @Test
    void internalCommandsCannotOverrideDenial() {
        var projectStore = mock(ProjectRepository.class);
        var projects = new TenantProjectService(null, projectStore, users, null, actors, deny, null);
        var options = sharing.options(actors, deny);
        assertThrows(PlatformException.class, () -> options.issueRead(target, "d", "b", Instant.now().plusSeconds(60)));
        assertThrows(PlatformException.class, () -> options.withdrawOption("p", "o"));
        assertThrows(PlatformException.class, () -> projects.transferOwnership("p", "d"));
        assertEquals(List.of(ShareOperation.ISSUE, ShareOperation.CANCEL, ShareOperation.TRANSFER), requests);
        sharing.assertUnused();
        verifyNoInteractions(projectStore);
    }

    @Test
    void entitlementMatchCannotOverrideDenialOrHideFailure() {
        var adapter = new SharedResourceCollaborationAccessAdapter(org.mockito.Mockito.mock(com.example.platform.identity.app.WorkspaceService.class), actors, deny);
        assertFalse(adapter.hasSharedAccess("t", "a", "project", "p", "read"));
        assertEquals(List.of(ShareOperation.MATCH), requests);
        var outage = new SharedResourceCollaborationAccessAdapter(org.mockito.Mockito.mock(com.example.platform.identity.app.WorkspaceService.class), actors,
                request -> AuthorizationDecision.deny("RBAC_ERROR", "test"));
        var error = assertThrows(PlatformException.class, () ->
                outage.hasSharedAccess("t", "a", "project", "p", "read"));
        assertEquals(CommonErrorCode.INTERNAL_ERROR, error.getErrorCode());
    }
}
