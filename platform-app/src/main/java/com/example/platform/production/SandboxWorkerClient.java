package com.example.platform.production;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** Internal API-side transport. No public request mapping or billing authority.
 * Each handle pins a single worker process and may be used only once.
 */
final class SandboxWorkerClient implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String authorization;
    private final URI endpoint;
    private final HttpClient http;

    SandboxWorkerClient(String role, String baseUrl, Path keyFile) throws IOException {
        if (!"API".equals(role)) throw new IllegalArgumentException("Only the API can call the sandbox");
        if (!"http://127.0.0.1:8091".equals(baseUrl) && !"https://sandbox-worker:8091".equals(baseUrl)) {
            throw new IllegalArgumentException("Private sandbox endpoint required");
        }
        if (!keyFile.equals(keyFile.toRealPath()) || !Files.isRegularFile(keyFile)
                || !Files.getOwner(keyFile).equals(Files.getOwner(Path.of("/proc/self")))
                || ((int) Files.getAttribute(keyFile, "unix:mode") & 0077) != 0 || Files.size(keyFile) > 256) {
            throw new IOException("Private API credential required");
        }
        String key = Files.readString(keyFile).strip();
        if (!key.matches("[A-Za-z0-9_-]{43,128}")) throw new IOException("Invalid sandbox API credential");
        authorization = "Bearer " + key;
        endpoint = URI.create(baseUrl + "/v1/sandbox/");
        http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1)).build();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(8))
                .header("Authorization", authorization).header("X-Sandbox-Role", "API");
    }

    Job reserve() throws IOException, InterruptedException {
        var response = http.send(request("session").POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("Sandbox unavailable");
        String[] binding = response.body().split("/", -1);
        if (binding.length != 2) throw new IOException("Invalid sandbox session");
        return new Job(UUID.fromString(binding[0]), UUID.fromString(binding[1]));
    }

    final class Job {
        private final UUID generation;
        private final UUID id;

        private Job(UUID generation, UUID id) {
            this.generation = generation;
            this.id = id;
        }

        private HttpRequest.Builder bound(String action) {
            return request(action).header("X-Sandbox-Generation", generation.toString())
                    .header("X-Sandbox-Request", id.toString());
        }

        JsonNode execute(String python) throws IOException, InterruptedException {
            byte[] data = JSON.writeValueAsBytes(Map.of("language", "python", "code", python, "timeoutMs", 5000));
            var send = bound("execute").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(data)).build();
            var response = http.send(send, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if ((status != 200 && status != 409) || response.body().length == 0) {
                throw new IOException("Sandbox refused execution: " + status);
            }
            JsonNode result = JSON.readTree(response.body());
            String expected = status == 200 ? "SUCCESS" : "CANCELLED";
            if (!expected.equals(result.path("status").asText())) throw new IOException("Unexpected sandbox reply");
            return result;
        }

        boolean cancel() throws IOException, InterruptedException {
            var send = bound("cancel").POST(HttpRequest.BodyPublishers.noBody()).build();
            return http.send(send, HttpResponse.BodyHandlers.discarding()).statusCode() == 202;
        }

        void verifyRuntime() throws IOException, InterruptedException {
            var reply = execute("import sys; print('.'.join(map(str, sys.version_info[:3])))");
            String version = reply.path("stdout").asText().strip();
            if (!version.matches("3[.][0-9]{1,3}[.][0-9]{1,3}")
                    || !("python:" + version).equals(reply.path("runtime").asText())) {
                throw new IOException("Sandbox interpreter mismatch");
            }
        }
    }

    @Override
    public void close() {
        http.close();
    }
}
