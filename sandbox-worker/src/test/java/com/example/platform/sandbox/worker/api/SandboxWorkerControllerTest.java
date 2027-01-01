package com.example.platform.sandbox.worker.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.sandbox.worker.app.SandboxExecutionResult;
import com.example.platform.sandbox.worker.app.SandboxExecutionService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;

class SandboxWorkerControllerTest {
    private final SandboxExecutionService service = mock(SandboxExecutionService.class);
    private final HttpHeaders headers = new HttpHeaders();
    private final SandboxWorkerController.SandboxExecuteRequest request =
            new SandboxWorkerController.SandboxExecuteRequest("python", "print(1)", 500, null);
    private SandboxWorkerController worker;
    private Path key;

    @BeforeEach
    void setUp(@TempDir Path tmp) throws Exception {
        key = Files.createFile(tmp.resolve("key"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")));
        String credential = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        Files.writeString(key, credential);
        when(service.hasQualifiedOutputs()).thenReturn(true);
        when(service.detectPythonRuntime()).thenReturn("python:3.10.12");
        worker = new SandboxWorkerController(service, key.toString());
        headers.setBearerAuth(credential);
        headers.set("X-Sandbox-Role", "API");
    }

    private HttpHeaders reserve() {
        String[] fields = worker.session(headers).getBody().split("/");
        HttpHeaders bound = new HttpHeaders();
        bound.addAll(headers);
        bound.set("X-Sandbox-Generation", fields[0]);
        bound.set("X-Sandbox-Request", fields[1]);
        return bound;
    }

    @Test
    void missingCredentialAndWrongRoleFailClosed() throws Exception {
        assertEquals(503, new SandboxWorkerController(service, "").health().getStatusCode().value());
        assertEquals(403, worker.execute(new HttpHeaders(), request).getStatusCode().value());
        headers.set("X-Sandbox-Role", "WORKER");
        assertEquals(403, worker.session(headers).getStatusCode().value());
        assertEquals(403, worker.cancel(headers).getStatusCode().value());
        headers.add("X-Sandbox-Role", "API");
        assertEquals(403, worker.session(headers).getStatusCode().value());
        when(service.hasQualifiedOutputs()).thenReturn(false);
        assertEquals(503, worker.health().getStatusCode().value());
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(java.io.IOException.class, () -> new SandboxWorkerController(service, key.toString()));
    }

    @Test
    void restartWithdrawalAndPrecancelRevokeTickets() throws Exception {
        var job = reserve();
        var next = new SandboxWorkerController(service, key.toString());
        assertEquals(409, next.execute(job, request).getStatusCode().value());
        assertEquals(409, next.cancel(job).getStatusCode().value());
        assertEquals(202, worker.cancel(job).getStatusCode().value());
        assertEquals(409, worker.execute(job, request).getStatusCode().value());
        var pending = reserve();
        worker.withdraw();
        assertEquals(503, worker.session(headers).getStatusCode().value());
        assertEquals(503, worker.execute(pending, request).getStatusCode().value());
        verify(service, never()).execute(any(), any(), anyLong(), any());
    }

    @Test
    void acceptedCancellationDiscardsLateOutput() {
        var job = reserve();
        when(service.execute(any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            assertEquals(202, worker.cancel(job).getStatusCode().value());
            assertTrue(invocation.getArgument(3, SandboxCancellation.class).isCancellationRequested());
            return SandboxExecutionResult.success("late", false);
        });
        var response = worker.execute(job, request);
        assertEquals(409, response.getStatusCode().value());
        var body = (SandboxWorkerController.SandboxExecuteResponse) response.getBody();
        assertEquals("CANCELLED", body.status());
        assertEquals("", body.stdout());
        assertEquals(404, worker.cancel(job).getStatusCode().value());
        assertEquals(409, worker.execute(job, request).getStatusCode().value());
        verify(service).execute(any(), any(), anyLong(), any());
    }
}
