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

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    public void rejectMalformedRequest() {
        // Never echo a configuration value or decoder detail.
    }

    @PostMapping
    public void upsert(@Valid @RequestBody UpsertConfigRequest request,
                       jakarta.servlet.http.HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        try (var parser = new com.fasterxml.jackson.core.JsonFactory().createParser(request.valueJson())) {
            if (parser.nextToken() == null || parser.skipChildren().nextToken() != null) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
            }
        } catch (java.io.IOException invalid) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        service.upsert(request.namespaceKey(), request.configKey(), request.valueJson());
    }
}