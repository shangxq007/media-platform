package com.example.platform.identity.app;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.identity.domain.Project;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProjectRepositoryTest extends IdentityPostgresFixture {

    private ProjectRepository repository;

    @BeforeEach
    void setUp() {
        dsl.execute("""
                insert into identity.tenant (id, name, created_at)
                values ('ten_1', 'Tenant A', now()), ('ten_2', 'Tenant B', now())
                """);
        repository = new ProjectRepository(dsl);
    }

    @Test
    void projectRequiresAnExistingTenant() {
        var project = new Project("orphan", "missing", "Orphan", "", Project.ProjectStatus.ACTIVE, Instant.now());
        var error = assertThrows(org.jooq.exception.IntegrityConstraintViolationException.class,
                () -> repository.save(project));
        assertEquals("23503", error.sqlState());
    }

    @Test
    void saveAndFindById() {
        Project project = new Project("prj_abc", "ten_1", "My Project", "A test project",
                Project.ProjectStatus.ACTIVE, Instant.now());
        repository.save(project);

        Optional<Project> found = repository.findById("prj_abc");
        assertTrue(found.isPresent());
        assertEquals("My Project", found.get().name());
        assertEquals("ten_1", found.get().tenantId());
        assertEquals(Project.ProjectStatus.ACTIVE, found.get().status());
    }

    @Test
    void findByIdReturnsEmptyForUnknown() {
        Optional<Project> found = repository.findById("prj_nonexistent");
        assertTrue(found.isEmpty());
    }

    @Test
    void findByTenantIdReturnsOnlyMatchingProjects() {
        repository.save(new Project("prj_1", "ten_1", "Project A", "", Project.ProjectStatus.ACTIVE, Instant.now()));
        repository.save(new Project("prj_2", "ten_1", "Project B", "", Project.ProjectStatus.ACTIVE, Instant.now()));
        repository.save(new Project("prj_3", "ten_2", "Project C", "", Project.ProjectStatus.ACTIVE, Instant.now()));

        List<Project> tenant1Projects = repository.findByTenantId("ten_1");
        assertEquals(2, tenant1Projects.size());

        List<Project> tenant2Projects = repository.findByTenantId("ten_2");
        assertEquals(1, tenant2Projects.size());
        assertEquals("prj_3", tenant2Projects.get(0).id());
    }

    @Test
    void findByTenantIdReturnsEmptyForUnknownTenant() {
        List<Project> projects = repository.findByTenantId("ten_nonexistent");
        assertTrue(projects.isEmpty());
    }
}
