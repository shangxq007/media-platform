package com.example.platform.identity.api;

import com.example.platform.identity.app.IdentityAccessService;
import com.example.platform.identity.app.TenantProjectService;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.web.TenantContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/identity/access")
public class IdentityController {
    private final IdentityAccessService service;
    private final CanonicalActorResolver actors;

    private final TenantProjectService tenants;

    public IdentityController(IdentityAccessService service, CanonicalActorResolver actors, TenantProjectService tenants) {
        this.tenants = tenants;
        this.actors = actors;
        this.service = service;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return service.overview(tenants.requireTenantAdministrator(TenantContext.get()));
    }

    @GetMapping("/service-accounts")
    public List<Map<String, String>> serviceAccounts() {
        return service.serviceAccounts(tenants.requireTenantAdministrator(TenantContext.get()));
    }

    @GetMapping("/validate")
    public Map<String, Object> validate(@RequestHeader(value = "X-API-Key", required = false) String apiKey) {
        String principal = actors.resolveCurrentActor()
                .filter(actor -> actor.tenantId() != null && actor.tenantId().equals(TenantContext.get()))
                .flatMap(actor -> service.matchingPrincipal(apiKey, actor.tenantId(), actor.actorId()))
                .orElse(null);
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("valid", principal != null);
        result.put("principal", principal);
        return result;
    }
}
