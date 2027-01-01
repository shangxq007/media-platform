package com.example.platform.identity.app;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectOwnershipTest {
    @Test
    void ownershipRequiresTheExactTenantButDoesNotRemapLegacyProjects() {
        var projects = mock(ProjectRepository.class);
        var scope = new ProjectScopeService(projects, null);
        when(projects.findByIdAndTenant("p", "a")).thenReturn(
                java.util.Optional.of(mock(com.example.platform.identity.domain.Project.class)));
        assertTrue(scope.belongsToTenant("a", "p"));
        assertFalse(scope.belongsToTenant("b", "p"));
        assertFalse(scope.belongsToTenant("", "p"));
        assertFalse(scope.belongsToTenant("a", null));
        verify(projects).findByIdAndTenant("p", "a");
        verify(projects).findByIdAndTenant("p", "b");
        verifyNoMoreInteractions(projects);
    }
}
