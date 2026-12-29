package com.example.platform.render.integration.extension;

import com.example.platform.extension.api.port.*;
import com.example.platform.extension.app.ToolRegistry;
import com.example.platform.extension.domain.*;
import com.example.platform.sandbox.LocalSandboxProcessExecutionAdapter;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Actual bounded sandbox process; no provider or rendering capability is claimed. */
class ExtensionSandboxToolRunnerAdapterTest {
    @TempDir Path workspace;
    @Test void publicToolPortExecutesAllowedArgumentsThroughTheCanonicalSandbox() throws Exception {
        ToolCatalog tools=new ToolRegistry();String executable=Path.of("/usr/bin/printf").toRealPath().toString();
        tools.registerExecutable("print",executable);
        tools.registerTool(new ToolDefinition("print","Print","test",executable,List.of(),ToolExecutionSafetyPolicy.defaults()));
        ProcessToolRunner runner=new ExtensionSandboxToolRunnerAdapter(tools,new LocalSandboxProcessExecutionAdapter());
        var result=runner.execute(new ToolExecutionRequest("print",List.of("%s","literal ; text"),Map.of(),workspace.toString(),5000));
        assertEquals(0,result.exitCode(),result.stderr());assertEquals("literal ; text",result.stdout());assertFalse(result.timedOut());
    }
    @Test
    void registeredAndSuppliedLimitsCannotBeRaisedByTheRequest() throws Exception {
        var catalog = new ToolRegistry();
        String executable = Path.of("/usr/bin/printf").toRealPath().toString();
        catalog.registerExecutable("print", executable);
        var registered = new ToolExecutionSafetyPolicy(5000, workspace.toString(), 5, List.of(), false);
        catalog.registerTool(new ToolDefinition("print", "Print", "test", executable, List.of(), registered));
        var runner = new ExtensionSandboxToolRunnerAdapter(catalog, new LocalSandboxProcessExecutionAdapter());
        var request = new ToolExecutionRequest("print", List.of("%s", "1234567"), Map.of(),
                workspace.toString(), 10000);

        var limited = runner.execute(request);
        assertTrue(limited.isSuccess(), limited.stderr());
        assertTrue(limited.truncated());
        assertEquals("12345", limited.stdout());
        var tighter = runner.execute(request, new ToolExecutionSafetyPolicy(5000, null, 3, List.of(), false));
        assertTrue(tighter.isSuccess(), tighter.stderr());
        assertTrue(tighter.truncated());
        assertEquals("123", tighter.stdout());
    }

    @Test
    void registeredTimeoutStopsLongerRequest() throws Exception {
        var catalog = new ToolRegistry();
        String executable = Path.of("/usr/bin/sleep").toRealPath().toString();
        catalog.registerExecutable("wait", executable);
        var registered = new ToolExecutionSafetyPolicy(250, null, 4096, List.of(), false);
        catalog.registerTool(new ToolDefinition("wait", "Wait", "test", executable, List.of(), registered));
        var runner = new ExtensionSandboxToolRunnerAdapter(catalog, new LocalSandboxProcessExecutionAdapter());
        var result = runner.execute(new ToolExecutionRequest("wait", List.of("2"), Map.of(),
                workspace.toString(), 5000));
        assertTrue(result.timedOut(), result.stderr());
        assertFalse(result.isSuccess());
    }

    @Test
    void unsupportedOrMismatchedPolicyIsRejectedBeforeLaunch() throws Exception {
        var catalog = new ToolRegistry();
        String executable = Path.of("/usr/bin/printf").toRealPath().toString();
        catalog.registerExecutable("print", executable);
        var runner = new ExtensionSandboxToolRunnerAdapter(catalog, (args, root, cwd, inputs, env, timeout, cap, stop) -> {
            throw new AssertionError("rejected policy must not launch a process");
        });
        var request = new ToolExecutionRequest("print", List.of(), Map.of(), workspace.toString(), 5000);
        for (var invalid : List.of(
                new ToolExecutionSafetyPolicy(5000, null, 8, List.of(), true),
                new ToolExecutionSafetyPolicy(5000, null, 8, List.of("out"), false),
                new ToolExecutionSafetyPolicy(5000, Files.createDirectory(workspace.resolve("else")).toString(),
                        8, List.of(), false))) {
            catalog.registerTool(new ToolDefinition("print", "Print", "test", executable, List.of(), invalid));
            assertThrows(IllegalArgumentException.class, () -> runner.execute(request));
            catalog.registerTool(new ToolDefinition("print", "Print", "test", executable, List.of(),
                    ToolExecutionSafetyPolicy.defaults()));
            assertThrows(IllegalArgumentException.class, () -> runner.execute(request, invalid));
        }
    }

    @Test void unregisteredExecutableCannotExecuteOrWrite() {
        ToolCatalog tools=new ToolRegistry();var runner=new ExtensionSandboxToolRunnerAdapter(tools,new LocalSandboxProcessExecutionAdapter());
        Path marker=workspace.resolve("denied");
        assertThrows(IllegalArgumentException.class,()->runner.run(new ToolRunRequest("/usr/bin/touch",List.of(marker.toString()),5000)));
        assertFalse(Files.exists(marker));assertTrue(tools.listTools().isEmpty());
    }
}
