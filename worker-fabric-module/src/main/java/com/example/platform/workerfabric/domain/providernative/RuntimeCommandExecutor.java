package com.example.platform.workerfabric.domain.providernative;

import com.example.platform.workerfabric.reuse.MaterializedExecutionInput;
import java.io.IOException;
import java.util.List;

/** Executes already-adapted runtime commands without acquiring lifecycle or output authority. */
@FunctionalInterface
@org.springframework.modulith.NamedInterface("runtime")
public interface RuntimeCommandExecutor {
    /** An invocation-specific view. Unsupported executors must never ignore cancellation. */
    default RuntimeCommandExecutor withCancellation(com.example.platform.sandbox.SandboxCancellation signal) {
        throw new ProviderNativeExecutionFailure(ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS,
                "runtime command executor does not support controlled cancellation");
    }

    ProviderExecutionOutput execute(
            RuntimeExecutionBundle executionBundle,
            List<MaterializedExecutionInput> runtimeLocalInputs) throws IOException;
}
