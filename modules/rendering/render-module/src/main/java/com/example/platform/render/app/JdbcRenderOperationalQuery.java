package com.example.platform.render.app;
import com.example.platform.render.api.RenderOperationalQuery;
import java.util.Map;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Component;
import static com.example.platform.typedschema.jooq.generated.render.tables.RenderJob.RENDER_JOB;
@Component
public class JdbcRenderOperationalQuery implements RenderOperationalQuery {
    private final DSLContext dsl;
    public JdbcRenderOperationalQuery(DSLContext dsl) { this.dsl = dsl; }
    public Map<String, Long> renderJobCounts() {
        return Map.copyOf(dsl.select(RENDER_JOB.STATUS, DSL.count().cast(Long.class))
                .from(RENDER_JOB).groupBy(RENDER_JOB.STATUS).fetchMap(r -> r.value1(), r -> r.value2()));
    }
}
