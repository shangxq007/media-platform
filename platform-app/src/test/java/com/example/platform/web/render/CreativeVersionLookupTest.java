package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;

import com.example.platform.creative.CreativeWorkflowCatalog;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.workflow.CreativeDefinitions;
import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class CreativeVersionLookupTest {
    @Test
    void missingExactVersionMatchesProjectVisibilityWithoutHidingStorageFailures() {
        var versions = mock(UserWorkflowDefinitionService.class);
        var auth = mock(AuthorizationDecisionPort.class);
        var access = mock(TimelineProjectAuthorizationService.class);
        when(access.requireRead("tenant", "project")).thenReturn(
                new CanonicalActor("owner", ActorType.USER, "tenant", Set.of(), "jwt", "account"));
        var catalog = new CreativeWorkflowCatalog(
                new CreativeDefinitions(versions), auth, access);
        var elsewhere = mock(UserWorkflowDefinition.class);
        when(elsewhere.projectId()).thenReturn("another");
        var failure = new IllegalStateException("storage unavailable");
        when(versions.getVersion(eq("tenant"), any(), any()))
                .thenThrow(new UserWorkflowDefinition.UserWorkflowException(
                        UserWorkflowDefinition.UserWorkflowErrorCode.Code.VERSION_NOT_FOUND, "private-id"))
                .thenReturn(elsewhere)
                .thenThrow(failure);
        for (int i = 0; i < 2; i++) {
            var error = assertThrows(ResponseStatusException.class,
                    () -> catalog.read("tenant", "project", "private-id", 999));
            assertEquals(404, error.getStatusCode().value());
            assertEquals("Workflow unavailable in this project", error.getReason());
        }
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> catalog.read("tenant", "project", "private-id", 999)));
        verify(auth, times(3)).requireAuthorized(any());
    }
}
