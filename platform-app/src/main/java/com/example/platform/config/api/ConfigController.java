package com.example.platform.config.api;

import com.example.platform.config.api.dto.UpsertConfigRequest;
import com.example.platform.config.app.ConfigService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/configs")
public class ConfigController {
    private final ConfigService service;
    public ConfigController(ConfigService service) { this.service = service; }

    // This namespace is global. A tenant administrator has no cross-tenant authority.
    private static void requirePlatformAdministrator(jakarta.servlet.http.HttpServletRequest request) {
        if (!Boolean.TRUE.equals(request.getAttribute("identity.platformAdministrator"))) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(defaultValue = "system") String namespace,
                                          jakarta.servlet.http.HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        return service.list(namespace);
    }

    @PostMapping
    public void upsert(@Valid @RequestBody UpsertConfigRequest request,
                       jakarta.servlet.http.HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        service.upsert(request.namespaceKey(), request.configKey(), request.valueJson());
    }
}