package com.example.platform.sandbox.worker.api;

import com.example.platform.sandbox.worker.app.SandboxExecutionResult;
import com.example.platform.sandbox.worker.app.SandboxExecutionService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/sandbox")
public class SandboxWorkerController {
    private final SandboxExecutionService executionService;
    private final String runtime;
    private final byte[] apiCredential;
    private final String generation = UUID.randomUUID().toString();
    private final Map<String, AtomicBoolean> active = new HashMap<>();
    private final Map<String, Long> issued = new HashMap<>();
    private boolean withdrawn;

    public SandboxWorkerController(SandboxExecutionService service,
            @Value("${sandbox.worker.api-key-file:}") String keyFile) throws IOException {
        executionService = service;
        apiCredential = loadCredential(keyFile);
        runtime = apiCredential == null || !service.hasQualifiedOutputs() ? "unknown" : service.detectPythonRuntime();
    }

    private static byte[] loadCredential(String file) throws IOException {
        if (file.isBlank()) return null;
        Path path = Path.of(file);
        if (!path.equals(path.toRealPath()) || !Files.isRegularFile(path)
                || !Files.getOwner(path).equals(Files.getOwner(Path.of("/proc/self")))
                || ((int) Files.getAttribute(path, "unix:mode") & 0077) != 0 || Files.size(path) > 256) {
            throw new IOException("Private sandbox API credential required");
        }
        String key = Files.readString(path).strip();
        if (!key.matches("[A-Za-z0-9_-]{43,128}")) throw new IOException("Invalid sandbox API credential");
        return ("Bearer " + key).getBytes(StandardCharsets.US_ASCII);
    }

    boolean authorized(HttpHeaders headers) {
        String value = headers.getFirst(HttpHeaders.AUTHORIZATION);
        return apiCredential != null && value != null && headers.get(HttpHeaders.AUTHORIZATION).size() == 1
                && single(headers, "X-Sandbox-Role") && "API".equals(headers.getFirst("X-Sandbox-Role"))
                && MessageDigest.isEqual(apiCredential, value.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean single(HttpHeaders headers, String name) {
        return headers.getFirst(name) != null && headers.get(name).size() == 1;
    }

    private boolean bound(HttpHeaders headers) {
        return single(headers, "X-Sandbox-Generation") && single(headers, "X-Sandbox-Request")
                && generation.equals(headers.getFirst("X-Sandbox-Generation"));
    }

    private boolean ready() {
        return !withdrawn && executionService.hasQualifiedOutputs() && apiCredential != null && !runtime.equals("unknown");
    }

    @PostMapping("/session")
    public synchronized ResponseEntity<String> session(@RequestHeader HttpHeaders headers) {
        if (!authorized(headers)) return ResponseEntity.status(403).build();
        if (!ready()) return ResponseEntity.status(503).build();
        long now = System.nanoTime();
        issued.values().removeIf(deadline -> now - deadline >= 0);
        if (issued.size() >= 64) return ResponseEntity.status(429).build();
        String id = UUID.randomUUID().toString();
        issued.put(id, now + java.util.concurrent.TimeUnit.SECONDS.toNanos(15));
        return ResponseEntity.ok(generation + "/" + id);
    }

    @PostMapping("/execute")
    public ResponseEntity<?> execute(@RequestHeader HttpHeaders headers, @RequestBody SandboxExecuteRequest request) {
        String id = headers.getFirst("X-Sandbox-Request");
        AtomicBoolean cancellation = new AtomicBoolean();
        synchronized (this) {
            if (!authorized(headers)) return ResponseEntity.status(403).build();
            if (!ready()) return ResponseEntity.status(503).build();
            Long deadline = bound(headers) ? issued.remove(id) : null;
            if (deadline == null || System.nanoTime() - deadline >= 0) {
                return ResponseEntity.status(409).build();
            }
            active.put(id, cancellation);
        }
        SandboxExecutionResult result;
        try {
            result = executionService.execute(request.language(), request.code(), request.timeoutMs(), cancellation::get);
        } finally {
            synchronized (this) {
                active.remove(id);
            }
        }
        // Acknowledged cancellation fences late success. Only signal cancellation
        // completion after the launcher has confirmed process and stream cleanup.
        if (cancellation.get() && result.status() != SandboxExecutionResult.Status.ERROR) {
            result = SandboxExecutionResult.cancelled();
        }
        SandboxExecuteResponse response = new SandboxExecuteResponse(
                result.status().name(), result.stdout(), result.stderr(), result.exitCode(),
                result.durationMs(), result.truncated(), result.errorCode(), result.message(),
                "sandbox-worker-1", runtime);
        int status = switch (result.status()) {
            case SUCCESS -> 200;
            case TIMEOUT -> 504;
            case DENIED -> 403;
            case FAILED -> 400;
            case CANCELLED -> 409;
            case ERROR -> 500;
        };
        return ResponseEntity.status(status).body(response);
    }

    @PostMapping("/cancel")
    public synchronized ResponseEntity<Void> cancel(@RequestHeader HttpHeaders headers) {
        if (!authorized(headers)) return ResponseEntity.status(403).build();
        if (!bound(headers)) return ResponseEntity.status(409).build();
        String id = headers.getFirst("X-Sandbox-Request");
        Long deadline = issued.remove(id);
        if (deadline != null && System.nanoTime() - deadline < 0) return ResponseEntity.accepted().build();
        var job = active.get(id);
        if (job == null) return ResponseEntity.notFound().build();
        job.set(true);
        return ResponseEntity.accepted().build();
    }

    @EventListener(ContextClosedEvent.class)
    public synchronized void withdraw() {
        withdrawn = true;
        issued.clear();
        active.values().forEach(flag -> flag.set(true));
    }

    @GetMapping("/healthz")
    public synchronized ResponseEntity<Map<String, Object>> health() {
        boolean up = ready();
        return ResponseEntity.status(up ? 200 : 503)
                .body(Map.of("status", up ? "UP" : "DOWN", "service", "sandbox-worker"));
    }

    record SandboxExecuteRequest(
            String language,
            String code,
            long timeoutMs,
            Map<String, String> metadata
    ) {
        SandboxExecuteRequest {
            language = language != null ? language : "";
            code = code != null ? code : "";
            timeoutMs = timeoutMs > 0 ? timeoutMs : 5_000;
            metadata = metadata != null ? metadata : Map.of();
        }
    }

    record SandboxExecuteResponse(
            String status,
            String stdout,
            String stderr,
            int exitCode,
            long durationMs,
            boolean truncated,
            String errorCode,
            String message,
            String workerId,
            String runtime
    ) {}
}
