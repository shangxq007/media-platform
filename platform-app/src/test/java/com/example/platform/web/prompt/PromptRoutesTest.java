package com.example.platform.web.prompt;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.identity.app.IdentityAccessService;
import com.example.platform.prompt.app.PromptSafetyPolicyService;
import com.example.platform.prompt.app.PromptTemplateService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PromptRoutesTest {
    @Test
    void webAndMcpOwnersAreUnambiguousAndCreationUsesTheAuthenticatedActor() throws Exception {
        var service = mock(PromptTemplateService.class);
        var policy = mock(PromptSafetyPolicyService.class);
        var mvc = MockMvcBuilders.standaloneSetup(
                new PromptController(service, policy, mock(IdentityAccessService.class), mock(AuditPort.class), java.util.Optional::empty),
                new com.example.platform.prompt.api.PromptController(service, policy)).build();
        for (String path : List.of("/api/prompts/templates", "/api/mcp/prompts/templates")) {
            mvc.perform(get(path)).andExpect(status().isOk());
            mvc.perform(get(path + "/id")).andExpect(status().isOk());
        }
        verify(service, times(2)).listTemplates();
        verify(service, times(2)).getTemplate("id");
        mvc.perform(post("/api/prompts/templates/id/validate")).andExpect(status().isOk());
        verify(service).validateTemplate("id");
        mvc.perform(post("/api/prompts/templates/id/render").contentType(MediaType.APPLICATION_JSON)
                .content("{\"variables\":{},\"promptVersion\":\"v2\",\"dryRun\":true}")).andExpect(status().isOk());
        verify(service).render("id", "v2", java.util.Map.of(), true);
        when(service.createTemplate("title", null, "local", null, "member", null))
                .thenReturn(mock(com.example.platform.prompt.domain.PromptTemplate.class));
        mvc.perform(post("/api/prompts/templates").requestAttr("jwt.subject", "member")
                .requestAttr("jwt.tenantId", "tenant").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"title\",\"category\":\"local\",\"owner\":\"spoof\"}"))
                .andExpect(status().isCreated());
        verify(service).createTemplate("title", null, "local", null, "member", null);
    }
}
