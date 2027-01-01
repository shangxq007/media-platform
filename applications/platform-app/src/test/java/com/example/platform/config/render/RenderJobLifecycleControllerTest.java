package com.example.platform.config.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.platform.render.app.RenderJobService;
import com.example.platform.render.app.dto.RenderJobResult;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RenderJobLifecycleControllerTest {
    @Test void formalLifecycleRequiresProjectScopedJobReadBeforeReturningPinnedRevision() {
        var jobs = mock(RenderJobService.class);
        when(jobs.getResult("tenant", "project", "job"))
                .thenReturn(new RenderJobResult("job", "project", "revision", "COMPLETED", "attempt", 1L, "output", null));

        var response = new RenderJobLifecycleController(jobs)
                .scopedLifecycle("tenant", "project", "job");

        assertEquals("revision", response.timelineRevisionId());
        assertEquals("output", response.finalArtifactId());
        assertEquals("attempt", response.attemptId());
        assertEquals(1L, response.generation());
        assertEquals("project", response.projectId());
        assertEquals("COMPLETED", response.status());
        verify(jobs).getResult("tenant", "project", "job");
        verify(jobs, never()).getById("job");
    }

    @Test void formalHttpLifecycleHasScopedRoute() throws Exception {
        var jobs = mock(RenderJobService.class);
        when(jobs.getResult("tenant", "project", "job"))
                .thenReturn(new RenderJobResult("job", "project", "revision", "COMPLETED", "attempt", 1L, "output", null));

        MockMvcBuilders.standaloneSetup(new RenderJobLifecycleController(jobs)).build()
                .perform(get("/api/tenants/tenant/projects/project/render-jobs/job/lifecycle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.renderJobId").value("job"))
                .andExpect(jsonPath("$.timelineRevisionId").value("revision"));
    }
}
