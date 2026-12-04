package com.example.platform.bmfprovider;

import com.example.platform.bmf.BmfExecutionBackend;
import com.example.platform.providerplugin.ProviderPluginContribution;
import com.example.platform.sandbox.execution.ExecutionBackend;

/**
 * The one place where the composition root connects BMF to the provider-plugin runtime.
 *
 * <p>The generic provider-plugin host and the BMF engine module never reference each other; the
 * composition root asks this bridge for the BMF contribution and the BMF execution backend.
 */
public final class BmfProviderPlugin {

    private BmfProviderPlugin() {
    }

    /** The in-process provider contribution (identity and runtime bundle verification stay in BMF). */
    public static ProviderPluginContribution contribution() {
        return new BmfProviderExtension();
    }

    /** Internal admission check; the public render contract carries no provider or workspace identity. */
    public static java.util.Optional<String> reverseWorkspaceIssue(int width, int height,
            java.math.BigInteger pictures, long byteLimit) {
        return reverseWorkspaceIssue(width, height, pictures, byteLimit, false);
    }

    public static java.util.Optional<String> reverseWorkspaceIssue(int width, int height,
            java.math.BigInteger pictures, long byteLimit, boolean fullChroma) {
        return com.example.platform.bmf.BmfReversePictureWorkspace.rejection(width, height, pictures, byteLimit, fullChroma);
    }

    public static final long DEFAULT_REVERSE_WORKSPACE_BYTES =
            com.example.platform.bmf.BmfReversePictureWorkspace.DEFAULT_BYTES;

    /** The BMF execution backend, contributed only when the BMF provider flag is enabled. */
    public static ExecutionBackend executionBackend() {
        return new BmfExecutionBackend();
    }
}
