package com.example.platform.extension.api;

import com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo;
import com.example.platform.extension.app.CliToolInvocationService;
import com.example.platform.extension.app.ExtensionAuditService;
import com.example.platform.extension.app.ExtensionRegistryService;
import com.example.platform.extension.domain.ExtensionAuditEvent;
import com.example.platform.shared.web.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/extensions")
public class ExtensionController {

    private final ExtensionRegistryService registryService;
    private final CliToolInvocationService cliToolInvocationService;
    private final ExtensionAuditService auditService;

    public ExtensionController(ExtensionRegistryService registryService,
            CliToolInvocationService cliToolInvocationService, ExtensionAuditService auditService) {
        this.registryService = registryService;
        this.cliToolInvocationService = cliToolInvocationService;
        this.auditService = auditService;
    }

    /** These are platform-wide operations. Resolve membership before binding a tool request. */
    @ModelAttribute
    void requirePlatformAdministrator(HttpServletRequest request) {
        String tenant = TenantContext.get();
        if (tenant == null || tenant.isBlank() || !tenant.equals(request.getAttribute("jwt.tenantId"))
                || !(request.getAttribute("identity.accountId") instanceof String account) || account.isBlank()
                || !Boolean.TRUE.equals(request.getAttribute("identity.platformAdministrator"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Platform administration required");
        }
    }

    @GetMapping("/catalog")
    public List<ExtensionInfo> listExtensions() {
        return registryService.listExtensions();
    }

    @GetMapping("/{key}")
    public ResponseEntity<ExtensionInfo> getExtension(@PathVariable String key) {
        return registryService.getExtension(key)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{key}/history")
    public ResponseEntity<List<ExtensionRegistryService.ExtensionVersionRecord>> getVersionHistory(
            @PathVariable String key) {
        return ResponseEntity.ok(registryService.getVersionHistory(key));
    }

    @GetMapping("/cli-tools")
    public Map<String, List<String>> listCliTools() {
        return Map.of("tools", cliToolInvocationService.listToolKeys());
    }

    @PostMapping("/cli-tools/{toolKey}/run")
    public Map<String, Object> runCliTool(
            @PathVariable String toolKey, @RequestBody(required = false) CliToolRunBody body) {
        Map<String, String> params = body != null && body.params() != null ? body.params() : Map.of();
        var result = cliToolInvocationService.run(toolKey, params);
        // Even an authorized recipe may print private paths or tool configuration.
        return Map.of("exitCode", result.exitCode());
    }

    @GetMapping("/{key}/audit-events")
    public List<ExtensionAuditEvent> getAuditEvents(@PathVariable String key) {
        return auditService.getEventsByExtension(key);
    }

    @GetMapping("/audit-events/recent")
    public List<ExtensionAuditEvent> getRecentAuditEvents(
            @RequestParam(defaultValue = "50") int limit) {
        if (limit < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid event limit");
        return auditService.getRecentEvents(limit);
    }
}
