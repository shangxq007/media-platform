package com.example.platform.production;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SandboxRuntimeCheckTest {
    @Test
    void nonApiRolesDoNotLoadSandboxSecrets() {
        for (String role : new String[]{"WORKER", "WORKFLOW_WORKER", "COMBINED"}) {
            var env = new MockEnvironment().withProperty("platform.runtime.role", role);
            assertDoesNotThrow(() -> new SandboxRuntimeCheck(env).run(null));
            assertThrows(IllegalArgumentException.class,
                    () -> new SandboxWorkerClient(role, "http://127.0.0.1:8091", Path.of("unused")));
        }
    }

    @Test
    void apiRequiresAnExplicitExternalPythonPolicyAndPrivateOrigin() {
        var env = new MockEnvironment().withProperty("platform.runtime.role", "API")
                .withProperty("app.sandbox.execution-mode", "in-process")
                .withProperty("app.sandbox.allowed-languages", "python");
        assertThrows(IllegalStateException.class, () -> new SandboxRuntimeCheck(env).run(null));
        env.setProperty("app.sandbox.execution-mode", "external");
        env.setProperty("app.sandbox.allowed-languages", "none");
        assertThrows(IllegalStateException.class, () -> new SandboxRuntimeCheck(env).run(null));
        for (String origin : new String[]{"https://example.invalid", "http://sandbox-worker:8091",
                "http://127.0.0.1:8091@invalid", "http://127.0.0.1:8091/path"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SandboxWorkerClient("API", origin, Path.of("unused")));
        }
    }
}
