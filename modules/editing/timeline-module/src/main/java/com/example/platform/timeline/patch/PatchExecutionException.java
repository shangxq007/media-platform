package com.example.platform.timeline.patch;

/**
 * Exception thrown during patch execution (precondition failure, etc).
 */
public class PatchExecutionException extends RuntimeException {
    private final PatchError error;

    public PatchExecutionException(String message) {
        this(new PatchError(PatchErrorCode.TIMELINE_PATCH_PRECONDITION_FAILED, message, null, null));
    }

    PatchExecutionException(PatchError error) {
        super(error.message());
        this.error = error;
    }

    PatchError error() {
        return error;
    }
}
