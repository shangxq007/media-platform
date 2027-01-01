package com.example.platform.render.infrastructure.unified;

import static com.example.platform.typedschema.jooq.generated.render.tables.RenderJob.RENDER_JOB;
import static com.example.platform.typedschema.jooq.generated.render.tables.UnifiedGraphNode.UNIFIED_GRAPH_NODE;
import static com.example.platform.typedschema.jooq.generated.render.tables.UnifiedRequestGraph.UNIFIED_REQUEST_GRAPH;

import com.example.platform.identity.api.project.ProjectScope;
import com.example.platform.render.infrastructure.semantic.SemanticNode;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

/** Read only the facts needed to explain an existing job. */
@Repository
public class UnifiedGraphRepository {
    private final DSLContext dsl;

    public UnifiedGraphRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public record Evidence(String status, List<SemanticNode> nodes) {}

    public Optional<Evidence> loadForJob(String jobId, ProjectScope scope) {
        var graph = UNIFIED_REQUEST_GRAPH;
        var other = graph.as("other_graph");
        var node = UNIFIED_GRAPH_NODE;
        // The historical job index is non-unique. Reject ambiguity even across workspaces.
        var rows = dsl.select(graph.STATUS, node.TYPE, node.STATUS)
                .from(graph)
                .join(RENDER_JOB).on(RENDER_JOB.ID.eq(graph.JOB_ID))
                .leftJoin(node).on(node.GRAPH_ID.eq(graph.GRAPH_ID))
                .where(graph.JOB_ID.eq(jobId))
                .and(RENDER_JOB.TENANT_ID.eq(scope.tenantId()))
                .and(RENDER_JOB.PROJECT_ID.eq(scope.projectId()))
                .and(graph.TENANT_ID.eq(scope.tenantId()))
                .and(graph.WORKSPACE_ID.eq(scope.workspaceId()))
                .andNotExists(DSL.selectOne().from(other)
                        .where(other.JOB_ID.eq(graph.JOB_ID)).and(other.GRAPH_ID.ne(graph.GRAPH_ID)))
                .fetch();
        if (rows.isEmpty()) return Optional.empty();
        var nodes = rows.stream().filter(row -> row.value2() != null)
                .map(row -> new SemanticNode(row.value2(), row.value3())).toList();
        return Optional.of(new Evidence(rows.getFirst().value1(), nodes));
    }
}
