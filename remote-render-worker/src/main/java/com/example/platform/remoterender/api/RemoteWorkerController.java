package com.example.platform.remoterender.api;

import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.remoterender.app.RemoteRenderService;
import com.example.platform.providerplugin.remote.*;
import com.example.platform.workerfabric.domain.providernative.*;
import java.io.IOException;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletResponse;

/** Authenticated fixed-command transport. No registration, scheduling, job status or completion authority. */
@RestController
@RequestMapping("/api/remote-worker")
public class RemoteWorkerController {
    private final RemoteRenderService execution;
    public RemoteWorkerController(RemoteRenderService execution) { this.execution = execution; }

    // One authenticated client for this renderer lifetime. A check can never acquire a new renderer.
    private volatile Pair owner;
    private record Pair(String nonce, ProviderBindingPin pin) {}

    private static String single(HttpServletRequest request, String field) {
        var values = java.util.Collections.list(request.getHeaders(field));
        if (values.size() != 1 || values.getFirst().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Expected one worker identity");
        }
        return values.getFirst();
    }

    private Pair peer(HttpServletRequest request, ProviderBindingPin pin) {
        if (!request.isSecure()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        requireHost(request);
        var nonce = single(request, "X-Worker-Pair");
        if (!java.util.UUID.fromString(nonce).toString().equals(nonce)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return new Pair(nonce, pin);
    }

    @PostMapping("/pair")
    public ResponseEntity<Void> pair(HttpServletRequest request) throws IOException {
        return verify(request, false);
    }

    @PostMapping("/pair/check")
    public ResponseEntity<Void> check(HttpServletRequest request) throws IOException {
        return verify(request, true);
    }

    private ResponseEntity<Void> verify(HttpServletRequest request, boolean check) throws IOException {
        var node = single(request, "X-Worker-Runtime-Id");
        var candidate = peer(request, WorkerInvocationCodec.decode(body(request), ProviderBindingPin.class));
        var incarnation = execution.rendererIdentity(node, candidate.pin());
        if (check) execution.requireRuntime(node, single(request, "X-Worker-Incarnation"));
        else if (request.getHeader("X-Worker-Incarnation") != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        synchronized (this) {
            if (!check && owner == null) owner = candidate;
            if (!candidate.equals(owner)) throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header("X-Worker-Runtime-Id", node).header("X-Worker-Host", execution.physicalHost())
                .header("X-Worker-Incarnation", incarnation).header("X-Worker-Pair", candidate.nonce()).build();
    }

    private void requireOwner(HttpServletRequest request, ProviderBindingPin pin) {
        if (!peer(request, pin).equals(owner)) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    @PostMapping("/executions")
    public void execute(HttpServletRequest request, HttpServletResponse response) throws IOException {
        execution.requireRuntime(single(request, "X-Worker-Runtime-Id"), single(request, "X-Worker-Incarnation"));
        requireHost(request);
        var invocation = WorkerInvocationCodec.decode(body(request), RemoteWorkerInvocation.class);
        requireOwner(request, invocation.bundle().providerBindingPin());
        String correlation = WorkerInvocationCodec.correlation(WorkerInvocationCodec.context(invocation.bundle()));
        request.setAttribute("executionCorrelation", correlation);
        // Keep ownership in this request, including header failures and interrupted writes.
        try (var output = execution.execute(request.getHeader("X-Worker-Runtime-Id"),
                request.getHeader("X-Worker-Incarnation"), invocation)) {
            var measured = (RemoteRenderService.MeasuredBody) output.content();
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setContentLengthLong(measured.length());
            response.setHeader("X-Output-Length", Long.toString(measured.length()));
            response.setHeader("X-Output-SHA256", measured.digest());
            response.setHeader("X-Worker-Host", execution.physicalHost());
            response.setHeader("X-Worker-Runtime-Id", request.getHeader("X-Worker-Runtime-Id"));
            response.setHeader("X-Worker-Incarnation", request.getHeader("X-Worker-Incarnation"));
            response.setHeader("X-Execution-Context", correlation);
            var target = response.getOutputStream();
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = measured.read(buffer, 0, buffer.length)) >= 0;) {
                target.write(buffer, 0, count);
            }
        }
    }

    private void requireHost(HttpServletRequest request) {
        var values = java.util.Collections.list(request.getHeaders("X-Worker-Host"));
        if (!values.equals(java.util.List.of(execution.physicalHost()))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Worker host mismatch");
        }
    }

    @PostMapping("/executions/cancel")
    public ResponseEntity<Map<String, String>> cancel(HttpServletRequest request) throws IOException {
        execution.requireRuntime(single(request, "X-Worker-Runtime-Id"), single(request, "X-Worker-Incarnation"));
        requireHost(request);
        var context = WorkerInvocationCodec.decode(body(request), RuntimeExecutionContext.class);
        requireOwner(request, context.providerBindingPin());
        if (!execution.cancel(request.getHeader("X-Worker-Runtime-Id"), request.getHeader("X-Worker-Incarnation"), context)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.accepted().header("X-Worker-Host", execution.physicalHost())
                .header("X-Worker-Runtime-Id", request.getHeader("X-Worker-Runtime-Id"))
                .header("X-Worker-Incarnation", request.getHeader("X-Worker-Incarnation"))
                .header("X-Execution-Context", WorkerInvocationCodec.correlation(context)).body(Map.of("observation", "CANCELLATION_REQUESTED"));
    }

    private static byte[] body(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(4 * 1024 * 1024 + 1);
        if (bytes.length > 4 * 1024 * 1024) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        return bytes;
    }
    @ExceptionHandler(ProviderNativeExecutionFailure.class)
    ResponseEntity<Map<String, String>> failure(ProviderNativeExecutionFailure failure, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).header("X-Runtime-Failure", failure.code().name())
                .headers(headers -> {
                    if (request.getAttribute("executionCorrelation") instanceof String id) {
                        headers.set("X-Execution-Context", id);
                        headers.set("X-Worker-Runtime-Id", request.getHeader("X-Worker-Runtime-Id"));
                        headers.set("X-Worker-Incarnation", request.getHeader("X-Worker-Incarnation"));
                        headers.set("X-Worker-Host", execution.physicalHost());
                    }
                })
                .body(Map.of("code", failure.code().name()));
    }
    @ExceptionHandler({IllegalArgumentException.class, com.fasterxml.jackson.core.JsonProcessingException.class})
    ResponseEntity<Map<String, String>> malformed(Exception failure) {
        return ResponseEntity.badRequest().body(Map.of("code", "MALFORMED_RUNTIME_INVOCATION"));
    }
}
