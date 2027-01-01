package com.example.platform.bmfprovider;

/** Admission checks shared by the API and the isolated BMF engine. */
public final class BmfProviderPlugin {

    private BmfProviderPlugin() {
    }

    /** Internal admission check; the public render contract carries no provider or workspace identity. */
    public static java.util.Optional<String> reverseWorkspaceIssue(int width, int height,
            java.math.BigInteger pictures, long byteLimit, boolean fullChroma) {
        return com.example.platform.bmf.BmfReversePictureWorkspace.rejection(width, height, pictures, byteLimit, fullChroma);
    }

    public static final long DEFAULT_REVERSE_WORKSPACE_BYTES =
            com.example.platform.bmf.BmfReversePictureWorkspace.DEFAULT_BYTES;
}
