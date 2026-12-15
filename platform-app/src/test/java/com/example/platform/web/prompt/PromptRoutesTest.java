package com.example.platform.web.prompt;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.identity.app.IdentityAccessService;
import com.example.platform.prompt.app.PromptSafetyPolicyService;
import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.*;
import com.example.platform.shared.web.TenantContext;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PromptRoutesTest {
    private org.springframework.test.web.servlet.MockMvc routes(PromptTemplateService service,
            PromptSafetyPolicyService policy, com.example.platform.prompt.PromptVersionAccess access) {
        var keys = mock(IdentityAccessService.class);
        when(keys.principalOf("same")).thenReturn("member");
        when(keys.tenantIdOf("same")).thenReturn("tenant");
        when(keys.principalOf("different")).thenReturn("other");
        when(keys.tenantIdOf("different")).thenReturn("tenant");
        return MockMvcBuilders.standaloneSetup(
                new PromptController(service, policy, keys, mock(AuditPort.class), access),
                com.example.platform.prompt.PromptRouteFixture.versionRoutes(service, policy, access)).build();
    }

    @Test
    void versionAuthorshipUsesTheVerifiedEditorAndRechecksEachWrite() throws Exception {
        var service = new PromptTemplateService(null);
        String id = service.createTemplate("Local", null, "general", List.of(), "creator", null).templateId();
        var actor = CanonicalActor.user("editor", "t", Set.of("MEMBER"), "verified-issuer-subject");
        var port = mock(AuthorizationDecisionPort.class);
        var access = new AuthenticatedPromptVersions(() -> Optional.of(actor), port);
        var mvc = routes(service, mock(PromptSafetyPolicyService.class), access);
        var path = "/api/prompts/templates/" + id + "/versions";
        when(port.decide(any())).thenAnswer(invocation -> {
            AuthorizationRequest request = invocation.getArgument(0);
            assertEquals("prompt.template.manage", request.action().permissionKey());
            assertEquals(id, request.resource().resourceId());
            assertEquals("t", request.resource().tenantId());
            assertNull(request.context().workspaceId());
            assertEquals(actor, request.actor());
            return AuthorizationDecision.allow("RBAC");
        });
        try {
            TenantContext.set("t");
            mvc.perform(post(path).header("X-Template-Revision", service.snapshot(id).revision())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"templateBody":"v1","createdBy":"creator"}
                            """)).andExpect(status().isOk());
            assertEquals("editor", service.getCurrentVersion(id).createdBy());
            assertEquals("creator", service.getTemplate(id).owner());
            doReturn(AuthorizationDecision.deny("RBAC_DENY", "RBAC")).when(port).decide(any());
            mvc.perform(post(path).header("X-Template-Revision", service.snapshot(id).revision())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"templateBody":"v2"}
                            """)).andExpect(status().isForbidden());
            mvc.perform(get(path)).andExpect(status().isOk());
            mvc.perform(get(path + "/1.0.0")).andExpect(status().isOk());
            TenantContext.set("other");
            mvc.perform(get(path)).andExpect(status().isForbidden());
            mvc.perform(get(path + "/1.0.0")).andExpect(status().isForbidden());
            assertEquals(1, service.listVersions(id).size());
            verify(port, times(2)).decide(any());
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void createRejectsMalformedAndCoercedTextBeforePersistence() throws Exception {
        var service = mock(PromptTemplateService.class);
        var mvc = routes(service, mock(PromptSafetyPolicyService.class),
                mock(com.example.platform.prompt.PromptVersionAccess.class));
        for (var path : List.of("/api/prompts/templates", "/api/mcp/prompts/templates")) {
            for (var invalid : List.of("{", "null", "{\"name\":42,\"category\":\"local\"}",
                    "{\"name\":\"title\",\"category\":{}}",
                    "{\"name\":\"title\",\"category\":\"local\",\"tags\":[12]}")) {
                mvc.perform(post(path).requestAttr("jwt.subject", "member")
                        .requestAttr("jwt.tenantId", "tenant").contentType(MediaType.APPLICATION_JSON)
                        .content(invalid)).andExpect(status().isBadRequest());
            }
        }
        verifyNoInteractions(service);
    }

    @Test
    void webAndMcpOwnersAreUnambiguousAndCreationUsesTheAuthenticatedActor() throws Exception {
        var service = mock(PromptTemplateService.class);
        var policy = mock(PromptSafetyPolicyService.class);
        var access = mock(com.example.platform.prompt.PromptVersionAccess.class);
        var member = CanonicalActor.user("member", "tenant", Set.of("MEMBER"), "oidc");
        when(access.requireReader()).thenReturn(member);
        when(access.requireEditor("prompt-catalog")).thenReturn(member);
        var mvc = routes(service, policy, access);
        mvc.perform(get("/api/prompts/templates")).andExpect(status().isOk());
        when(service.snapshot("id")).thenReturn(new com.example.platform.prompt.domain.TemplateSnapshot(
                mock(com.example.platform.prompt.domain.PromptTemplate.class), "a".repeat(64)));
        mvc.perform(get("/api/prompts/templates/id")).andExpect(status().isOk());
        mvc.perform(get("/api/mcp/prompts/templates").header("X-API-Key", "same")).andExpect(status().isOk());
        mvc.perform(get("/api/mcp/prompts/templates/id").header("X-API-Key", "same")).andExpect(status().isOk());
        verify(service, times(2)).listTemplates();
        verify(service, times(2)).snapshot("id");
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

    @Test
    void requiredTextRejectsUnicodeSpacesAndSeparatorsWithoutTrimmingValidText() throws Exception {
        var service = mock(PromptTemplateService.class);
        var mvc = routes(service, mock(PromptSafetyPolicyService.class),
                mock(com.example.platform.prompt.PromptVersionAccess.class));
        for (String blank : List.of(" ", "　", "\u00a0", "\u2007", "\u202f", "\ufeff", "\u001c")) {
            for (String path : List.of("/api/prompts/templates", "/api/mcp/prompts/templates")) {
                var fields = new java.util.HashMap<>(java.util.Map.of("name", "value", "category", "value"));
                for (String key : path.contains("/mcp/") ? List.of("name") : List.of("name", "category")) {
                    fields.put(key, blank);
                    String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(fields);
                    var failure = assertThrows(jakarta.servlet.ServletException.class, () -> mvc.perform(post(path)
                            .requestAttr("jwt.subject", "member").requestAttr("jwt.tenantId", "tenant")
                            .contentType(MediaType.APPLICATION_JSON).content(json)));
                    assertInstanceOf(IllegalArgumentException.class, failure.getCause());
                    fields.put(key, "value");
                }
            }
        }
        verifyNoInteractions(service);
    }

    @Test
    void catalogMutationsRequireTheEditorBeforeAnyEffect() throws Exception {
        var service = mock(PromptTemplateService.class);
        var access = mock(com.example.platform.prompt.PromptVersionAccess.class);
        when(access.requireEditor(anyString())).thenThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN));
        var mvc = routes(service, mock(PromptSafetyPolicyService.class), access);
        var path = "/api/prompts/templates";
        mvc.perform(post(path).requestAttr("jwt.subject", "member").requestAttr("jwt.tenantId", "tenant")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"p\",\"category\":\"general\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(path + "/id").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"edit\"}"))
                .andExpect(status().isForbidden());
        for (var op : List.of("archive", "deprecate")) {
            mvc.perform(post(path + "/id/" + op)).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/mcp/prompts/templates").header("X-API-Key", "same")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"test\"}"))
                .andExpect(status().isForbidden());
        verify(access, times(2)).requireEditor("prompt-catalog");
        verify(access, times(3)).requireEditor("id");
        verifyNoInteractions(service);
    }

    @Test
    void mcpRequiresTheMatchingKeyEvenForCatalogReads() throws Exception {
        var service = mock(PromptTemplateService.class);
        var access = mock(com.example.platform.prompt.PromptVersionAccess.class);
        when(access.requireReader()).thenReturn(CanonicalActor.user("member", "tenant", Set.of(), "oidc"));
        var mvc = routes(service, mock(PromptSafetyPolicyService.class), access);
        var path = "/api/mcp/prompts/templates";
        for (var resource : List.of(path, path + "/id")) {
            mvc.perform(get(resource)).andExpect(status().isForbidden());
            mvc.perform(get(resource).header("X-API-Key", "different")).andExpect(status().isForbidden());
        }
        for (var operation : List.of("render", "validate")) {
            mvc.perform(post(path + "/id/" + operation).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"variables\":{}}")).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }
}
