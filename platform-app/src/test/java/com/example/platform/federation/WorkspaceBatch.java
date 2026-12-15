package com.example.platform.federation;

import com.example.platform.federation.graphql.dataloader.WorkspaceDataLoader;
import java.util.Map;
import org.dataloader.MappedBatchLoader;
import org.springframework.context.ApplicationContext;

public final class WorkspaceBatch {
    private WorkspaceBatch() {}
    public static MappedBatchLoader<String, Map<String, Object>> lookup(ApplicationContext context) {
        return context.getBean(WorkspaceDataLoader.class);
    }
}
