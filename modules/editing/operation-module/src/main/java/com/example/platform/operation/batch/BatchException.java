package com.example.platform.operation.batch;

/** Typed batch rejection; {@code stepIndex} is present when a specific step caused it. */
@org.springframework.modulith.NamedInterface("batch")
public final class BatchException extends RuntimeException {

    public record StepIdentity(String definitionId, String version, String target) {}
    private final StepIdentity operation;
    private final BatchErrorCode code;
    private final Integer stepIndex;

    public BatchException(BatchErrorCode code, Integer stepIndex, String message) {
        this(code, stepIndex, message, null);
    }

    public BatchException(BatchErrorCode code, Integer stepIndex, String message, Throwable cause) {
        this(code, stepIndex, message, cause, null);
    }

    private BatchException(BatchErrorCode code, Integer stepIndex, String message, Throwable cause, StepIdentity operation) {
        super(message, cause);
        this.operation = operation;
        if (code == null) {
            throw new IllegalArgumentException("batch error code required");
        }
        this.code = code;
        this.stepIndex = stepIndex;
    }

    public BatchException withOperation(StepIdentity identity) {
        return new BatchException(code, stepIndex, getMessage(), this, identity);
    }

    public StepIdentity operation() { return operation; }

    public BatchErrorCode code() {
        return code;
    }

    public Integer stepIndex() {
        return stepIndex;
    }

    public BatchException withStep(int index) {
        return stepIndex == null ? new BatchException(code, index, getMessage(), this) : this;
    }
}
