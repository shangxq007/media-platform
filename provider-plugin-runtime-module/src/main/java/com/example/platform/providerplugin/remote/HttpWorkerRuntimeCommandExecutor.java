package com.example.platform.providerplugin.remote;

import com.example.platform.workerfabric.domain.*;
import com.example.platform.workerfabric.domain.providernative.*;
import com.example.platform.workerfabric.reuse.MaterializedExecutionInput;
import java.io.IOException;
import com.example.platform.sandbox.SandboxCancellation;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Platform-side RuntimeCommandExecutor; output still flows through the existing Artifact/completion fence. */
public final class HttpWorkerRuntimeCommandExecutor implements RuntimeCommandExecutor, AutoCloseable {
    private final URI endpoint;
    private final PhysicalHostId host;
    private final HttpClient client;
    private final WorkerRuntimeId runtime;
    private final WorkerRuntimeIncarnationId incarnation;
    private final String apiKey;
    private final WorkerHttpTimeouts timeouts;
    private final java.util.concurrent.ConcurrentMap<String,java.util.Set<BoundedWorkerOutputStream>> outputs=new java.util.concurrent.ConcurrentHashMap<>();
    public HttpWorkerRuntimeCommandExecutor(URI endpoint, WorkerRuntimeId runtime,
            WorkerRuntimeIncarnationId incarnation, String apiKey, WorkerHttpTimeouts timeouts) {
        this(endpoint, runtime, incarnation, apiKey, timeouts, null);
    }

    public HttpWorkerRuntimeCommandExecutor(URI endpoint, WorkerRuntimeId runtime,
            WorkerRuntimeIncarnationId incarnation, String apiKey, WorkerHttpTimeouts timeouts, PhysicalHostId host) {
        this.endpoint = Objects.requireNonNull(endpoint);
        this.host = host;
        if (endpoint.getHost() == null || endpoint.getQuery()!=null || endpoint.getFragment()!=null
                || !List.of("", "/").contains(endpoint.getPath()))
            throw new IllegalArgumentException("Expected a worker origin");
        if (!"https".equals(endpoint.getScheme()) && !("http".equals(endpoint.getScheme())
                && List.of("localhost", "127.0.0.1", "[::1]").contains(endpoint.getHost()))) {
            throw new IllegalArgumentException("Remote execution requires HTTPS outside loopback");
        }
        if (endpoint.getUserInfo() != null || apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("Explicit worker credentials and bounded timeout required");
        }
        this.runtime = Objects.requireNonNull(runtime);
        this.incarnation = Objects.requireNonNull(incarnation);
        this.apiKey = apiKey;
        this.timeouts = Objects.requireNonNull(timeouts);
        client = HttpClient.newBuilder().connectTimeout(timeouts.connect()).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    @Override public RuntimeCommandExecutor withCancellation(SandboxCancellation signal) {
        Objects.requireNonNull(signal);
        return (bundle, inputs) -> execute(bundle, inputs, signal);
    }

    @Override public ProviderExecutionOutput execute(RuntimeExecutionBundle bundle,
            List<MaterializedExecutionInput> inputs) throws IOException {
        return execute(bundle, inputs, SandboxCancellation.never());
    }

    private boolean matches(HttpHeaders headers, String correlation) {
        return headers.allValues("X-Execution-Context").equals(List.of(correlation))
                && headers.allValues("X-Worker-Runtime-Id").equals(List.of(runtime.value()))
                && headers.allValues("X-Worker-Incarnation").equals(List.of(incarnation.value()))
                && (host == null || headers.allValues("X-Worker-Host").equals(List.of(host.value())));
    }

    private ProviderExecutionOutput execute(RuntimeExecutionBundle bundle, List<MaterializedExecutionInput> inputs,
            SandboxCancellation signal) throws IOException {
        var context = WorkerInvocationCodec.context(bundle);
        var correlation = WorkerInvocationCodec.correlation(context);
        long started = System.nanoTime();
        var request = request("executions", WorkerInvocationCodec.encode(new RemoteWorkerInvocation(bundle, inputs)));
        if (signal.isCancellationRequested()) throw new InterruptedIOException("Cancelled before dispatch");
        var sent = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable stop = () -> {
            if (sent.compareAndSet(false, true)) {
                try { cancel(context); }
                catch (IOException ignored) { /* cancellation never establishes remote termination */ }
            }
        };
        var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        try {
            HttpResponse<InputStream> response;
            for (;;) {
                if (signal.isCancellationRequested()) {
                    discard(pending);
                    stop.run();
                    throw new InterruptedIOException("Cancelled awaiting headers; outcome unconfirmed");
                }
                try { response = pending.get(50, TimeUnit.MILLISECONDS); break; }
                catch (TimeoutException polling) {
                    if (System.nanoTime() - started >= timeouts.headers().toNanos()) {
                        discard(pending);
                        throw new HttpTimeoutException("Worker header deadline exceeded; outcome unconfirmed");
                    }
                }
            }
            var headers = response.headers();
            if (response.statusCode() != 200) {
                response.body().close();
                var code = ProviderNativeFailureCode.RUNTIME_EXECUTION_UNKNOWN;
                if (response.statusCode() == 422 && matches(headers, correlation)
                        && headers.allValues("X-Runtime-Failure").size() == 1) {
                    try { code = ProviderNativeFailureCode.valueOf(headers.firstValue("X-Runtime-Failure").orElseThrow()); }
                    catch (IllegalArgumentException ignored) { /* unknown outcome */ }
                }
                throw new ProviderNativeExecutionFailure(code, "Worker rejected or failed execution");
            }
            if (!matches(headers, correlation)) {
                response.body().close();
                throw new ProviderNativeExecutionFailure(ProviderNativeFailureCode.RUNTIME_BINDING_MISMATCH,
                        "Worker response did not confirm this exact execution context");
            }
            long length;
            String digest;
            try {
                var declared = headers.allValues("X-Output-Length");
                var hashes = headers.allValues("X-Output-SHA256");
                if (declared.size()!=1 || hashes.size()!=1) throw new IllegalArgumentException();
                length = Long.parseLong(declared.getFirst());
                digest = hashes.getFirst();
                if (length <= 0 || !digest.matches("[0-9a-f]{64}")
                        || headers.firstValueAsLong("Content-Length").orElse(length) != length)
                    throw new IllegalArgumentException();
            } catch (RuntimeException invalid) {
                response.body().close();
                throw new IOException("Invalid worker output metadata", invalid);
            }
            var holder=new java.util.concurrent.atomic.AtomicReference<BoundedWorkerOutputStream>();
            var body=new BoundedWorkerOutputStream(response.body(),started,timeouts,length,digest,signal,stop,()->outputs.computeIfPresent(correlation,(key,active)->{
                active.remove(holder.get());return active.isEmpty()?null:active;
            }));
            holder.set(body);
            outputs.compute(correlation,(key,active)->{if(active==null)active=java.util.concurrent.ConcurrentHashMap.newKeySet();active.add(body);return active;});
            body.start();
            return new ProviderExecutionOutput(body);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof IOException io) throw io;
            throw new IOException("Worker return unavailable; outcome unconfirmed", failure.getCause());
        } catch (InterruptedException interrupted) {
            discard(pending);
            stop.run();
            Thread.currentThread().interrupt();
            throw new ProviderNativeExecutionFailure(ProviderNativeFailureCode.RUNTIME_EXECUTION_UNKNOWN,
                    "Worker request interrupted; remote outcome is not confirmed");
        }
    }
    private static void discard(CompletableFuture<HttpResponse<InputStream>> pending) {
        pending.thenAccept(response -> {
            try { response.body().close(); } catch (IOException ignored) { /* already refused */ }
        });
        pending.cancel(true);
    }

    public void cancel(RuntimeExecutionContext context) throws IOException {
        var active=outputs.get(WorkerInvocationCodec.correlation(context));
        if(active!=null)for(var body:java.util.List.copyOf(active))body.abort(new java.io.InterruptedIOException("Worker output cancelled; remote outcome not yet confirmed"));
        try {
            var response = client.send(request("executions/cancel", WorkerInvocationCodec.encode(context)), HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()) {
                if (response.statusCode() != 202) throw new IOException("Worker did not acknowledge cancellation request");
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Cancellation interrupted", interrupted); }
    }
    private HttpRequest request(String path, byte[] body) {
        var builder = HttpRequest.newBuilder(endpoint.resolve("/api/remote-worker/" + path)).timeout(timeouts.headers())
                .header("Content-Type", "application/json").header("X-Worker-Api-Key", apiKey)
                .header("X-Worker-Runtime-Id", runtime.value()).header("X-Worker-Incarnation", incarnation.value())
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (host != null) builder.header("X-Worker-Host", host.value());
        return builder.build();
    }
    @Override public void close() {
        for(var active:outputs.values())for(var body:java.util.List.copyOf(active))body.abort(new IOException("Worker HTTP executor closed"));
        client.close();
    }
}
