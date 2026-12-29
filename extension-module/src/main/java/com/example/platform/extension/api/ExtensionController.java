package com.example.platform.extension.api;

import com.example.platform.extension.api.port.ExtensionQueries.ExtensionInfo;
import com.example.platform.extension.api.port.ToolRunner;
import com.example.platform.extension.app.CliToolInvocationService;
import com.example.platform.extension.app.ExtensionAuditService;
import com.example.platform.extension.app.ExtensionRegistryService;
import com.example.platform.extension.domain.ExtensionAuditEvent;
import com.example.platform.extension.domain.ToolRunRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/extensions")
public class ExtensionController {

    private final ExtensionRegistryService registryService;
    private final ToolRunner toolRunner;
    private final CliToolInvocationService cliToolInvocationService;
    private final ExtensionAuditService auditService;

    public ExtensionController(ExtensionRegistryService registryService, ToolRunner toolRunner,
            CliToolInvocationService cliToolInvocationService, ExtensionAuditService auditService) {
        this.registryService = registryService;
        this.toolRunner = toolRunner;
        this.cliToolInvocationService = cliToolInvocationService;
        this.auditService = auditService;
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

    @PostMapping("/tool-run")
    public Map<String, Object> runTool(@RequestBody ToolRunRequest request) {
        var result = toolRunner.run(request);
        return Map.of("exitCode", result.exitCode(), "stdout", result.stdout(), "stderr", result.stderr());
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
        return Map.of("exitCode", result.exitCode(), "stdout", result.stdout(), "stderr", result.stderr());
    }

    @GetMapping("/{key}/audit-events")
    public List<ExtensionAuditEvent> getAuditEvents(@PathVariable String key) {
        return auditService.getEventsByExtension(key);
    }

    @GetMapping("/audit-events/recent")
    public List<ExtensionAuditEvent> getRecentAuditEvents(
            @RequestParam(defaultValue = "50") int limit) {
        return auditService.getRecentEvents(limit);
    }
}
