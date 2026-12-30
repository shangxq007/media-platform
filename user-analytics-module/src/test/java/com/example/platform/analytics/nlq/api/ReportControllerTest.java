package com.example.platform.analytics.nlq.api;

import com.example.platform.analytics.nlq.api.dto.ReportUpdateRequest;
import com.example.platform.analytics.nlq.app.ReportDefinitionService;
import com.example.platform.analytics.nlq.domain.ReportDefinition;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.workspace.WorkspaceQueries;
import com.example.platform.identity.api.workspace.WorkspaceResponse;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ReportControllerTest {
    private final ReportDefinitionService reports = mock(ReportDefinitionService.class);
    private final WorkspaceQueries workspaces = mock(WorkspaceQueries.class);
    private final CanonicalActorResolver actors = mock(CanonicalActorResolver.class);
    private final ReportController controller = new ReportController(reports, null, null, actors, workspaces);
    private final ReportUpdateRequest edit = new ReportUpdateRequest("change", null, null, null, "PRIVATE", null);

    @BeforeEach
    void setup() {
        TenantContext.set("t");
        var workspace = new WorkspaceResponse("w", "t", "test", null, null, "ACTIVE", null, null);
        when(workspaces.getWorkspace("w")).thenReturn(workspace);
        when(workspaces.listWorkspacesForUser("member")).thenReturn(List.of(workspace));
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                new CanonicalActor("member", ActorType.USER, "t", Set.of("ADMIN"), "jwt")));
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private ReportDefinition row(String owner, String visibility) {
        return new ReportDefinition("r", "t", "w", "test", null, List.of(), List.of(),
                owner, visibility, null, java.time.Instant.EPOCH, java.time.Instant.EPOCH, false);
    }

    @Test
    void membershipOrAdminLabelDoesNotAuthorizeEitherWrite() {
        for (String mode : List.of("TENANT", "WORKSPACE", "PRIVATE", "unknown")) {
            when(reports.getById("t", "r")).thenReturn(Optional.of(row("other", mode)));
            assertThrows(PlatformException.class, () -> controller.updateReport("r", edit));
            assertThrows(PlatformException.class, () -> controller.archiveReport("r"));
        }
        verify(reports, times(8)).getById("t", "r");
        verifyNoMoreInteractions(reports);
    }

    @Test
    void currentMembershipRequiredEvenAfterAuthorRead() {
        when(reports.getById("t", "r")).thenReturn(Optional.of(row("member", "WORKSPACE")));
        controller.getReport("r");
        when(workspaces.listWorkspacesForUser("member")).thenReturn(List.of());
        assertThrows(PlatformException.class, () -> controller.archiveReport("r"));
        assertThrows(PlatformException.class, () -> controller.updateReport("r", edit));
    }
}
