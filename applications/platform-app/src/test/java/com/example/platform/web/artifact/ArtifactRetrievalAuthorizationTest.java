package com.example.platform.web.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.artifact.app.ArtifactWorkspaceAccessQuery;
import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.AuthorizationDeniedException;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.shared.identity.ArtifactId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/**
 * AUTH-UNPROTECTED-FIX-001 — {@code /api/artifacts/{artifactId}} already bound the artifact to the
 * supplied workspace, but never checked the caller's RBAC standing. The canonical port is now
 * consulted (workspace-scoped READ) and a denial fails closed.
 */
class ArtifactRetrievalAuthorizationTest {

    private static final String TENANT = "tenant-1";
    private static final String WORKSPACE = "ws_1";

    private ArtifactWorkspaceAccessQuery artifacts;
    private ArtifactRetrievalController controller;

    @BeforeEach
    void setUp() {
        TenantContext.set(TENANT);
        artifacts = mock(ArtifactWorkspaceAccessQuery.class);
        AuthorizationDecisionPort port = (AuthorizationRequest request) ->
                WORKSPACE.equals(request.resource().resourceId())
                        ? AuthorizationDecision.allow("TEST_ALLOW")
                        : AuthorizationDecision.deny("TEST_DENY", "TEST", "workspace not authorized");
        controller = new ArtifactRetrievalController(
                artifacts,
                port,
                () -> Optional.of(CanonicalActor.user("user-1", TENANT, Set.of("VIEWER"), "test")));
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void authorizedWorkspaceClearsTheGate() {
        // The artifact lookup returns empty, so the observable result is 404 (not a denial).
        assertEquals(404, controller.get("art_1", WORKSPACE).getStatusCode().value());
    }

    @Test
    void rbACDenialFailsClosed() {
        assertThrows(AuthorizationDeniedException.class, () -> controller.get("art_1", "ws_denied"));
        assertThrows(AuthorizationDeniedException.class, () -> controller.lineage("art_1", "ws_denied"));
        verifyNoInteractions(artifacts);
    }

    @Test
    void authorizedReadsUseTheSameWorkspaceAndExposeOnlyProjectedIds() {
        var root = new ArtifactId("art_1");
        var artifact = new Artifact(root, TENANT, ContentDigest.sha256("b".repeat(64)), 14L,
                ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, ArtifactState.AVAILABLE, 1, java.time.Instant.EPOCH);
        when(artifacts.findArtifact(TENANT, WORKSPACE, root)).thenReturn(Optional.of(artifact));
        when(artifacts.lineage(TENANT, WORKSPACE, root)).thenReturn(
                new ArtifactWorkspaceAccessQuery.Lineage(List.of("parent"), List.of("child")));
        assertEquals(200, controller.get(root.value(), WORKSPACE).getStatusCode().value());
        assertEquals(Map.of("artifactId", root.value(), "workspaceId", WORKSPACE,
                        "parents", List.of("parent"), "children", List.of("child")),
                controller.lineage(root.value(), WORKSPACE).getBody());
        assertEquals(404, controller.lineage("absent", WORKSPACE).getStatusCode().value());
    }

    @Test
    void missingTenantIsUnauthorized() {
        TenantContext.clear();
        assertEquals(401, controller.get("art_1", WORKSPACE).getStatusCode().value());
    }

    @Test
    void foreignTenantActorIsForbidden() {
        ArtifactRetrievalController foreign = new ArtifactRetrievalController(
                artifacts,
                request -> AuthorizationDecision.allow("TEST_ALLOW"),
                () -> Optional.of(CanonicalActor.user("user-2", "tenant-2", Set.of("VIEWER"), "test")));
        assertThrows(ResponseStatusException.class, () -> foreign.get("art_1", WORKSPACE));
        assertThrows(ResponseStatusException.class, () -> foreign.lineage("art_1", WORKSPACE));
        verifyNoInteractions(artifacts);
    }
}
