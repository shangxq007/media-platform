package com.example.platform.identity.app;

import com.example.platform.identity.domain.Project;
import com.example.platform.identity.infrastructure.JooqRecords;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.identity.tables.Project.PROJECT;


@Repository
public class ProjectRepository {

    private final DSLContext dsl;

    public ProjectRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public Project save(Project project) {
        return saveOwned(project, null);
    }

    boolean ownedBy(String tenant, String id, String actor) {
        return dsl.fetchExists(dsl.selectOne().from(PROJECT)
                .where(PROJECT.TENANT_ID.eq(tenant)).and(PROJECT.ID.eq(id))
                .and(PROJECT.STATUS.eq("ACTIVE")).and(PROJECT.SHARE_OWNER_ID.eq(actor)));
    }

    boolean transfer(String tenant, String id, String original, String successor) {
        var member = com.example.platform.typedschema.jooq.generated.identity.tables.WorkspaceMember.WORKSPACE_MEMBER;
        return !original.equals(successor) && dsl.update(PROJECT).set(PROJECT.SHARE_OWNER_ID, successor)
                .where(PROJECT.TENANT_ID.eq(tenant)).and(PROJECT.ID.eq(id))
                .and(PROJECT.STATUS.eq("ACTIVE")).and(PROJECT.SHARE_OWNER_ID.eq(original))
                .andExists(dsl.selectOne().from(member).where(member.WORKSPACE_ID.eq(PROJECT.WORKSPACE_ID))
                        .and(member.USER_ID.eq(successor)).and(member.STATUS.eq("ACTIVE")))
                .execute() == 1;
    }

    Project saveOwned(Project project, String owner) {
        dsl.insertInto(PROJECT)
                .columns(PROJECT.ID, PROJECT.TENANT_ID, PROJECT.NAME,
                        PROJECT.DESCRIPTION, PROJECT.STATUS, PROJECT.CREATED_AT, PROJECT.WORKSPACE_ID, PROJECT.SHARE_OWNER_ID)
                .values(project.id(), project.tenantId(), project.name(),
                        project.description(), project.status().name(), LocalDateTime.ofInstant(project.createdAt(), ZoneOffset.UTC), project.workspaceId(), owner)
                .execute();
        return project;
    }

    public Optional<Project> findById(String id) {
        Record record = dsl.select()
                .from(PROJECT)
                .where(PROJECT.ID.eq(id))
                .fetchOne();
        return Optional.ofNullable(record).map(this::mapRecord);
    }

    public Optional<Project> findByIdAndTenant(String id, String tenantId) {
        Record record = dsl.select().from(PROJECT)
                .where(PROJECT.ID.eq(id)).and(PROJECT.TENANT_ID.eq(tenantId)).fetchOne();
        return Optional.ofNullable(record).map(this::mapRecord);
    }

    public List<Project> findByTenantId(String tenantId) {
        return dsl.select()
                .from(PROJECT)
                .where(PROJECT.TENANT_ID.eq(tenantId))
                .orderBy(PROJECT.CREATED_AT.desc(), PROJECT.ID.asc())
                .fetch(this::mapRecord);
    }

    public int bindWorkspaceIfUnmapped(String id,String tenantId,String workspaceId) {
        return dsl.update(PROJECT).set(PROJECT.WORKSPACE_ID,workspaceId)
                .where(PROJECT.ID.eq(id)).and(PROJECT.TENANT_ID.eq(tenantId)).and(PROJECT.WORKSPACE_ID.isNull()).execute();
    }

    public void deleteById(String id) {
        dsl.deleteFrom(PROJECT)
                .where(PROJECT.ID.eq(id))
                .execute();
    }

    private Project mapRecord(Record record) {
        return new Project(
                JooqRecords.string(record, "id"),
                JooqRecords.string(record, "tenant_id"),
                JooqRecords.string(record, "name"),
                JooqRecords.string(record, "description"),
                Project.ProjectStatus.valueOf(JooqRecords.string(record, "status")),
                JooqRecords.offsetDateTime(record, "created_at").toInstant(),
                record.get(PROJECT.WORKSPACE_ID)
        );
    }
}
