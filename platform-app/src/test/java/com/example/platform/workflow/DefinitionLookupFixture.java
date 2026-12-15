package com.example.platform.workflow;

import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import static org.mockito.Mockito.*;

/** A missing pin, a private project and an underlying store failure, in order. */
public final class DefinitionLookupFixture {
    private DefinitionLookupFixture() {}

    public static CreativeDefinitions inaccessibleVersions(IllegalStateException failure) {
        var versions = mock(UserWorkflowDefinitionService.class);
        var elsewhere = mock(UserWorkflowDefinition.class);
        when(elsewhere.projectId()).thenReturn("another");
        when(versions.getVersion(eq("tenant"), any(), any()))
                .thenThrow(new UserWorkflowDefinition.UserWorkflowException(
                        UserWorkflowDefinition.UserWorkflowErrorCode.Code.VERSION_NOT_FOUND, "private-id"))
                .thenReturn(elsewhere)
                .thenThrow(failure);
        return new CreativeDefinitions(versions);
    }
}
