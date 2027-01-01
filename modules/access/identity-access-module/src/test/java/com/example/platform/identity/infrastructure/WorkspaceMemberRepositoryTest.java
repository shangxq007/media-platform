package com.example.platform.identity.infrastructure;

import com.example.platform.identity.app.IdentityPostgresFixture;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.identity.domain.WorkspaceMember;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkspaceMemberRepositoryTest extends IdentityPostgresFixture {

    private WorkspaceMemberRepository repository;

    @BeforeEach
    void setUp() {
        repository = new WorkspaceMemberRepository(dsl);
    }

    @Test
    void saveAndFindById() {
        Instant now = Instant.now();
        WorkspaceMember member = new WorkspaceMember("wsm_1", "ws_1", "usr_1",
                "EDITOR", WorkspaceMember.MemberStatus.ACTIVE, now, now);
        repository.save(member);

        Optional<WorkspaceMember> found = repository.findById("wsm_1");
        assertTrue(found.isPresent());
        assertEquals("ws_1", found.get().workspaceId());
        assertEquals("usr_1", found.get().userId());
        assertEquals("EDITOR", found.get().role());
    }

    @Test
    void findByWorkspaceIdReturnsMembers() {
        Instant now = Instant.now();
        repository.save(new WorkspaceMember("wsm_1", "ws_1", "usr_1", "EDITOR", WorkspaceMember.MemberStatus.ACTIVE, now, now));
        repository.save(new WorkspaceMember("wsm_2", "ws_1", "usr_2", "VIEWER", WorkspaceMember.MemberStatus.ACTIVE, now, now));
        repository.save(new WorkspaceMember("wsm_3", "ws_2", "usr_3", "ADMIN", WorkspaceMember.MemberStatus.ACTIVE, now, now));

        List<WorkspaceMember> members = repository.findByWorkspaceId("ws_1");
        assertEquals(2, members.size());
    }

    @Test
    void findByWorkspaceIdAndUserIdReturnsMatch() {
        Instant now = Instant.now();
        repository.save(new WorkspaceMember("wsm_1", "ws_1", "usr_1", "EDITOR", WorkspaceMember.MemberStatus.ACTIVE, now, now));

        Optional<WorkspaceMember> found = repository.findByWorkspaceIdAndUserId("ws_1", "usr_1");
        assertTrue(found.isPresent());
        assertEquals("EDITOR", found.get().role());

        Optional<WorkspaceMember> notFound = repository.findByWorkspaceIdAndUserId("ws_1", "usr_999");
        assertTrue(notFound.isEmpty());
    }

    @Test
    void updateRoleChangesRole() {
        Instant now = Instant.now();
        repository.save(new WorkspaceMember("wsm_1", "ws_1", "usr_1", "EDITOR", WorkspaceMember.MemberStatus.ACTIVE, now, now));

        repository.updateRole("wsm_1", "ADMIN", java.time.OffsetDateTime.now());

        Optional<WorkspaceMember> found = repository.findById("wsm_1");
        assertTrue(found.isPresent());
        assertEquals("ADMIN", found.get().role());
    }

    @Test
    void updateStatusChangesStatus() {
        Instant now = Instant.now();
        repository.save(new WorkspaceMember("wsm_1", "ws_1", "usr_1", "EDITOR", WorkspaceMember.MemberStatus.ACTIVE, now, now));

        repository.updateStatus("wsm_1", WorkspaceMember.MemberStatus.REMOVED, java.time.OffsetDateTime.now());

        Optional<WorkspaceMember> found = repository.findById("wsm_1");
        assertTrue(found.isPresent());
        assertEquals(WorkspaceMember.MemberStatus.REMOVED, found.get().status());
    }
}
